package com.aurora.music.data

import com.aurora.music.model.SpokenPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayingQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private fun tracks(vararg ids: String) = ids.map { SavedTrack(id = it, streamUrl = "https://music.example/$it") }

    @Test fun marksAreKeptForSongsStillInTheQueue() {
        val queue = playingQueue(tracks("a", "b", "c"), 2, 61_500, 1, shuffle = true, shuffleOrder = listOf("c", "b", "a"),
            autoplay = setOf("c", "gone"), smartShuffle = true, smartPicks = setOf("gone", "b"), origin = "album:1")
        assertEquals(listOf("c"), queue.autoplay)
        assertEquals(listOf("b"), queue.smartPicks)
        assertEquals(true, queue.smartShuffle)
        assertEquals(61, queue.positionSec)
        val plain = playingQueue(tracks("a"), -1, -1, 0, shuffle = false, shuffleOrder = listOf("a"),
            autoplay = emptySet(), smartShuffle = true, smartPicks = emptySet(), origin = null)
        assertEquals(SavedQueue(tracks("a")), plain)
    }

    @Test fun aQueueThatIsStillComingInIsNotTakenForAShorterOne() {
        val whole = tracks("a", "b", "c", "b", "d")
        assertTrue(whole.holds(listOf("c", "b"), 2))
        assertTrue(whole.holds(listOf("a"), 0))
        assertFalse("a queue of its own", whole.holds(listOf("c", "b"), 0))
        assertFalse("songs that were never delivered from it", whole.holds(listOf("a"), -1))
        assertFalse("all of it", whole.holds(listOf("a", "b", "c", "b", "d"), 0))
        assertFalse("past its end", whole.holds(listOf("d", "e"), 4))
        assertFalse(emptyList<SavedTrack>().holds(listOf("a"), 0))
        // a restore leaves out what can't play, and its places count without them
        val queue = SavedQueue(listOf(SavedTrack(id = "x", streamUrl = ""), SavedTrack(id = null, streamUrl = "https://music.example/n")) + whole)
        assertEquals(whole, queue.playable)
        assertEquals(emptyList<SavedTrack>(), SavedQueue(null).playable)
    }

    private val book = listOf(0L, 600_000L).map { SpokenPart("book", startMs = it, durationMs = 600_000, totalDurationMs = 1_200_000) }
    private val bookQueue = SavedQueue(tracks("one", "two").mapIndexed { i, track -> track.copy(spokenPart = book[i]) }, currentIndex = 0, positionSec = 60)

    @Test fun aBookHeardFurtherSinceTheQueueWasSavedComesBackThere() {
        val points = ResumePoints(folder.root)
        assertEquals("never heard here", bookQueue, bookQueue.caughtUp(1_000, points, PlaybackPrefs()))
        points.recordSpoken(book[1], 125_000, now = 2_000)
        val there = bookQueue.copy(currentIndex = 1, positionSec = 125)
        assertEquals(there, bookQueue.caughtUp(1_000, points, PlaybackPrefs()))
        assertEquals("saved by a version that wrote no time", there, bookQueue.caughtUp(0, points, PlaybackPrefs()))
        // resuming was off meanwhile, so the queue went on without the place
        assertEquals("the queue is newer", bookQueue, bookQueue.caughtUp(3_000, points, PlaybackPrefs()))
        assertEquals(bookQueue, bookQueue.caughtUp(1_000, points, PlaybackPrefs(resumeLongTracks = false)))
        val elsewhere = bookQueue.copy(tracks = bookQueue.tracks!!.map { it.copy(spokenPart = it.spokenPart!!.copy(resumeUpdatedAtMs = 5_000, resumeMs = 60_000)) })
        assertEquals("another device was later", elsewhere, elsewhere.caughtUp(1_000, points, PlaybackPrefs()))
    }

    @Test fun aFinishedBookOrOneLeftNearbyKeepsTheQueuesOwnPlace() {
        val points = ResumePoints(folder.root)
        points.recordSpoken(book[0], 80_000, now = 2_000)
        assertEquals(bookQueue, bookQueue.caughtUp(1_000, points, PlaybackPrefs()))
        points.markSpokenFinished("book", true, now = 3_000)
        assertEquals(bookQueue, bookQueue.caughtUp(1_000, points, PlaybackPrefs()))
    }

    @Test fun aPodcastHeardFurtherSinceTheQueueWasSavedComesBackThere() {
        val points = ResumePoints(folder.root)
        val queue = SavedQueue(tracks("song", "podcast:a").map { it.copy(durationSec = 3_600) }, currentIndex = 1, positionSec = 60)
        points.record("podcast:a", 1_800, 3_600, now = 2_000)
        assertEquals(queue.copy(positionSec = 1_800), queue.caughtUp(1_000, points, PlaybackPrefs()))
        assertEquals(queue, queue.caughtUp(3_000, points, PlaybackPrefs()))
        assertEquals(queue, queue.caughtUp(1_000, points, PlaybackPrefs(resumePodcasts = false)))
        assertEquals("music has no place", queue.copy(currentIndex = 0), queue.copy(currentIndex = 0).caughtUp(1_000, points, PlaybackPrefs()))
    }

    @Test fun aQueueKnowsWhenItWasSavedAfterARestart() {
        val store = QueueStore(folder.root)
        val before = System.currentTimeMillis()
        store.save("alice", bookQueue)
        store.flushNow()
        assertTrue(QueueStore(folder.root).savedAtMs("alice") >= before)
        Thread.sleep(5)
        val later = System.currentTimeMillis()
        // only the place moves on, which is written to a file of its own
        store.save("alice", bookQueue.copy(positionSec = 90))
        store.flushNow()
        QueueStore(folder.root).let { assertEquals(90, it.get("alice")?.positionSec); assertTrue(it.savedAtMs("alice") >= later) }
        assertEquals(0L, store.savedAtMs("bob"))
    }

    @Test fun aMovingPlaceIsSavedNowAndThenAndExactlyOnPause() {
        val store = QueueStore(folder.root)
        var now = 0L
        val saver = QueueSaver(store) { now }
        val queue = SavedQueue(tracks("a", "b"))
        fun saved() = store.get("alice")?.positionSec
        saver.save("alice", queue, playing = true)
        now += 5_000
        saver.save("alice", queue.copy(positionSec = 5), playing = true)
        assertEquals(0, saved())
        now += 10_000
        saver.save("alice", queue.copy(positionSec = 15), playing = true)
        assertEquals(15, saved())
        now += 2_000
        saver.save("alice", queue.copy(positionSec = 17), playing = false)
        assertEquals(17, saved())
        now += 1_000
        saver.save("alice", queue.copy(currentIndex = 1, positionSec = 0), playing = true)
        assertEquals(1, store.get("alice")?.currentIndex)
        now += 1_000
        saver.save("alice", queue.copy(currentIndex = 1, positionSec = 1), playing = true, force = true)
        assertEquals(1, saved())
        assertNull(store.get("bob"))
        saver.save("bob", queue.copy(currentIndex = 1, positionSec = 2), playing = true)
        assertEquals(2, store.get("bob")?.positionSec)
    }
}
