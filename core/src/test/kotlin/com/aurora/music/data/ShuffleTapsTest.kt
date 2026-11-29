package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShuffleTapsTest {
    @Test fun aFailedCommandReleasesOnlyItsOwnWait() {
        val taps = ShuffleTaps()
        taps.enqueue()
        assertEquals(CollectionShuffle.SHUFFLE, taps.next(false, false, true))
        val first = taps.commandId
        taps.commandFailed(first)
        taps.enqueue()
        assertEquals(CollectionShuffle.SHUFFLE, taps.next(false, false, true))
        taps.commandFailed(first)
        taps.enqueue()
        assertNull(taps.next(false, false, true))
        assertEquals(CollectionShuffle.SMART, taps.next(true, false, true))
    }

    @Test fun aMissingAcknowledgementAllowsAFreshTapWithoutBackgroundRetries() {
        var now = 0L
        val taps = ShuffleTaps { now }
        taps.awaitMode(true)
        taps.enqueue()
        assertNull(taps.next(false, false, true))
        now += 30_000L
        assertNull(taps.next(false, false, true))
        taps.enqueue()
        assertEquals(CollectionShuffle.SHUFFLE, taps.next(false, false, true))
        assertNull(taps.next(true, false, true))
    }
}
