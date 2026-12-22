package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongSelectionTest {
    private fun song(id: String) = Song(id, id, "Artist", "Album", "", 180)
    private val list = listOf("a", "b", "c", "d", "e").map(::song)
    private fun SongSelection.ids() = inOrder(list).map { it.id }

    @Test fun togglingPicksAndUnpicks() {
        val picked = SongSelection.NONE.toggle(list[3]).toggle(list[1])
        assertEquals(listOf("b", "d"), picked.ids())
        assertEquals(listOf("d"), picked.toggle(list[1]).ids())
        assertTrue(picked.toggle(list[1]).toggle(list[3]).isEmpty)
    }

    @Test fun aStretchFollowsItsAnchorBothWaysAndKeepsEarlierPicks() {
        val anchored = SongSelection.NONE.toggle(list[0]).toggle(list[2])
        val down = anchored.stretchTo(list[4], list)
        assertEquals(listOf("a", "c", "d", "e"), down.ids())
        assertEquals(listOf("a", "c", "d"), down.stretchTo(list[3], list).ids())
        assertEquals(listOf("a", "b", "c"), down.stretchTo(list[1], list).ids())
    }

    @Test fun aStretchWithNothingToStartFromPicksTheOneSong() {
        assertEquals(listOf("c"), SongSelection.NONE.stretchTo(list[2], list).ids())
        // the song it started from left the list
        assertEquals(listOf("c", "gone"), SongSelection.NONE.toggle(song("gone")).stretchTo(list[2], list).ids())
    }

    @Test fun aStretchGoesToTheRowThatWasTappedWhenAPlaylistHasASongTwice() {
        // d is in there twice, and so is a
        val twice = listOf("a", "b", "d", "c", "e", "d", "a", "f").map(::song)
        fun SongSelection.rows() = inOrder(twice).map { it.id }
        assertEquals(listOf("b", "d", "c", "e"), SongSelection.NONE.toggle(twice[1]).stretchTo(twice[5], twice).rows())
        assertEquals(listOf("d", "c", "e"), SongSelection.NONE.toggle(twice[5]).stretchTo(twice[3], twice).rows())
        assertEquals("from the first a, not from its copy", listOf("a", "b", "d", "c", "e"), SongSelection.NONE.toggle(twice[0]).stretchTo(twice[4], twice).rows())
        // the list was read again in between, which leaves only the ids to go by
        val again = twice.map { it.copy() }
        assertEquals(listOf("a", "d", "e"), SongSelection.NONE.toggle(twice[6]).stretchTo(again[4], again).inOrder(again).map { it.id })
    }

    @Test fun picksSurviveAFilterAndCountCopiesOnce() {
        val picked = SongSelection.NONE.toggle(list[4]).toggle(list[0])
        val filtered = listOf(list[0], list[2])
        assertEquals(listOf("a", "e"), picked.inOrder(filtered).map { it.id })
        assertFalse(picked.coversAll(filtered))
        val all = picked.withAll(filtered)
        assertTrue(all.coversAll(filtered))
        assertEquals(3, all.size)
        assertEquals(listOf("e"), all.without(filtered).ids())
        val twice = listOf(list[0], list[1], list[0])
        assertEquals(listOf("a"), SongSelection.NONE.toggle(list[0]).inOrder(twice).map { it.id })
        assertFalse(SongSelection.NONE.coversAll(emptyList()))
    }
}
