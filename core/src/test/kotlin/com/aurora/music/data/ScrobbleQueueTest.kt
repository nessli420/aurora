package com.aurora.music.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class ScrobbleQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val now = 1_800_000_000L
    private fun listen(title: String, at: Long = now) = PendingScrobble("Artist", title, null, at)

    private fun queue(
        file: java.io.File? = null, ready: () -> Boolean = { true }, send: suspend (PendingScrobble) -> SubmitResult,
    ) = ScrobbleQueue(scope, file, nowSec = { now }, retryDelaysMs = listOf(10, 20), ready = ready, send = send)

    private fun eventually(check: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!check()) {
            if (System.nanoTime() > end) throw AssertionError("condition not reached in time")
            Thread.sleep(5)
        }
    }

    @Test fun sendsAtOnceWhenOnline() {
        val sent = CopyOnWriteArrayList<String>()
        val q = queue { sent += it.title; SubmitResult.SENT }
        q.add(listen("a"))
        eventually { q.size == 0 }
        assertEquals(listOf("a"), sent.toList())
    }

    @Test fun keepsListensWhileOfflineAndSendsThemInOrderOnceBack() {
        val online = AtomicBoolean(false)
        val attempts = CopyOnWriteArrayList<String>()
        val sent = CopyOnWriteArrayList<String>()
        val q = queue { attempts += it.title; if (online.get()) { sent += it.title; SubmitResult.SENT } else SubmitResult.RETRY }
        q.add(listen("a")); q.add(listen("b"))
        eventually { attempts.size >= 3 }
        assertTrue(sent.isEmpty())
        assertEquals(2, q.size)
        online.set(true)
        eventually { q.size == 0 }
        assertEquals(listOf("a", "b"), sent.toList())
    }

    @Test fun dropsListensTheServiceRejects() {
        val sent = CopyOnWriteArrayList<String>()
        val q = queue { if (it.title == "bad") SubmitResult.REJECTED else { sent += it.title; SubmitResult.SENT } }
        q.add(listen("bad")); q.add(listen("good"))
        eventually { q.size == 0 }
        assertEquals(listOf("good"), sent.toList())
    }

    @Test fun keepsEveryListenWhileTheLoginIsRefusedAndSendsThemAfterANewOne() {
        val login = AtomicReference("old")
        val attempts = CopyOnWriteArrayList<String>()
        val sent = CopyOnWriteArrayList<String>()
        val file = java.io.File(tmp.root, "scrobbles.json")
        val connected = AtomicBoolean(false)
        val q = queue(file, ready = { connected.get() }) {
            attempts += it.title
            if (login.get() == "old") SubmitResult.UNAUTHORIZED else { sent += it.title; SubmitResult.SENT }
        }
        listOf("a", "b", "c").forEach { q.add(listen(it)) }
        connected.set(true)
        q.flush()
        eventually { q.loginRefused.value }
        Thread.sleep(150)
        assertEquals(listOf("a", "b"), attempts.toList())
        assertEquals(3, q.size)
        assertEquals(3, queue(file, ready = { false }) { SubmitResult.SENT }.size)

        // the next listen asks once more, in case the service has changed its mind
        q.add(listen("d"))
        eventually { attempts.size == 4 }
        Thread.sleep(150)
        assertEquals(listOf("a", "b", "a", "b"), attempts.toList())
        assertEquals(4, q.size)

        login.set("new")
        q.loginChanged()
        eventually { q.size == 0 }
        assertEquals(listOf("a", "b", "c", "d"), sent.toList())
        assertFalse(q.loginRefused.value)
    }

    @Test fun aLoginThatComesWhileTheOldOneIsRefusedIsTriedAtOnce() {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<SubmitResult>()
        val attempts = CopyOnWriteArrayList<String>()
        val q = queue {
            attempts += it.title
            if (attempts.size == 1) { asked.complete(Unit); answer.await() } else SubmitResult.SENT
        }
        q.add(listen("a"))
        eventually { asked.isCompleted }
        q.loginChanged()
        answer.complete(SubmitResult.UNAUTHORIZED)
        eventually { q.size == 0 }
        assertEquals(listOf("a", "a"), attempts.toList())
        assertFalse(q.loginRefused.value)
    }

    @Test fun aListenThatIsRefusedByItselfDoesNotHoldUpTheOthers() {
        val sent = CopyOnWriteArrayList<String>()
        val q = queue { if (it.title == "odd") SubmitResult.UNAUTHORIZED else { sent += it.title; SubmitResult.SENT } }
        q.add(listen("odd"))
        eventually { q.loginRefused.value }
        assertEquals(1, q.size)
        q.add(listen("a")); q.add(listen("b"))
        eventually { q.flush(); q.size == 0 }
        assertEquals(listOf("a", "b"), sent.toList())
        assertFalse(q.loginRefused.value)
    }

    @Test fun dropsListensOlderThanTwoWeeksWithoutSendingThem() {
        val sent = CopyOnWriteArrayList<String>()
        val q = queue { sent += it.title; SubmitResult.SENT }
        q.add(listen("old", now - 15L * 24 * 3600))
        eventually { q.size == 0 }
        assertTrue(sent.isEmpty())
    }

    @Test fun waitsWithoutAnAccountThenSendsWhenFlushed() {
        val connected = AtomicBoolean(false)
        val sent = CopyOnWriteArrayList<String>()
        val q = queue(ready = { connected.get() }) { sent += it.title; SubmitResult.SENT }
        q.add(listen("a"))
        Thread.sleep(100)
        assertEquals(1, q.size)
        assertTrue(sent.isEmpty())
        connected.set(true)
        q.flush()
        eventually { q.size == 0 }
        assertEquals(listOf("a"), sent.toList())
    }

    @Test fun survivesARestartAndClearForgetsEverything() {
        val file = java.io.File(tmp.root, "scrobbles.json")
        val offline = queue(file, ready = { false }) { SubmitResult.RETRY }
        offline.add(listen("a")); offline.add(listen("b"))
        assertTrue(file.isFile)

        val restarted = queue(file, ready = { false }) { SubmitResult.SENT }
        assertEquals(2, restarted.size)

        restarted.clear()
        assertEquals(0, restarted.size)
        assertFalse(file.exists())
    }

    @Test fun ignoresAnUnreadableQueueFile() {
        val file = java.io.File(tmp.root, "scrobbles.json").apply { writeText("not json") }
        assertEquals(0, queue(file) { SubmitResult.SENT }.size)
    }
}
