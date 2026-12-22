package com.aurora.music.playback

import com.aurora.music.playback.PlaybackRecovery.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {
    @Test fun aSongThatBreaksPartWayIsOpenedAgainOnceAndThenSkipped() {
        val recovery = PlaybackRecovery()
        recovery.heard(60_000)
        assertEquals(Step.REOPEN, recovery.failed(otherSongNext = true))
        assertEquals(Step.SKIP, recovery.failed(otherSongNext = true))
    }

    @Test fun aSingleRepeatedSongStopsInsteadOfStartingOver() {
        val recovery = PlaybackRecovery()
        // the stream breaks at the same spot every time: once more from there, then an end instead of a loop
        recovery.heard(60_000)
        assertEquals(Step.REOPEN, recovery.failed(otherSongNext = false))
        recovery.heard(200)
        assertEquals(Step.STOP, recovery.failed(otherSongNext = false))
    }

    @Test fun brokenSongsInARowStopAtTheCap() {
        val recovery = PlaybackRecovery(maxSkips = 3)
        val steps = List(4) {
            recovery.songChanged()
            // every one of them starts, which used to clear the count
            recovery.heard(300)
            recovery.failed(otherSongNext = true)
        }
        assertEquals(listOf(Step.SKIP, Step.SKIP, Step.SKIP, Step.STOP), steps)
    }

    @Test fun aSongThatReallyPlaysClearsTheCount() {
        val recovery = PlaybackRecovery(maxSkips = 2)
        repeat(2) { assertEquals(Step.SKIP, recovery.failed(otherSongNext = true)); recovery.songChanged() }
        repeat(6) { recovery.heard(1_000) }
        recovery.songChanged()
        repeat(2) { assertEquals(Step.SKIP, recovery.failed(otherSongNext = true)); recovery.songChanged() }
        assertEquals(Step.STOP, recovery.failed(otherSongNext = true))
    }

    @Test fun theSongBeforeDoesNotLendItsPlayingTime() {
        val recovery = PlaybackRecovery()
        recovery.heard(200_000)
        recovery.songChanged()
        assertEquals(Step.SKIP, recovery.failed(otherSongNext = true))
    }

    private fun mayMoveOn(playing: Boolean = true, repeatOne: Boolean = false, sameBook: Boolean = false, connectionLost: Boolean = false, nextNeedsIt: Boolean = false) =
        PlaybackRecovery.mayMoveOn(playing, repeatOne, sameBook, connectionLost, nextNeedsIt)

    @Test fun aBookStaysInTheFileItWasLeftInAndAnotherEpisodeMayFollow() {
        assertFalse(mayMoveOn(sameBook = true))
        assertTrue(mayMoveOn(sameBook = false))
        assertEquals(Step.STOP, PlaybackRecovery().failed(otherSongNext = mayMoveOn(sameBook = true)))
    }

    @Test fun aPausedQueueAndASongOnRepeatStayWhereTheyAre() {
        assertFalse(mayMoveOn(playing = false))
        assertFalse(mayMoveOn(repeatOne = true))
    }

    @Test fun whileAServerIsAwayOnlyASongFromSomewhereElseMayFollow() {
        assertFalse(mayMoveOn(connectionLost = true, nextNeedsIt = true))
        assertTrue("it is on the phone", mayMoveOn(connectionLost = true, nextNeedsIt = false))
        assertTrue("only this song is broken", mayMoveOn(connectionLost = false, nextNeedsIt = true))
    }

    @Test fun pressingPlayAfterAStopTriesTheWholeCapAgain() {
        val recovery = PlaybackRecovery(maxSkips = 1)
        assertEquals(Step.SKIP, recovery.failed(otherSongNext = true))
        assertEquals(Step.STOP, recovery.failed(otherSongNext = true))
        assertEquals(Step.SKIP, recovery.failed(otherSongNext = true))
    }
}
