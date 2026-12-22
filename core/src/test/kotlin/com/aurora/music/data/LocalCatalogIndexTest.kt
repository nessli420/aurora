package com.aurora.music.data

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalCatalogIndexTest {
    private fun song(id: String, title: String, album: String = "Twenty Twenty", file: String = "$title.flac") =
        Song(id, title, "Djo", album, "", 0, path = "/music/album/$file")

    @Test fun folderTracksFollowTagOrderNotTitles() {
        val songs = listOf(song("a", "BNBG"), song("b", "Showtime"), song("c", "Personal Lies"), song("d", "Tentpole Shangrila"))
        val dirs = songs.associate { it.id to "/music/album" }
        val positions = mapOf("b" to 1, "c" to 2, "d" to 3, "a" to 10_001)
        val (_, here) = LocalCatalogIndex.browse("/music/album", "/music", songs, dirs, positions)
        assertEquals(listOf("Showtime", "Personal Lies", "Tentpole Shangrila", "BNBG"), here.map { it.title })
    }

    @Test fun untaggedTracksUseFilenamesAndAlbumsStayTogether() {
        val songs = listOf(
            song("a", "Zulu", album = "B", file = "01 zulu.mp3"),
            song("b", "Alpha", album = "B", file = "02 alpha.mp3"),
            song("c", "Second", album = "A"),
            song("d", "First", album = "A"),
        )
        val dirs = songs.associate { it.id to "/music/album" }
        val (_, here) = LocalCatalogIndex.browse("/music/album", "/music", songs, dirs, mapOf("c" to 2, "d" to 1))
        assertEquals(listOf("First", "Second", "Zulu", "Alpha"), here.map { it.title })
    }

    private fun credit(vararg artists: String, albumArtists: List<String?> = emptyList()) = LocalCatalogIndex.albumCredit(albumArtists, artists.toList())

    @Test fun aGuestOnOneTrackKeepsTheAlbumsArtist() {
        assertEquals("Daft Punk", credit("Daft Punk", "Daft Punk feat. Pharrell Williams", "Daft Punk"))
        assertEquals("Daft Punk", credit("Daft Punk feat. Pharrell Williams", "Daft Punk"))
        assertEquals("Daft Punk", credit("Daft Punk feat. Pharrell Williams", "Daft Punk, Julian Casablancas", "DAFT PUNK"))
        assertEquals("Queen", credit("Queen", "Queen & David Bowie"))
    }

    @Test fun aNameWithASeparatorInItStaysWhole() {
        assertEquals("Tyler, The Creator", credit("Tyler, The Creator feat. Kali Uchis", "Tyler, The Creator"))
        assertEquals("Earth, Wind & Fire", credit("Earth, Wind & Fire", "Earth, Wind & Fire with The Emotions"))
        assertEquals("Simon & Garfunkel", credit("Simon & Garfunkel", "Simon & Garfunkel"))
    }

    @Test fun theAlbumArtistTagComesFirst() {
        assertEquals("Santana", credit("Rob Thomas", "Lauryn Hill", albumArtists = listOf("Santana", null, " Santana ")))
        assertEquals("Various Artists", credit("Abba", "Abba", albumArtists = listOf("Various Artists")))
        // tags that contradict each other decide nothing
        assertEquals("Abba", credit("Abba", "Abba feat. Cher", albumArtists = listOf("One", "Two", "")))
    }

    @Test fun aRealCompilationStaysVarious() {
        assertEquals("Various Artists", credit("Abba", "Boney M.", "Cher"))
        assertEquals("Various Artists", credit("Pharrell Williams & Daft Punk", "Daft Punk"))
        assertEquals("Unknown Artist", credit("", " "))
    }
}
