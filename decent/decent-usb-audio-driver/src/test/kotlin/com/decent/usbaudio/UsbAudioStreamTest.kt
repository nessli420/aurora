package com.decent.usbaudio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioStreamTest {
    @Test fun theLastFramesSoundForAsLongAsTheyAreAndNoLonger() {
        assertTrue(stillPlaying(pendingFrames = 9_600, sampleRate = 48_000, sinceWriteNanos = 0))
        assertTrue(stillPlaying(pendingFrames = 9_600, sampleRate = 48_000, sinceWriteNanos = 199_000_000))
        assertFalse(stillPlaying(pendingFrames = 9_600, sampleRate = 48_000, sinceWriteNanos = 201_000_000))
        assertFalse(stillPlaying(pendingFrames = 0, sampleRate = 48_000, sinceWriteNanos = 0))
    }
}
