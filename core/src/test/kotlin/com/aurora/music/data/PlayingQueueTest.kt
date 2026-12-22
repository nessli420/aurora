package com.aurora.music.data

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
