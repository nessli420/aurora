package com.aurora.music.playback

import org.junit.Assert.*
import org.junit.Test

class EndOfTrackStallTest {
    private val stall = EndOfTrackStall(holdMs = 3_000, endWindowMs = 2_000)

    @Test fun aPositionStuckAtTheEndMovesOnOnce() {
        assertFalse(stall.check(0, true, true, 225_370, 225_460))
        assertFalse(stall.check(2_000, true, true, 225_370, 225_460))
        assertTrue(stall.check(3_000, true, true, 225_370, 225_460))
        assertFalse(stall.check(4_000, true, true, 225_370, 225_460))
    }

    @Test fun normalPlaybackIntoTheEndIsLeftAlone() {
        var now = 0L
        for (position in 223_500L..225_400L step 1_000) {
            assertFalse(stall.check(now, true, true, position, 225_460))
            now += 1_000
        }
    }

    @Test fun aStillPositionAwayFromTheEndIsNotAStall() {
        assertFalse(stall.check(0, true, true, 100_000, 225_460))
        assertFalse(stall.check(10_000, true, true, 100_000, 225_460))
    }

    @Test fun pausingOrTheLastTrackIsNotAStall() {
        assertFalse(stall.check(0, false, true, 225_370, 225_460))
        assertFalse(stall.check(5_000, false, true, 225_370, 225_460))
        assertFalse(stall.check(0, true, false, 225_370, 225_460))
        assertFalse(stall.check(5_000, true, false, 225_370, 225_460))
    }

    @Test fun pausingRestartsTheWait() {
        assertFalse(stall.check(0, true, true, 225_370, 225_460))
        assertFalse(stall.check(2_000, false, true, 225_370, 225_460))
        assertFalse(stall.check(3_000, true, true, 225_370, 225_460))
        assertFalse(stall.check(5_000, true, true, 225_370, 225_460))
        assertTrue(stall.check(6_000, true, true, 225_370, 225_460))
    }

    @Test fun anUnknownLengthIsNeverAStall() {
        assertFalse(stall.check(0, true, true, 0, 0))
        assertFalse(stall.check(10_000, true, true, 0, 0))
    }
}
