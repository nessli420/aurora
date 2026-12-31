package com.aurora.music.playback.loudness

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.log10

class VolumeStepsTest {
    @Test fun halfTheStepsAreFarLessThanHalfTheLevel() {
        assertEquals(1.0, VolumeSteps.gain(15, 15), 0.0)
        assertEquals(0.0, VolumeSteps.gain(0, 15), 0.0)
        assertEquals(-25.0, 20 * log10(VolumeSteps.gain(50, 100)), .1)
        assertEquals(-49.5, VolumeSteps.defaultDb(1, 100), 0.0)
        for (step in 1 until 15) assertTrue(VolumeSteps.gain(step, 15) < VolumeSteps.gain(step + 1, 15))
    }

    @Test fun aReceiverAtAThirdIsAsFarDownAsThePhone() {
        for (percent in 0..100) assertEquals(VolumeSteps.gain(percent, 100), VolumeSteps.gain(percent / 100.0), 1e-12)
        // under the -12 dB that new loudness stages begin at
        assertTrue(20 * log10(VolumeSteps.gain(.3)) < -30)
    }

    @Test fun whatAndroidSaysComesFirstWhenItMakesSense() {
        assertEquals(-12.0, 20 * log10(VolumeSteps.gain(5, 15, -12f)), 1e-6)
        for (bad in listOf(Float.NaN, Float.NEGATIVE_INFINITY, 6f, -1000f)) assertEquals(VolumeSteps.gain(5, 15), VolumeSteps.gain(5, 15, bad), 0.0)
    }
}
