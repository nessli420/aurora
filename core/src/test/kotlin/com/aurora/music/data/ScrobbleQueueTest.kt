package com.aurora.music.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobbleQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000L
    private fun listen(title: String, at: Long = now) = PendingScrobble("Artist", title, null, at)

    private fun TestScope.queue(
        file: java.io.File?, ready: () -> Boolean = { true }, send: suspend (PendingScrobble) -> SubmitResult,
    ) = ScrobbleQueue(this, file, nowSec = { now }, retryDelaysMs = listOf(1_000, 2_000), ready = ready, send = send)

    @Test fun sendsAtOnceWhenOnline() = runTest {
        val sent = mutableListOf<String>()
        val q = queue(null) { sent += it.title; SubmitResult.SENT }
        q.add(listen("a"))
        advanceUntilIdle()
        assertEquals(listOf("a"), sent)
        assertEquals(0, q.size)
    }

    @Test fun keepsListensWhileOfflineAndSendsThemInOrderOnceBack() = runTest {
        var online = false
        val sent = mutableListOf<String>()
        val q = queue(null) { if (online) { sent += it.title; SubmitResult.SENT } else SubmitResult.RETRY }
        q.add(listen("a")); q.add(listen("b"))
        advanceTimeBy(5_000)
        assertTrue(sent.isEmpty())
        assertEquals(2, q.size)
        online = true
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), sent)
        assertEquals(0, q.size)
    }

    @Test fun dropsListensTheServiceRejects() = runTest {
        val sent = mutableListOf<String>()
        val q = queue(null) { if (it.title == "bad") SubmitResult.REJECTED else { sent += it.title; SubmitResult.SENT } }
        q.add(listen("bad")); q.add(listen("good"))
        advanceUntilIdle()
        assertEquals(listOf("good"), sent)
        assertEquals(0, q.size)
    }

    @Test fun dropsListensOlderThanTwoWeeksWithoutSendingThem() = runTest {
        val sent = mutableListOf<String>()
        val q = queue(null) { sent += it.title; SubmitResult.SENT }
        q.add(listen("old", now - 15L * 24 * 3600))
        advanceUntilIdle()
        assertTrue(sent.isEmpty())
        assertEquals(0, q.size)
    }

    @Test fun waitsWithoutAnAccountThenSendsWhenFlushed() = runTest {
        var connected = false
        val sent = mutableListOf<String>()
        val q = queue(null, ready = { connected }) { sent += it.title; SubmitResult.SENT }
        q.add(listen("a"))
        advanceUntilIdle()
        assertEquals(1, q.size)
        connected = true
        q.flush()
        advanceUntilIdle()
        assertEquals(listOf("a"), sent)
    }

    @Test fun survivesARestartAndClearForgetsEverything() = runTest {
        val file = java.io.File(tmp.root, "scrobbles.json")
        val offline = queue(file) { SubmitResult.RETRY }
        offline.add(listen("a")); offline.add(listen("b"))
        advanceTimeBy(500)
        assertTrue(file.isFile)

        val sent = mutableListOf<String>()
        val restarted = queue(file, ready = { false }) { sent += it.title; SubmitResult.SENT }
        assertEquals(2, restarted.size)

        restarted.clear()
        assertEquals(0, restarted.size)
        assertFalse(file.exists())
        offline.clear()
    }

    @Test fun ignoresAnUnreadableQueueFile() = runTest {
        val file = java.io.File(tmp.root, "scrobbles.json").apply { writeText("not json") }
        assertEquals(0, queue(file) { SubmitResult.SENT }.size)
    }
}
