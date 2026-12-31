package com.aurora.music.playback.engine

import com.aurora.music.playback.measure.AudioMeasure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class OverlapGuardTest {
    private val rate = 48_000

    private fun guard(sound: DoubleArray, guard: OverlapGuard = OverlapGuard(rate, 1_024)): DoubleArray {
        val out = sound.copyOf()
        val frames = sound.size / 2
        var at = 0
        while (at < frames) {
            val known = minOf(1_024, frames - at)
            val count = if (at + known == frames) known else known - OverlapGuard.AHEAD
            val block = DoubleArray(2_048)
            sound.copyInto(block, 0, at * 2, (at + known) * 2)
            guard.process(block, known, count)
            block.copyInto(out, at * 2, 0, count * 2)
            at += count
        }
        return out
    }

    @Test fun whatFitsIsNotTouched() {
        val random = Random(1)
        val sound = DoubleArray(20_000) { random.nextDouble() * 2 - 1 }
        val guard = OverlapGuard(rate, 1_024)
        assertArrayEquals(sound, guard(sound, guard), 0.0)
        assertTrue(guard.idle)
    }

    @Test fun nothingPassesFullScaleAndTheGainNeverJumps() {
        val tone = AudioMeasure.tone(997.0, rate, rate, 0.9)
        for (i in 20_000 until 21_000) tone[i] *= 1.55
        val sound = AudioMeasure.stereo(tone)
        val guard = OverlapGuard(rate, 1_024)
        val out = guard(sound, guard)
        assertTrue(AudioMeasure.peak(out) <= 1 + 1e-12)
        val gains = sound.indices.filter { abs(sound[it]) > 0.2 }.map { it / 2 to out[it] / sound[it] }
        for ((a, b) in gains.zipWithNext()) assertTrue("${a.first}", abs(a.second - b.second) < 0.02)
        assertEquals("long after the peak it is back", 1.0, gains.last().second, 0.0)
        assertTrue(guard.idle)
    }
}
