package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import com.aurora.music.playback.measure.AudioMeasure.db
import com.aurora.music.playback.measure.AudioMeasure.ratio
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class LookaheadLimiterTest {
    private val rates = listOf(44_100, 48_000, 96_000, 192_000, 384_000)

    @Test fun nothingComesOutAboveTheCeilingNotEvenBetweenTheSamples() {
        for (rate in rates) for (ceiling in listOf(-.3, -6.0)) for ((name, sound) in loud(rate)) {
            val output = limit(LookaheadLimiter(rate, ceiling), sound)
            assertTrue("$name at $rate, samples ${db(AudioMeasure.peak(output))}", AudioMeasure.peak(output) <= ratio(ceiling))
            for (channel in 0..1) {
                val top = db(AudioMeasure.truePeak(DoubleArray(output.size / 2) { output[it * 2 + channel] }, rate)) - ceiling
                assertTrue("$name at $rate is $top dB over", top <= 0)
            }
        }
    }

    private fun loud(rate: Int): Map<String, DoubleArray> {
        val frames = rate / 4
        val random = Random(4)
        fun tone(hz: Double, db: Double, phase: Double = 0.0) = AudioMeasure.tone(hz, rate, frames, ratio(db), phase).also { it.fill(0.0, 0, rate / 20) }
        val sweep = DoubleArray(frames) { val t = it.toDouble() / frames; 2 * sin(2 * PI * 20_000 * t * t / 2 * frames / rate) }
        val kicks = DoubleArray(frames) { if (it % (rate / 17) < rate / 400) 4 * sin(it * .9) else .3 * sin(it * .02) }
        return mapOf(
            "bass" to AudioMeasure.stereo(tone(41.0, 9.0)), "tone" to AudioMeasure.stereo(tone(1_000.0, 12.0), tone(1_300.0, 3.0)),
            "between" to AudioMeasure.stereo(tone(rate / 4.0, 2.6, PI / 4)), "third" to AudioMeasure.stereo(tone(rate / 3.0, 2.0, PI / 6)),
            "high" to AudioMeasure.stereo(tone(19_997.0, 6.0), tone(17_321.0, 1.0)),
            "sweep" to AudioMeasure.stereo(sweep), "kicks" to AudioMeasure.stereo(kicks),
            "noise" to DoubleArray(frames * 2) { random.nextDouble(-2.0, 2.0) },
            "square" to AudioMeasure.stereo(DoubleArray(frames) { if (it / 50 % 2 == 0) 1.0 else -1.0 }),
            "clicks" to AudioMeasure.stereo(DoubleArray(frames) { if (it % 997 == 0) 5.0 else 0.0 }))
    }

    @Test fun whatStaysBelowTheCeilingIsOnlyDelayed() {
        for (rate in rates) {
            val limiter = LookaheadLimiter(rate, -.3)
            assertTrue(limiter.latencyFrames.toDouble() / rate in .002..0.003)
            val sound = AudioMeasure.tone(997.0, rate, 20_000, ratio(-.4))
            // a cut-off end has a higher top than the tone itself
            for (i in 0 until 1_000) sound[sound.size - 1 - i] *= i / 1_000.0
            val quiet = AudioMeasure.stereo(sound, AudioMeasure.tone(3_001.0, rate, 20_000, ratio(-12.0)))
            assertArrayEquals(quiet, limit(limiter, quiet), 0.0)
            assertEquals(0.0, limiter.reductionDb, 0.0)
        }
    }

    @Test fun theLevelComesBackExactlyAfterALoudPart() {
        val rate = 48_000
        val x = AudioMeasure.tone(997.0, rate, rate * 3, .5)
        for (i in 4_800 until 9_600) x[i] *= 4.0
        val limiter = LookaheadLimiter(rate, -.3)
        val output = AudioMeasure.left(limit(limiter, AudioMeasure.stereo(x)))
        assertArrayEquals("untouched until just before", x.copyOf(4_700), output.copyOf(4_700), 0.0)
        assertArrayEquals(x.copyOfRange(rate * 2, rate * 3), output.copyOfRange(rate * 2, rate * 3), 0.0)
    }

    @Test fun aSteadyLowToneIsTurnedDownWithoutBendingIt() {
        for (rate in listOf(44_100, 96_000)) for ((hz, most) in listOf(30.0, 60.0, 100.0).map { it to -110.0 }) {
            val f = AudioMeasure.fitting(hz, rate)
            val output = limit(LookaheadLimiter(rate, -.3), AudioMeasure.stereo(AudioMeasure.tone(f, rate, rate * 2 + AudioMeasure.FRAMES, 2.0))).copyOf((rate + AudioMeasure.FRAMES) * 2)
            val tone = AudioMeasure.analyze(AudioMeasure.left(output), f, rate)
            assertTrue("$hz Hz at $rate: ${db(tone.thdN)}", db(tone.thdN) < most)
            assertEquals(-.35, db(tone.amplitude), .1)
        }
    }

    @Test fun bothChannelsGetTheSameGain() {
        val rate = 48_000
        val right = AudioMeasure.tone(500.0, rate, rate, .1)
        val output = limit(LookaheadLimiter(rate, 0.0), AudioMeasure.stereo(AudioMeasure.tone(500.0, rate, rate, 3.0), right))
        for (i in 0 until rate) assertEquals(output[i * 2], output[i * 2 + 1] * 30, 1e-12)
    }

    @Test fun blockSizesDontMatter() {
        val sound = loud(44_100).getValue("noise")
        val whole = limit(LookaheadLimiter(44_100, -1.0), sound)
        for (block in listOf(1, 7, 1024)) assertArrayEquals(whole, limit(LookaheadLimiter(44_100, -1.0), sound, block), 0.0)
    }

    @Test fun aCopyGoesOnWhereTheOtherWasAndAResetForgets() {
        val sound = loud(44_100).getValue("kicks"); val half = sound.size / 4 * 2
        val one = LookaheadLimiter(44_100, -1.0)
        val whole = sound.copyOf().also { one.process(it, it.size / 2) }
        val first = LookaheadLimiter(44_100, -1.0); val second = LookaheadLimiter(44_100, -1.0)
        second.process(DoubleArray(500) { 9.0 }, 250)
        first.process(sound.copyOf(half), half / 2)
        second.copyStateFrom(first)
        val rest = sound.copyOfRange(half, sound.size).also { second.process(it, it.size / 2) }
        assertArrayEquals(whole.copyOfRange(half, whole.size), rest, 0.0)
        one.reset()
        assertArrayEquals(whole, sound.copyOf().also { one.process(it, it.size / 2) }, 0.0)
    }

    @Test fun aFadeToNothingEndsInRealZeros() {
        val limiter = LookaheadLimiter(48_000, -1.0)
        val samples = DoubleArray(4_000) { 1e-310 }
        limiter.process(samples, 2_000)
        assertTrue(samples.all { it == 0.0 })
    }

    @Test fun brokenSamplesAreSilentAndLeaveNothingBehind() {
        val limiter = LookaheadLimiter(48_000, -.3)
        val x = AudioMeasure.stereo(AudioMeasure.tone(997.0, 48_000, 48_000, .5))
        val broken = x.copyOf().also { it[1_000] = Double.NaN; it[1_001] = Double.POSITIVE_INFINITY; it[1_200] = Double.NEGATIVE_INFINITY; it[1_400] = 1e300 }
        val output = limit(limiter, broken)
        assertTrue(output.all { abs(it) <= ratio(-.3) })
        assertArrayEquals(x.copyOfRange(4_000, x.size), output.copyOfRange(4_000, x.size), 0.0)
    }

    @Test fun theReductionIsReported() {
        val limiter = LookaheadLimiter(48_000, -6.0)
        val x = AudioMeasure.stereo(AudioMeasure.tone(997.0, 48_000, 48_000, 1.0))
        limiter.process(x, 48_000)
        assertEquals(-6.05, limiter.reductionDb, .02)
        repeat(3) { limiter.process(DoubleArray(96_000), 48_000) }
        assertEquals(0.0, limiter.reductionDb, 0.0)
    }

    // the output without the delay, everything that went in comes out again
    private fun limit(limiter: LookaheadLimiter, input: DoubleArray, block: Int = 256): DoubleArray {
        val delay = limiter.latencyFrames * 2
        val padded = input.copyOf(input.size + delay)
        for (from in padded.indices step block * 2) {
            val part = padded.copyOfRange(from, minOf(from + block * 2, padded.size))
            limiter.process(part, part.size / 2)
            part.copyInto(padded, from)
        }
        return padded.copyOfRange(delay, padded.size)
    }
}
