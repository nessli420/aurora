package com.aurora.music.playback.engine

import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoDownmixTest {
    private fun fold(mix: StereoDownmix, vararg frame: Double) = DoubleArray(2).also { mix.process(frame, 0, 1, it) }

    @Test fun fiveOneFollowsItuAndLeavesTheBassChannelOut() {
        val mix = StereoDownmix(6)
        val scale = 1 / (1 + sqrt(2.0))
        val side = scale / sqrt(2.0)
        assertArrayEquals(doubleArrayOf(scale, 0.0), fold(mix, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0), 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, scale), fold(mix, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0), 1e-12)
        assertArrayEquals(doubleArrayOf(side, side), fold(mix, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0), 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, 0.0), fold(mix, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0), 1e-12)
        assertArrayEquals(doubleArrayOf(side, 0.0), fold(mix, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0), 1e-12)
        assertArrayEquals(doubleArrayOf(0.0, side), fold(mix, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0), 1e-12)
        assertEquals(-7.66, mix.gainDb, 0.01)
    }

    @Test fun fullScaleOnEveryChannelNeverClips() {
        for (channels in 1..12) {
            val out = fold(StereoDownmix(channels), *DoubleArray(channels) { 1.0 })
            assertTrue("$channels", out.all { it > 0.5 && it <= 1.0 + 1e-12 })
        }
    }

    @Test fun aChannelMapPutsEveryChannelInItsPlace() {
        // vorbis writes left, centre, right, back left, back right, bass
        val mapped = StereoDownmix(6, intArrayOf(0, 2, 1, 5, 3, 4))
        val plain = StereoDownmix(6)
        assertArrayEquals(fold(plain, .1, .2, .3, .4, .5, .6), fold(mapped, .1, .3, .2, .5, .6, .4), 1e-12)
        assertArrayEquals("two of six are taken as they are", doubleArrayOf(.5, .6), fold(StereoDownmix(6, intArrayOf(4, 5)), .1, .2, .3, .4, .5, .6), 1e-12)
    }

    @Test fun aBlockStartsWhereItIsToldTo() {
        val out = DoubleArray(4)
        StereoDownmix(3).process(DoubleArray(12) { if (it in 3..8) 1.0 else -9.0 }, 1, 2, out)
        assertArrayEquals(DoubleArray(4) { 1.0 }, out, 1e-12)
    }
}
