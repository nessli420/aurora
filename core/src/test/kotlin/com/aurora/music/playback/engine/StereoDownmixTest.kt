package com.aurora.music.playback.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StereoDownmixTest {
    private val half = sqrt(0.5)
    private fun fold(mix: StereoDownmix, vararg frame: Double) = DoubleArray(2).also { mix.process(frame, 0, 1, it) }

    @Test fun fiveOneFollowsItuAndLeavesTheBassChannelOut() {
        val mix = StereoDownmix(6)
        assertArrayEquals(doubleArrayOf(half, 0.0, 0.5, 0.0, 0.5, 0.0, 0.0, half, 0.5, 0.0, 0.0, 0.5), mix.matrix(), 1e-12)
        assertArrayEquals(doubleArrayOf(half * .1 + .5 * .3 + .5 * .5, half * .2 + .5 * .3 + .5 * .6), fold(mix, .1, .2, .3, .4, .5, .6), 1e-12)
        assertEquals(-3.01, mix.gainDb, 0.01)
        // six unrelated channels of one level come out at that level
        assertEquals(1.0, mix.matrix().take(6).sumOf { it * it }, 1e-12)
        assertEquals("all of them in step", 4.65, 20 * log10(mix.rise), .01)
        assertTrue(mix.leavesBassOut); assertFalse(mix.extended)
    }

    @Test fun placesAreReadFromTheMask() {
        // left, right and bass only: nothing is added up, so nothing is turned down
        val twoOne = checkNotNull(StereoDownmix.ofMask(0b1011))
        assertArrayEquals(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), twoOne.matrix(), 1e-12)
        assertEquals(1.0, twoOne.rise, 0.0)
        val sevenOne = checkNotNull(StereoDownmix.ofMask(0x63F))
        assertEquals(1 / sqrt(2.5), sevenOne.matrix()[0], 1e-12)
        assertEquals(half / sqrt(2.5), sevenOne.matrix()[6], 1e-12)
        assertEquals(0.0, sevenOne.matrix()[7], 0.0)
        assertEquals(5.91, 20 * log10(sevenOne.rise), .01)
        assertTrue(sevenOne.extended)
        assertNull("a place nobody knows the side of", StereoDownmix.ofMask(1L shl 40))
        assertNull(StereoDownmix.ofMask(0))
    }

    @Test fun aCountStandsForItsUsualLayout() {
        val masks = mapOf(3 to 0x7L, 4 to 0x33L, 5 to 0x37L, 6 to 0x3FL, 7 to 0x70FL, 8 to 0x63FL, 10 to 0x2D03FL, 12 to 0x2D63FL)
        for ((count, mask) in masks) {
            assertEquals(count, java.lang.Long.bitCount(mask))
            assertArrayEquals("$count", StereoDownmix.ofMask(mask)!!.matrix(), StereoDownmix(count).matrix(), 0.0)
        }
        assertArrayEquals("one channel goes to both sides as it is", doubleArrayOf(.3, .3), fold(StereoDownmix(1), .3), 0.0)
        assertFalse("four channels have no bass among them", StereoDownmix(4).leavesBassOut)
        assertEquals(9, StereoDownmix(9).matrix().count { it > 0 })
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
        StereoDownmix(1).process(doubleArrayOf(-9.0, .5, .25, -9.0), 1, 2, out)
        assertArrayEquals(doubleArrayOf(.5, .5, .25, .25), out, 1e-12)
    }

    @Test fun whatItDoesIsSaidPlainly() {
        assertEquals("6 channels folded into stereo by ITU-R BS.775, -3.0 dB, bass channel (LFE) left out, a limiter holds peaks above full scale",
            StereoDownmix.describe(6, StereoDownmix(6)))
        assertEquals("4 channels folded into stereo by ITU-R BS.775, -1.8 dB, a limiter holds peaks above full scale", StereoDownmix.describe(4, StereoDownmix(4)))
        assertTrue(StereoDownmix.describe(8, StereoDownmix(8)).startsWith("8 channels folded into stereo by levels extended from ITU-R BS.775, -4.0 dB"))
        assertEquals("9 channels folded into stereo by FFmpeg's own levels", StereoDownmix.describe(9, null))
    }

    private fun limited(limiter: FoldLimiter, input: DoubleArray, block: Int): DoubleArray {
        val out = ArrayList<Double>()
        val work = DoubleArray(maxOf(block, limiter.delayFrames) * 2)
        fun take(frames: Int) { for (i in limiter.offset * 2 until frames * 2) out += work[i] }
        var at = 0
        while (at < input.size / 2) {
            val frames = minOf(block, input.size / 2 - at)
            input.copyInto(work, 0, at * 2, (at + frames) * 2)
            limiter.process(work, frames); take(frames)
            at += frames
        }
        if (limiter.holding) { limiter.end(work); take(limiter.delayFrames) }
        assertFalse(limiter.holding)
        return out.toDoubleArray()
    }

    @Test fun theLimiterKeepsEveryFrameInItsPlaceAtEveryRate() {
        for (rate in listOf(44_100, 48_000, 96_000, 176_400, 192_000)) for (frames in listOf(1, 50, 300, 5_000)) {
            val song = DoubleArray(frames * 2) { sin(it * .37) * .5 }
            val limiter = FoldLimiter(rate)
            assertArrayEquals("$rate $frames", song, limited(limiter, song, 256), 1e-12)
            assertArrayEquals("the next one starts as clean", song, limited(limiter, song, 100), 1e-12)
        }
    }

    @Test fun channelsInStepAreHeldInsteadOfClippedUpToTheLastFrame() {
        val rate = 48_000
        val lifted = StereoDownmix(6).rise
        fun part(from: Int, frames: Int) = DoubleArray(frames * 2) { lifted * sin(2 * PI * 1_000 * (from + it / 2) / rate) }
        val limiter = FoldLimiter(rate)
        val joined = limited(limiter, part(0, 10_000), 256) + limited(limiter, part(10_000, 10_000), 256)
        assertEquals(40_000, joined.size)
        assertTrue(joined.all { abs(it) <= 1.0 })
        assertTrue(joined.takeLast(4_800).max() > .95)
    }
}
