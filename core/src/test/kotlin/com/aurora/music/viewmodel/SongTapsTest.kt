package com.aurora.music.viewmodel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class SongTapsTest {
    @Test fun aFailedTapSaysSoAndTheNextOneWorks() = runTest {
        val failures = mutableListOf<Throwable>()
        val played = mutableListOf<String>()
        val taps = SongTaps(this) { failures += it }
        val offline = IOException("offline")
        taps.play<Unit>({ throw offline }) { played += "nothing" }
        taps.load { withTimeout(10) { delay(100) } }
        advanceUntilIdle()
        assertEquals(offline, failures.first())
        assertEquals(2, failures.size)
        taps.play({ "album" }) { played += it }
        advanceUntilIdle()
        assertEquals(listOf("album"), played)
    }

    @Test fun theNewestPlayWinsOverOneStillLoading() = runTest {
        val failures = mutableListOf<Throwable>()
        val played = mutableListOf<String>()
        val taps = SongTaps(this) { failures += it }
        val slow = CompletableDeferred<Unit>()
        taps.play({ slow.await() }) { played += "slow" }
        // queueing or exporting something else leaves the play alone
        taps.load { slow.await(); played += "queued" }
        runCurrent()
        taps.play({ "fast" }) { played += it }
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf("queued", "fast"), played.toSet())
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test fun musicStartedAtOnceWinsOverAPlayStillLoading() = runTest {
        val played = mutableListOf<String>()
        val starts = Starts()
        fun start(what: String) { starts.next(); played += what }
        val taps = SongTaps(this, { starts }) { throw it }
        val slow = CompletableDeferred<String>()
        taps.play({ slow.await() }, ::start)
        runCurrent()
        start("picked")
        slow.complete("slow")
        advanceUntilIdle()
        assertEquals(listOf("picked"), played)
        taps.play({ "next" }, ::start)
        advanceUntilIdle()
        assertEquals(listOf("picked", "next"), played)
    }

    @Test fun whatWasAskedForLastPlaysEvenWhenItIsReadyLast() = runTest {
        val played = mutableListOf<String>()
        val starts = Starts()
        fun start(what: String) { starts.next(); played += what }
        val taps = SongTaps(this, { starts }) { throw it }
        val radio = starts.next()
        val album = CompletableDeferred<String>()
        taps.play({ album.await() }, ::start)
        runCurrent()
        // the radio has its songs first, but the album was asked for after it
        if (starts.isLast(radio)) start("radio")
        album.complete("album")
        advanceUntilIdle()
        assertEquals(listOf("album"), played)
    }
}
