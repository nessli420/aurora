package com.aurora.music.playback.measure

import com.aurora.music.playback.measure.AudioMeasure.FRAMES
import com.aurora.music.playback.measure.AudioMeasure.db
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class AudioMeasureTest {
    @Test fun distortionAndAliasesAreReadAtTheLevelTheyWereAdded() {
        val rate = 44_100
        val f = AudioMeasure.fitting(1_000.0, rate); val stray = AudioMeasure.fitting(1_234.0, rate)
        val base = AudioMeasure.tone(f, rate, FRAMES * 2, .5)
        assertTrue(db(AudioMeasure.analyze(base, f, rate).thdN) <= -180)
        val third = AudioMeasure.tone(3 * f, rate, FRAMES * 2, .0005); val other = AudioMeasure.tone(stray, rate, FRAMES * 2, .00005)
        val tone = AudioMeasure.analyze(DoubleArray(base.size) { base[it] + third[it] + other[it] + .1 }, f, rate)
        assertEquals(.5, tone.amplitude, 1e-9)
        assertEquals(.1, tone.dc, 1e-9)
        assertEquals(-59.957, db(tone.thdN), .001)
        assertEquals(-80.0, db(tone.alias), 1e-6)
    }

    @Test fun truePeakFindsTheTopBetweenTheSamples() {
        for (rate in listOf(44_100, 96_000, 384_000)) for (part in listOf(.01, .1, .25, .3337, .45)) for (phase in listOf(0.0, .3, PI / 4)) {
            val x = DoubleArray(2_000) { sin(2 * PI * part * it + phase) * minOf(1.0, it / 400.0, (1_999 - it) / 400.0) }
            assertEquals("$rate $part $phase", 0.0, db(AudioMeasure.truePeak(x, rate)), .02)
        }
        assertEquals(1.0, AudioMeasure.truePeak(DoubleArray(400).also { it[200] = 1.0 }, 48_000), 1e-3)
    }

    @Test fun noiseAndResponsesReadTrue() {
        val random = Random(4)
        val noise = DoubleArray(1 shl 18) { random.nextDouble() - .5 }
        assertEquals(-10.79, db(AudioMeasure.rms(noise)), .05)
        // table 3 of iec 61672
        for ((f, level) in listOf(100.0 to -19.1, 1_000.0 to 0.0, 2_500.0 to 1.3, 10_000.0 to -2.5)) {
            val tone = AudioMeasure.tone(AudioMeasure.fitting(f, 48_000), 48_000, FRAMES, .5)
            assertEquals("$f", level, db(AudioMeasure.aWeighted(tone, 48_000) / AudioMeasure.rms(tone)), .15)
        }
        val half = DoubleArray(64).also { it[0] = .5; it[1] = .5 }
        val (low, high) = AudioMeasure.response(half, listOf(0.0, 12_000.0), 48_000)
        assertEquals(0.0, low, 1e-9); assertEquals(-3.0103, high, 1e-4)
    }
}
