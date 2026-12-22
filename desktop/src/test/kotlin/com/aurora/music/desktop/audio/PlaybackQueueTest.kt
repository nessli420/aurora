package com.aurora.music.desktop.audio

import com.aurora.music.model.Song
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PlaybackQueueTest {
    private fun song(id: String) = Song(id, id, "Artist", "Album", "", 60, streamUrl = "file:///$id.flac")
    private fun queue(vararg ids: String, start: Int = 0) = PlaybackQueue(Random(3)).apply { set(ids.map(::song), start) }
    private fun PlaybackQueue.ids() = entries.map { it.song.id }

    @Test fun nextAndPreviousFollowMedia3RepeatSemantics() {
        val queue = queue("a", "b", "c", start = 2)
        assertEquals(-1, queue.next(auto = true))
        assertEquals(1, queue.previous())
        queue.repeat = RepeatMode.ALL
        assertEquals(0, queue.next(auto = true))
        assertEquals(2, queue.previous(0))
        queue.repeat = RepeatMode.ONE
        assertEquals(2, queue.next(auto = true))
        assertEquals(-1, queue.next(auto = false))
        assertEquals(-1, queue.previous(0))
    }

    @Test fun editsKeepTheCurrentEntry() {
        val queue = queue("a", "b", "c", "d", start = 2)
        queue.insert(0, listOf(song("x")))
        assertEquals("c", queue.current?.song?.id)
        queue.move(3, 0)
        assertEquals(listOf("c", "x", "a", "b", "d"), queue.ids())
        assertEquals(0, queue.index)
        queue.move(1, 4)
        assertEquals(0, queue.index)
        queue.remove(1, 3)
        assertEquals(listOf("c", "d", "x"), queue.ids())
        assertEquals("c", queue.current?.song?.id)
        queue.append(listOf(song("y")))
        assertEquals(listOf("c", "d", "x", "y"), queue.ids())
    }

    @Test fun removingTheCurrentEntryMovesToTheNextOrEnds() {
        val queue = queue("a", "b", "c", start = 1)
        queue.remove(1)
        assertEquals("c", queue.current?.song?.id)
        assertFalse(queue.removedPastEnd)
        queue.remove(1)
        assertEquals("a", queue.current?.song?.id)
        assertTrue(queue.removedPastEnd)
        queue.repeat = RepeatMode.ALL
        queue.append(listOf(song("z")))
        queue.select(1)
        queue.remove(1)
        assertEquals(0, queue.index)
        assertFalse(queue.removedPastEnd)
    }

    @Test fun theRestOfTheListGoesBehindItsSongsButBeforeWhatWasAdded() {
        val queue = queue("a", "b", "c")
        queue.append(listOf(song("last"), song("b")))
        queue.insert(1, listOf(song("next")))
        queue.fill(listOf(song("d"), song("e")))
        assertEquals(listOf("a", "next", "b", "c", "d", "e", "last", "b"), queue.ids())
        assertEquals("a", queue.current?.song?.id)
        queue.set(listOf(song("x")), 0)
        queue.fill(listOf(song("y")))
        assertEquals("a new list starts afresh", listOf("x", "y"), queue.ids())
    }

    @Test fun theRestOfAShuffledListIsMixedInAndKnowsItsPlace() {
        val queue = PlaybackQueue(Random(3)).apply { set(List(10) { song("$it") }, 0) }
        queue.setShuffle(ShuffleTarget.ON)
        val before = queue.ids()
        queue.append(listOf(song("last")))
        queue.fill(List(90) { song("${10 + it}") })
        assertEquals("what plays now and next stays", before.take(2), queue.ids().take(2))
        assertEquals("last", queue.ids().last())
        assertTrue(queue.ids().subList(2, 12).any { it.toInt() >= 10 })
        assertEquals(List(100) { "$it" }, queue.restoreIds)
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(List(100) { "$it" } + "last", queue.ids())
    }

    @Test fun nothingComesBackIntoAQueueTheListHasLeft() {
        val queue = queue("a", "b")
        queue.append(listOf(song("x")))
        queue.remove(0, 2)
        queue.fill(listOf(song("c")))
        assertEquals(listOf("x"), queue.ids())
        queue.clear()
        queue.fill(listOf(song("c")))
        assertEquals(emptyList<String>(), queue.ids())
    }

    @Test fun shuffleMovesTheCurrentFirstAndRestoresTheOriginalOrder() {
        val queue = queue("a", "b", "c", "d", "e", start = 3)
        queue.setShuffle(ShuffleTarget.ON)
        assertTrue(queue.shuffle)
        assertEquals(0, queue.index)
        assertEquals("d", queue.current?.song?.id)
        assertEquals(setOf("a", "b", "c", "d", "e"), queue.ids().toSet())
        assertEquals(listOf("a", "b", "c", "d", "e"), queue.restoreIds)
        queue.append(listOf(song("f")))
        queue.remove(queue.ids().indexOf("b"))
        queue.setShuffle(ShuffleTarget.TOGGLE)
        assertFalse(queue.shuffle)
        assertNull(queue.restoreIds)
        assertEquals(listOf("a", "c", "d", "e", "f"), queue.ids())
        assertEquals("d", queue.current?.song?.id)
    }

    @Test fun providedOrderIsAdoptedWithoutReorderingAndHandlesDuplicates() {
        val queue = queue("c", "a", "b", "a")
        queue.setShuffle(ShuffleTarget.ON, listOf("a", "a", "b", "c"))
        assertEquals(listOf("c", "a", "b", "a"), queue.ids())
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(listOf("a", "a", "b", "c"), queue.ids())
        assertEquals(listOf(2L, 4L, 3L, 1L), queue.entries.map { it.uid })
    }

    @Test fun whatWasPickedToPlayNextStaysNextWhenShuffleGoesOff() {
        val queue = queue("a", "b", "c", "d", "e", start = 1)
        queue.setShuffle(ShuffleTarget.ON)
        queue.insert(1, listOf(song("x"), song("e")))
        queue.append(listOf(song("last")))
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(listOf("a", "b", "x", "e", "c", "d", "e", "last"), queue.ids())
        assertEquals("b", queue.current?.song?.id)
        assertEquals(1, queue.index)
    }

    @Test fun theListGoesOnBehindAPickedSongThatPlaysWhenShuffleGoesOff() {
        val queue = queue("a", "b", "c", "d", "e", start = 1)
        queue.setShuffle(ShuffleTarget.ON)
        queue.insert(1, listOf(song("x")))
        queue.select(1)
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(listOf("a", "b", "x", "c", "d", "e"), queue.ids())
        assertEquals("x", queue.current?.song?.id)
    }

    @Test fun anotherVersionOfASongTakesOverItsPlaceInTheList() {
        val queue = queue("a", "b", "c", "d", start = 1)
        queue.setShuffle(ShuffleTarget.ON)
        queue.insert(1, listOf(song("x")))
        queue.renew(0)
        queue.renew(1)
        queue.replace(2, song(queue[2].song.id).copy(streamUrl = "file:///other.flac"))
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(listOf("a", "b", "x", "c", "d"), queue.ids())
        assertEquals("b", queue.current?.song?.id)
    }

    @Test fun aListThatArrivesLateLeavesPickedSongsWhereTheyAre() {
        val queue = queue("a", "c", start = 1)
        // a song of the list among them, before the list's own is there
        queue.insert(2, listOf(song("x"), song("b")))
        queue.fill(listOf(song("b"), song("d")))
        queue.setShuffle(ShuffleTarget.OFF, listOf("a", "b", "c", "d"))
        assertEquals(listOf("a", "b", "c", "x", "b", "d"), queue.ids())
        assertEquals("c", queue.current?.song?.id)
    }

    @Test fun replacingKeepsTheEntryOnlyForTheSameStream() {
        val queue = queue("a", "b")
        val uid = queue[0].uid
        queue.replace(0, song("a").copy(title = "Renamed"))
        assertEquals(uid, queue[0].uid)
        assertEquals("Renamed", queue[0].song.title)
        queue.replace(0, song("other"))
        assertNotEquals(uid, queue[0].uid)
    }

    @Test fun newQueueForgetsAStaleRestoreOrder() {
        val queue = queue("a", "b", "c")
        queue.setShuffle(ShuffleTarget.ON)
        queue.set(listOf(song("x"), song("y")), 1)
        assertEquals(listOf("x", "y"), queue.restoreIds)
        queue.setShuffle(ShuffleTarget.OFF)
        assertEquals(listOf("x", "y"), queue.ids())
        assertEquals(1, queue.index)
    }
}
