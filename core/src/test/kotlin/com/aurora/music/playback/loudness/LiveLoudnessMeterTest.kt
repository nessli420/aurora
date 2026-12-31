package com.aurora.music.playback.loudness

import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.LoudnessSince
import com.aurora.music.playback.PcmConstants
import com.aurora.music.playback.PcmLevelMeter
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/** Expected values and tolerances are those of ebu tech 3341 (loudness, true peak) and 3342 (range), tables 1. */
class LiveLoudnessMeterTest {
    private class Feed(val rate: Int = 48_000, val meter: LiveLoudnessMeter = LiveLoudnessMeter()) {
        private var at = 0L
        fun frames(count: Int, sample: (Long) -> Pair<Double, Double>): Feed {
            meter.prepare(rate)
            repeat(count) { val (l, r) = sample(at++); meter.add(l, r) }
            return this
        }
        fun tone(seconds: Double, db: Double, hz: Double = 1000.0): Feed {
            val gain = 10.0.pow(db / 20)
            return frames((seconds * rate).toInt()) { i -> (gain * sin(2 * PI * hz * i / rate)).let { it to it } }
        }
        fun parts(vararg parts: Pair<Double, Double>): Feed { parts.forEach { tone(it.first, it.second) }; return this }
        val now: LiveLoudness get() = meter.snapshot()!!
    }

    // tech 3341 cases 1 to 5: ±0.1 LU
    @Test fun integratedLoudnessMeetsTheEbuSignals() {
        for (rate in intArrayOf(44_100, 48_000, 96_000)) {
            for (level in doubleArrayOf(-23.0, -33.0)) {
                val now = Feed(rate).tone(20.0, level).now
                for (value in listOf(now.momentary, now.shortTerm, now.integrated)) assertEquals(level, value!!, .1)
            }
        }
        assertEquals(-23.0, Feed().parts(10.0 to -36.0, 60.0 to -23.0, 10.0 to -36.0).now.integrated!!, .1)
        assertEquals(-23.0, Feed().parts(10.0 to -72.0, 10.0 to -36.0, 60.0 to -23.0, 10.0 to -36.0, 10.0 to -72.0).now.integrated!!, .1)
        assertEquals(-23.0, Feed().parts(20.0 to -26.0, 20.1 to -20.0, 20.0 to -26.0).now.integrated!!, .1)
    }

    // cases 9 and 12: both signals repeat within the window, so the reading stands still at -23 ±0.1
    @Test fun shortWindowsAreAsLongAsTheStandardSays() {
        val short = Feed()
        repeat(5) { round ->
            short.parts(1.34 to -20.0)
            for (seconds in List(16) { .1 } + .06) { short.tone(seconds, -30.0); if (round > 0) assertEquals(-23.0, short.now.shortTerm!!, .1) }
        }
        val momentary = Feed()
        repeat(25) { round ->
            momentary.tone(.18, -20.0); momentary.tone(.22, -30.0)
            if (round > 0) assertEquals(-23.0, momentary.now.momentary!!, .1)
        }
    }

    // tech 3342 cases 1 to 4: ±1 LU
    @Test fun rangeMeetsTheEbuSignals() {
        assertEquals(10.0, Feed().parts(20.0 to -20.0, 20.0 to -30.0).now.range!!, 1.0)
        assertEquals(5.0, Feed().parts(20.0 to -20.0, 20.0 to -15.0).now.range!!, 1.0)
        assertEquals(20.0, Feed().parts(20.0 to -40.0, 20.0 to -20.0).now.range!!, 1.0)
        assertEquals(15.0, Feed().parts(20.0 to -50.0, 20.0 to -35.0, 20.0 to -20.0, 20.0 to -35.0, 20.0 to -50.0).now.range!!, 1.0)
    }

    // tech 3341 cases 15 to 19: +0.2 -0.4 dB
    @Test fun theTruePeakIsFoundBetweenTheSamples() {
        // samples to a wave, phase, amplitude, true peak
        for ((wave, phase, amplitude, expected) in listOf(listOf(4.0, 0.0, .5, -6.0), listOf(4.0, 45.0, .5, -6.0), listOf(6.0, 60.0, .5, -6.0),
            listOf(8.0, 67.5, .5, -6.0), listOf(4.0, 45.0, 1.41, 3.0))) {
            val sampled = DoubleArray(24) { abs(amplitude * sin(2 * PI / wave * it + phase * PI / 180)) }.max()
            val feed = Feed().frames(9_600) { i ->
                val fade = minOf(1.0, i / 480.0, (9_599 - i) / 480.0)
                (amplitude * fade * sin(2 * PI / wave * i + phase * PI / 180)).let { it to 0.0 }
            }
            if (phase > 0) assertTrue(sampled < amplitude * .93)
            val found = feed.now.truePeakDb!!
            assertTrue("$found for $expected", found in expected - .4..expected + .2)
        }
    }

    @Test fun lookingInTheMiddleOfAWaveIsNoPeak() {
        // a quarter wave in, a meter that takes silence for what came before sees a jump to full level
        val feed = Feed().frames(48_000) { i -> (.5 * sin(2 * PI * 50 * (i + 240) / 48_000)).let { it to it } }
        assertEquals(-6.02, feed.now.truePeakDb!!, .02)
    }

    @Test fun correlationTellsHowTheSidesRelate() {
        fun of(sides: (Double, Double) -> Pair<Double, Double>): Double? {
            val random = Random(5)
            return Feed().frames(24_000) { sides(random.nextGaussian() * .1, random.nextGaussian() * .1) }.now.correlation
        }
        assertEquals(1.0, of { a, _ -> a to a }!!, 1e-9)
        assertEquals(1.0, of { a, _ -> a to a * .1 }!!, 1e-9)
        assertEquals(-1.0, of { a, _ -> a to -a }!!, 1e-9)
        // four standard deviations of 19200 pairs
        assertEquals(0.0, of { a, b -> a to b }!!, .03)
        assertEquals(.5.pow(.5), of { a, b -> a to a + b }!!, .03)
        assertNull(of { a, _ -> a to 0.0 })
    }

    @Test fun aHistogramSaysTheSameAsAListOfEveryBlock() {
        for (seed in 1L..4L) {
            val random = Random(seed)
            val list = LoudnessMeter(8_000, 2); val live = Feed(8_000)
            var level = -20.0
            repeat(400) {
                level = (level + random.nextGaussian() * 4).coerceIn(-75.0, -6.0)
                val gain = 10.0.pow(level / 20)
                val part = DoubleArray(8_000) { gain * (random.nextDouble() - .5) }
                list.add(part, 4_000)
                live.frames(4_000) { i -> val at = (i % 4_000).toInt() * 2; part[at] to part[at + 1] }
            }
            val now = live.now
            assertEquals(list.integrated!!, now.integrated!!, .1)
            assertEquals(list.range!!, now.range!!, .1)
            assertEquals(list.shortTerm!!, now.shortTerm!!, 1e-6)
            assertEquals(list.momentary!!, now.momentary!!, 1e-6)
            assertEquals(list.truePeakDb!!, now.truePeakDb!!, 1e-9)
            assertEquals(now.truePeakDb!! - now.integrated!!, now.peakToLoudness!!, 1e-9)
        }
    }

    @Test fun nothingAndSilenceAreNotTheSame() {
        val feed = Feed()
        assertNull(feed.meter.snapshot())
        val early = feed.tone(.2, -20.0).now
        assertNull(early.momentary); assertNull(early.integrated); assertNull(early.range); assertNull(early.correlation)
        val silent = Feed().frames(48_000 * 4) { 0.0 to 0.0 }.now
        assertEquals(Double.NEGATIVE_INFINITY, silent.shortTerm!!, 0.0)
        assertNull(silent.integrated); assertNull(silent.correlation); assertNull(silent.peakToLoudness)
    }

    @Test fun aNewSongCountsFromItsFirstSampleWhileTheShortWindowsGoOn() {
        val feed = Feed().tone(10.03, -10.0)
        assertEquals(LoudnessSince.WATCH, feed.now.since)
        feed.meter.songStarts(4_800, withFormat = false)
        feed.tone(.1, -10.0)
        feed.tone(5.0, -30.0)
        val song = feed.now
        assertEquals(LoudnessSince.SONG, song.since)
        assertEquals(5_000L, song.countedMs)
        assertEquals(-30.0, song.integrated!!, .1)
        assertEquals(-30.0, song.truePeakDb!!, .1)
        feed.meter.songStarts(0, withFormat = false)
        assertNotNull(feed.tone(.1, -30.0).now.shortTerm)
        assertNull(feed.now.integrated)
    }

    @Test fun aSongThatWasSkippedIsGoneBeforeTheNextOneSounds() {
        val feed = Feed().tone(5.0, -10.0)
        feed.meter.jump(); feed.meter.songStarts(0, withFormat = false); feed.meter.songOver()
        assertNull(feed.meter.snapshot())
        feed.meter.startOver()
        assertNull(feed.meter.snapshot())
        val next = feed.tone(4.0, -30.0).now
        assertEquals(LoudnessSince.SONG, next.since)
        assertEquals(4_000L, next.countedMs)
        assertEquals(-30.0, next.integrated!!, .1)
        assertEquals(-30.0, next.truePeakDb!!, .1)
        // back at once, before the other song made a sound: it goes on
        feed.meter.jump(); feed.meter.songOver()
        assertNull(feed.meter.snapshot())
        assertEquals(5_000L, feed.tone(1.0, -30.0).now.countedMs)
    }

    @Test fun theRestOfAnOldFormatDoesNotCountForTheNextSong() {
        val feed = Feed()
        feed.meter.songStarts(0, withFormat = true)
        feed.tone(2.0, -10.0)
        assertEquals(LoudnessSince.WATCH, feed.now.since)
        feed.meter.formatStarts(); feed.meter.jump()
        val next = Feed(96_000, feed.meter).tone(4.0, -30.0).now
        assertEquals(LoudnessSince.SONG, next.since)
        assertEquals(-30.0, next.integrated!!, .1)
    }

    @Test fun aSeekKeepsWhatCountsAndMakesNoPeak() {
        val feed = Feed().tone(5.0, -23.0)
        feed.meter.jump()
        assertNull(feed.tone(.2, -23.0).now.momentary)
        val after = feed.tone(4.8, -23.0).now
        assertEquals(10_000L, after.countedMs)
        assertEquals(-23.0, after.integrated!!, .1)
        assertEquals(-23.0, after.shortTerm!!, .1)
        // from the top of a wave to its bottom, which no filter may fill with a peak
        val wave = Feed().frames(48_012) { i -> (.5 * sin(2 * PI * 1000 * i / 48_000)).let { it to it } }
        wave.meter.jump()
        wave.frames(48_000) { i -> (-.5 * sin(2 * PI * 1000 * i / 48_000)).let { it to it } }
        assertEquals(-6.02, wave.now.truePeakDb!!, .02)
    }

    @Test fun startingOverCountsAnewEvenInAPause() {
        val feed = Feed().tone(5.0, -10.0)
        feed.meter.startOver()
        val paused = feed.now
        assertEquals(LoudnessSince.HAND, paused.since)
        assertNull(paused.integrated); assertNull(paused.truePeakDb); assertEquals(0L, paused.countedMs)
        assertEquals(-10.0, paused.shortTerm!!, .1)
        feed.tone(5.0, -30.0)
        assertEquals(-30.0, feed.now.integrated!!, .1)
        assertEquals(LoudnessSince.HAND, feed.now.since)
        assertEquals(5_000L, feed.now.countedMs)
    }

    private fun pcm(frames: Int, rate: Int, db: Double) = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN).apply {
        repeat(frames) { i -> val v = (10.0.pow(db / 20) * sin(2 * PI * 1000 * i / rate)).toFloat(); putFloat(v); putFloat(v) }
        flip()
    }

    @Test fun hoursOfSoundTakeNoMemoryAndKeepTheirLoudness() {
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val rate = 8_000
        val meter = PcmLevelMeter().apply { spectrumEnabled = false; configure(PcmConstants.ENCODING_PCM_FLOAT, 2, rate); watchLoudness(true) }
        val loud = pcm(rate, rate, -20.0); val quiet = pcm(rate, rate, -26.0)
        fun play(seconds: Int) { for (i in 0 until seconds) (if (i / 60 % 2 == 0) loud else quiet).let { meter.observe(it, 0, it.limit(), i * 1_000_000L) } }
        play(120)
        val before = threads.getThreadAllocatedBytes(id)
        val started = System.nanoTime()
        play(3 * 3600)
        val seconds = (System.nanoTime() - started) / 1e9
        val allocated = threads.getThreadAllocatedBytes(id) - before
        println("bytes allocated by the audio thread in 3 hours: $allocated, ${"%.1f".format(java.util.Locale.ROOT, seconds * 1e9 / (3.0 * 3600 * rate))} ns for each frame")
        assertTrue("$allocated bytes", allocated < 4_096)
        val now = meter.loudnessSnapshot()!!
        // half the time at -20 and half at -26, tones of this rate read within the filter's 0.1
        assertEquals(10 * kotlin.math.log10((10.0.pow(-2.0) + 10.0.pow(-2.6)) / 2), now.integrated!!, .15)
        assertEquals(6.0, now.range!!, .1)
        assertEquals((3 * 3600 + 120) * 1000L, now.countedMs)
    }

    @Test fun nobodyLooksAndNothingIsMeasured() {
        val meter = PcmLevelMeter().apply { configure(PcmConstants.ENCODING_PCM_FLOAT, 2, 48_000) }
        val second = pcm(48_000, 48_000, -20.0)
        meter.observe(second, 0, second.limit())
        assertNull(meter.loudnessSnapshot())
        meter.watchLoudness(true)
        assertNull(meter.loudnessSnapshot())
        meter.observe(second, 0, second.limit())
        val now = meter.loudnessSnapshot()!!
        assertEquals(LoudnessSince.WATCH, now.since)
        assertEquals(1_000L, now.countedMs)
        assertEquals(-20.0, now.integrated!!, .1)
        meter.watchLoudness(true)
        assertEquals(1_000L, meter.loudnessSnapshot()!!.countedMs)
        meter.watchLoudness(false)
        assertNull(meter.loudnessSnapshot())
        assertNotNull(meter.snapshot())
    }

    @Test fun aMonoFileIsAsLoudAsItIsHeardOnBothSides() {
        val meter = PcmLevelMeter().apply { configure(PcmConstants.ENCODING_PCM_16BIT, 1, 48_000); watchLoudness(true) }
        val pcm = ByteBuffer.allocate(48_000 * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(48_000) { pcm.putShort((3276.8 * sin(2 * PI * 1000 * it / 48_000)).toInt().toShort()) }
        meter.observe(pcm.flip() as ByteBuffer, 0, 96_000)
        assertEquals(-20.0, meter.loudnessSnapshot()!!.integrated!!, .1)
        assertEquals(1.0, meter.loudnessSnapshot()!!.correlation!!, 1e-9)
    }
}
