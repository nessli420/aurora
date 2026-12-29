package com.aurora.music.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
class RatingQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = File(tmp.root, "ratings_queue.json")
    private fun song(mbid: String, value: Int) = PendingRating(RatingKind.SONG, mbid, value)

    private fun TestScope.queue(file: File? = null, batch: Int = 10, ready: () -> Boolean = { true }, send: suspend (List<PendingRating>) -> SubmitResult) =
        RatingQueue(backgroundScope, file, listOf(1_000, 2_000, 5_000), ready, batch, send = send)

    // what a new start of the app finds
    private fun TestScope.reopened() = queue(file, ready = { false }) { SubmitResult.SENT }.pending.value.values.toList()

    // holds the first request until it is answered
    private class Held(private val then: (List<PendingRating>) -> SubmitResult = { SubmitResult.SENT }) {
        val requests = ArrayList<List<PendingRating>>()
        val answer = CompletableDeferred<SubmitResult>()
        suspend fun send(items: List<PendingRating>): SubmitResult {
            requests += items
            return if (requests.size == 1) answer.await() else then(items)
        }
    }

    @Test fun sendsAtOnceAndManyInOneRequest() = runTest {
        var connected = false
        val requests = ArrayList<List<PendingRating>>()
        val q = queue(batch = 3, ready = { connected }) { requests += it; SubmitResult.SENT }
        val items = List(4) { song("$it", it) } + PendingRating(RatingKind.ALBUM, "album", 5)
        items.forEach(q::put)
        runCurrent()
        assertEquals(5, q.size)
        assertTrue(requests.isEmpty())
        connected = true
        q.flush()
        runCurrent()
        assertEquals(items.chunked(3), requests)
        assertEquals(0, q.size)
        assertEquals(0L, currentTime)
    }

    @Test fun oneThatMustWaitLeavesTheOthersAlone() = runTest {
        var held = setOf("a", "c")
        val requests = ArrayList<List<PendingRating>>()
        val q = RatingQueue(backgroundScope, file, batch = 1, held = { it in held }) { requests += it; SubmitResult.SENT }
        listOf("a", "b", "c", "d").forEach { q.put(song(it, 3)) }
        runCurrent()
        assertEquals(listOf("b", "d"), requests.flatten().map { it.mbid })
        q.drop("c")
        held = emptySet()
        q.flush()
        runCurrent()
        assertEquals(listOf("b", "d", "a"), requests.flatten().map { it.mbid })
        assertEquals(0, q.size)
    }

    @Test fun aNewerRatingReplacesTheWaitingOne() = runTest {
        var connected = false
        val requests = ArrayList<List<PendingRating>>()
        val q = queue(ready = { connected }) { requests += it; SubmitResult.SENT }
        q.put(song("a", 5)); q.put(song("b", 3)); q.put(song("a", 0))
        assertEquals(song("a", 0), q.waiting("a"))
        assertEquals(mapOf("a" to song("a", 0), "b" to song("b", 3)), q.pending.value)
        connected = true
        q.flush()
        runCurrent()
        assertEquals(listOf(listOf(song("a", 0), song("b", 3))), requests)
        assertNull(q.waiting("a"))
    }

    @Test fun whatWaitsCanGetANewId() = runTest {
        val held = Held()
        val q = queue(file, batch = 1, send = held::send)
        q.put(song("a", 5)); q.put(song("b", 3)); q.put(song("c", 1))
        runCurrent()
        q.move("a", "new"); q.move("b", "c"); q.move("nothing", "b")
        assertEquals(mapOf("c" to song("c", 1), "new" to song("new", 5)), q.pending.value)
        assertTrue(q.flushNow())
        assertEquals(listOf(song("c", 1), song("new", 5)), reopened())
        // the answer is for the old id, so the new one is still sent
        held.answer.complete(SubmitResult.SENT)
        runCurrent()
        assertEquals(listOf(song("a", 5), song("c", 1), song("new", 5)), held.requests.flatten())
        assertEquals(0, q.size)
    }

    @Test fun aRatingReplacedOnItsWayIsSentAfterwardsWhateverTheOlderOneGot() {
        for (answer in SubmitResult.entries) runTest {
            val held = Held()
            val q = queue(file, batch = 1, send = held::send)
            q.put(song("a", 2))
            runCurrent()
            q.put(song("a", 4))
            assertEquals(song("a", 4), q.waiting("a"))
            held.answer.complete(answer)
            runCurrent()
            if (answer == SubmitResult.UNAUTHORIZED) {
                assertEquals(song("a", 4), q.waiting("a"))
                q.loginChanged()
            }
            advanceTimeBy(1_001)
            assertEquals("$answer", listOf(listOf(song("a", 2)), listOf(song("a", 4))), held.requests)
            assertEquals("$answer", 0, q.size)
            assertTrue(q.flushNow())
            assertEquals(emptyList<PendingRating>(), reopened())
        }
    }

    @Test fun waitsLongerEachTimeWhileTheServiceIsBusyAndStartsOverOnceItAnswers() = runTest {
        val times = ArrayList<Long>()
        val q = queue(batch = 1) { times += currentTime; if (times.size in listOf(5, 7)) SubmitResult.SENT else SubmitResult.RETRY }
        q.put(song("a", 5)); q.put(song("b", 4))
        advanceTimeBy(14_001)
        assertEquals(listOf(0L, 1_000L, 3_000L, 8_000L, 13_000L, 13_000L, 14_000L), times)
        assertEquals(0, q.size)
        assertFalse(q.loginRefused.value)
    }

    @Test fun aNewRatingANewLoginOrAChangedConnectionEndsThePause() {
        val changes = listOf<(RatingQueue) -> Unit>({ it.flush() }, { it.put(song("b", 4)) }, { it.clear(); it.loginChanged(); it.put(song("a", 3)) })
        for (change in changes) runTest {
            var online = false
            val times = ArrayList<Long>()
            val q = RatingQueue(backgroundScope, null, batch = 10) { times += currentTime; if (online) SubmitResult.SENT else throw IOException("offline") }
            q.put(song("a", 5))
            advanceTimeBy(526_000)
            times.clear()
            // too early, so it waits from the start again
            q.flush()
            advanceTimeBy(15_001)
            assertEquals(listOf(526_000L, 541_000L), times)
            online = true
            change(q)
            runCurrent()
            assertEquals(541_001L, times.last())
            assertEquals(3, times.size)
            assertEquals(0, q.size)
        }
    }

    @Test fun weeksOfflineLoseNothingAndOnlyTheNewestIsSent() = runTest {
        var online = false
        val sent = ArrayList<PendingRating>()
        val q = RatingQueue(backgroundScope, file, batch = 10) { if (!online) throw IOException("offline") else { sent += it; SubmitResult.SENT } }
        q.put(song("a", 1)); q.put(song("b", 2))
        advanceTimeBy(40L * 24 * 3600 * 1000)
        q.put(song("a", 5))
        assertTrue(q.flushNow())
        assertEquals(listOf(song("a", 5), song("b", 2)), reopened())
        online = true
        advanceTimeBy(300_001)
        assertEquals(listOf(song("a", 5), song("b", 2)), sent)
        assertEquals(0, q.size)
    }

    @Test fun everyRatingIsOnDiskBeforeItIsSentAndGoneAfterwards() = runTest {
        val onDisk = ArrayList<List<PendingRating>>()
        val q = queue(file, batch = 1) { onDisk += reopened(); SubmitResult.SENT }
        q.put(song("a", 5)); q.put(PendingRating(RatingKind.ALBUM, "b", 0))
        runCurrent()
        assertEquals(listOf(listOf(song("a", 5), PendingRating(RatingKind.ALBUM, "b", 0)), listOf(PendingRating(RatingKind.ALBUM, "b", 0))), onDisk)
        assertTrue(q.flushNow())
        assertEquals(emptyList<PendingRating>(), reopened())
    }

    @Test fun aFullDiskKeepsNoRatingThatWasReplacedOrBelongsToTheLastAccount() = runTest {
        var full = false
        var connected = false
        for (last in listOf<(RatingQueue) -> Unit>({ connected = true; it.flush(); runCurrent() }, { it.clear() })) {
            full = false; connected = false
            val q = RatingQueue(backgroundScope, file, ready = { connected }, batch = 10,
                persist = { file, bytes -> if (full) throw IOException("disk full") else persistBackupFileAtomically(file, bytes) }) { SubmitResult.SENT }
            q.put(song("a", 2))
            assertTrue(q.flushNow())
            full = true
            q.put(song("a", 5))
            assertFalse(q.flushNow())
            assertEquals("what still waits is better old than gone", listOf(song("a", 2)), reopened())
            last(q)
            assertEquals(0, q.size)
            assertTrue(q.flushNow())
            assertEquals(emptyList<PendingRating>(), reopened())
        }
    }

    @Test fun whatWaitedIsSentAfterARestart() = runTest {
        val before = queue(file, ready = { false }) { SubmitResult.SENT }
        before.put(song("a", 5)); before.put(PendingRating(RatingKind.ALBUM, "b", 0))
        assertTrue(before.flushNow())
        val sent = ArrayList<PendingRating>()
        val after = queue(file) { sent += it; SubmitResult.SENT }
        assertEquals(before.pending.value, after.pending.value)
        after.flush()
        runCurrent()
        assertEquals(listOf(song("a", 5), PendingRating(RatingKind.ALBUM, "b", 0)), sent)
    }

    @Test fun aRefusedLoginKeepsEverythingForTheNextOne() = runTest {
        var login = "old"
        val requests = ArrayList<List<PendingRating>>()
        val q = queue(file) { requests += it; if (login == "old") SubmitResult.UNAUTHORIZED else SubmitResult.SENT }
        q.put(song("a", 5)); q.put(song("b", 4))
        runCurrent()
        assertTrue(q.loginRefused.value)
        advanceTimeBy(24L * 3600 * 1000)
        assertEquals(1, requests.size)
        assertEquals(2, q.size)
        // a new rating asks once more, in case the service has changed its mind
        q.put(song("c", 3))
        advanceTimeBy(24L * 3600 * 1000)
        assertEquals(2, requests.size)
        assertEquals(3, reopened().size)

        login = "new"
        q.loginChanged()
        assertFalse(q.loginRefused.value)
        runCurrent()
        assertEquals(listOf(song("a", 5), song("b", 4), song("c", 3)), requests.last())
        assertEquals(0, q.size)
        assertFalse(q.loginRefused.value)
    }

    @Test fun aLoginThatComesWhileTheOldOneFailsIsTriedAtOnce() {
        for (answer in listOf(SubmitResult.UNAUTHORIZED, SubmitResult.RETRY)) runTest {
            val held = Held()
            val q = queue(send = held::send)
            q.put(song("a", 5))
            runCurrent()
            q.loginChanged()
            held.answer.complete(answer)
            runCurrent()
            assertEquals("$answer", 2, held.requests.size)
            assertEquals(0, q.size)
            assertFalse(q.loginRefused.value)
        }
    }

    @Test fun badOnesInABatchDoNotTakeTheGoodOnesWithThem() {
        for (bad in listOf(setOf("0"), setOf("3"), setOf("6"), setOf("1", "2", "5"), (0..6).map { "$it" }.toSet())) runTest {
            val sent = ArrayList<String>()
            var requests = 0
            val q = queue(batch = 7) { items ->
                requests++
                if (items.any { it.mbid in bad }) SubmitResult.REJECTED else { sent += items.map { it.mbid }; SubmitResult.SENT }
            }
            repeat(9) { q.put(song("$it", 3)) }
            runCurrent()
            assertEquals("$bad", (0..8).map { "$it" } - bad, sent.sorted())
            assertEquals("$bad", 0, q.size)
            assertTrue("$bad took $requests", requests <= 2 + 5 * bad.size)
        }
    }

    @Test fun clearingWhileSendingForgetsEverythingAndTheAnswerThatStillComes() {
        for (answer in SubmitResult.entries) runTest {
            val held = Held()
            val q = queue(file, batch = 1, send = held::send)
            q.put(song("a", 5)); q.put(song("b", 4))
            runCurrent()
            q.clear()
            assertEquals(0, q.size)
            // the next account gives the same rating
            q.put(song("a", 5))
            held.answer.complete(answer)
            runCurrent()
            assertFalse(q.loginRefused.value)
            advanceTimeBy(1_001)
            assertEquals("$answer", listOf(listOf(song("a", 5)), listOf(song("a", 5))), held.requests)
            assertEquals(0, q.size)
            assertTrue(q.flushNow())
            assertEquals(emptyList<PendingRating>(), reopened())
        }
    }

    @Test fun clearingAlsoForgetsThatTheLoginWasRefused() = runTest {
        val q = queue { SubmitResult.UNAUTHORIZED }
        q.put(song("a", 5))
        runCurrent()
        assertTrue(q.loginRefused.value)
        q.clear()
        assertFalse(q.loginRefused.value)
    }

    @Test fun anUnreadableFileIsPutAsideAndTheQueueGoesOn() = runTest {
        for (broken in listOf("not json", """[{"kind":"SONG","mbid":"a""", """{"a":1}""")) {
            file.writeText(broken)
            val q = queue(file, ready = { false }) { SubmitResult.SENT }
            assertEquals(0, q.size)
            assertTrue(unreadableCopies(file).any { it.readText() == broken })
            q.put(song("a", 5))
            assertTrue(q.flushNow())
            assertEquals(listOf(song("a", 5)), reopened())
        }
    }

    @Test fun signingOutLeavesNoUnreadableCopyBehind() = runTest {
        file.writeText("not json")
        val q = queue(file, ready = { false }) { SubmitResult.SENT }
        assertEquals(1, unreadableCopies(file).size)
        q.clear()
        assertEquals(emptyList<File>(), unreadableCopies(file))
    }

    @Test fun entriesThatMakeNoSenseDoNotTakeTheOthersWithThem() = runTest {
        file.writeText("""[null,{},{"kind":"PLANET","mbid":"x","value":1},{"kind":"SONG","mbid":" ","value":1},{"kind":"SONG","mbid":"y"},{"kind":"ALBUM","mbid":"a","value":4}]""")
        assertEquals(listOf(PendingRating(RatingKind.ALBUM, "a", 4)), reopened())
        file.writeText("")
        assertEquals(emptyList<PendingRating>(), reopened())
    }

    @Test fun ratingsFromManyThreadsAllArriveAndTheLastOneWins() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val site = ConcurrentHashMap<String, Int>()
            val q = RatingQueue(scope, file, listOf(1), batch = 3) { items ->
                if ((0..9).random() == 0) SubmitResult.RETRY else { items.forEach { site[it.mbid] = it.value }; SubmitResult.SENT }
            }
            List(8) { n -> thread { for (value in 1..200) q.put(song("$n", value)) } }.forEach { it.join() }
            runBlocking { withTimeout(60_000) { q.pending.first { it.isEmpty() } } }
            assertEquals((0..7).associate { "$it" to 200 }, site.toMap())
        } finally {
            scope.cancel()
        }
    }
}
