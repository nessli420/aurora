package com.aurora.music.playback.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverSilenceTest {
    @Test fun aFewMissedAnswersInARowAreNoLoss() {
        val silence = ReceiverSilence()
        repeat(20) { assertFalse("after ${it * 750} ms", silence.missed(it * 750L)) }
        assertTrue(silence.missed(15_000))
    }

    @Test fun oneAnswerStartsTheCountAnew() {
        val silence = ReceiverSilence()
        repeat(10) { silence.missed(it * 1_000L) }
        silence.answered()
        repeat(14) { assertFalse(silence.missed(20_000 + it * 1_000L)) }
        assertTrue(silence.missed(35_000))
    }

    @Test fun slowTimeoutsAloneAreNotEnough() {
        val silence = ReceiverSilence()
        assertFalse(silence.missed(0))
        assertFalse("two long timeouts can be one bad moment", silence.missed(24_000))
        assertTrue(silence.missed(32_000))
    }
}
