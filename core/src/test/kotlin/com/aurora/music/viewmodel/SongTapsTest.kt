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
        taps.play { throw offline }
        taps.load { withTimeout(10) { delay(100) } }
        advanceUntilIdle()
        assertEquals(offline, failures.first())
        assertEquals(2, failures.size)
        taps.play { played += "album" }
        advanceUntilIdle()
        assertEquals(listOf("album"), played)
    }

    @Test fun theNewestPlayWinsOverOneStillLoading() = runTest {
        val failures = mutableListOf<Throwable>()
        val played = mutableListOf<String>()
        val taps = SongTaps(this) { failures += it }
        val slow = CompletableDeferred<Unit>()
        taps.play { slow.await(); played += "slow" }
        // queueing or exporting something else leaves the play alone
        taps.load { slow.await(); played += "queued" }
        runCurrent()
        taps.play { played += "fast" }
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(setOf("queued", "fast"), played.toSet())
        assertEquals(emptyList<Throwable>(), failures)
    }
}
