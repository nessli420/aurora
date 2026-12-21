package com.aurora.music.data

import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlaylistEditsTest {
    private fun song(id: String) = Song(id, id, "artist", "album", "", 200)
    private fun page(vararg ids: String, count: Int = ids.size) =
        DetailData(DetailInfo("Mix", "", "", 0, false, count, "Playlist"), ids.map(::song))
    private fun DetailData.ids() = tracks.map { it.id }

    @Test fun removedSongsStayGoneWhenTheServiceIsBehind() {
        val edits = PlaylistEdits().remove(listOf(song("b")))
        val shown = edits.over(page("a", "b", "c", "b"))
        assertEquals(listOf("a", "c"), shown.ids())
        assertEquals(2, shown.info.songCount)
        val caughtUp = page("a", "c")
        assertSame(caughtUp, edits.over(caughtUp))
    }

    @Test fun addedSongsShowAtTheEndOnce() {
        val edits = PlaylistEdits().add(listOf(song("c")))
        assertEquals(listOf("a", "b", "c"), edits.over(page("a", "b")).ids())
        assertEquals(3, edits.over(page("a", "b")).info.songCount)
        assertEquals(listOf("a", "b", "c"), edits.over(page("a", "b", "c")).ids())
    }

    @Test fun addedSongsWaitForTheLastPage() {
        val partial = page("a", "b", count = 50)
        assertSame(partial, PlaylistEdits().add(listOf(song("c"))).over(partial))
    }

    @Test fun theLastEditOfASongWins() {
        assertEquals(listOf("a", "b"), PlaylistEdits().remove(listOf(song("b"))).add(listOf(song("b"))).over(page("a")).ids())
        assertEquals(listOf("a"), PlaylistEdits().add(listOf(song("b"))).remove(listOf(song("b"))).over(page("a", "b")).ids())
    }
}
