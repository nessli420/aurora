package com.aurora.music.data

import com.aurora.music.model.Album
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenShelvesTest {
    private fun album(title: String, type: String = "") = Album(title, title, "", "", 0, 1, releaseType = type)

    @Test fun booksAndShowsLeaveTheAlbumsInTheirOwnOrder() {
        val shelves = SpokenShelves.split(listOf(album("Zeta"), album("river", "Audiobook"), album("Climbing", "Podcast"),
            album("EP", "ep"), album("Atlas", "audiobook"), album("Alpha")))
        assertEquals(listOf("Zeta", "EP", "Alpha"), shelves.albums.map { it.title })
        assertEquals(listOf("Atlas", "river"), shelves.audiobooks.map { it.title })
        assertEquals(listOf("Climbing"), shelves.shows.map { it.title })
    }
}
