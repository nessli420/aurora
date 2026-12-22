package com.aurora.music.search

import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongListSearchTest {
    private fun song(title: String, artist: String, album: String = "", year: Int = 0, seconds: Int = 200) = Song("$title/$artist", title, artist, album, "", seconds, year = year)
    private val songs = listOf(song("Halo", "Beyoncé", "I Am... Sasha Fierce", 2008), song("Bohemian Rhapsody", "Queen", "A Night at the Opera", 1975, 355),
        song("Halo", "Beyoncé", "I Am... Sasha Fierce", 2008), song("Thunderstruck", "AC/DC"), song("Killer Queen", "Queen", "Sheer Heart Attack", 1974))
    private val list = SongListSearch(songs)
    private fun found(text: String) = list.find(text).map { songs[it].title }

    @Test fun aListIsSearchedLikeTheLibrary() {
        assertEquals(listOf("Halo", "Halo"), found("beyonce"))
        assertEquals(listOf("Halo", "Halo"), found("beyonse"))
        assertEquals(listOf("Bohemian Rhapsody"), found("rhapsody queen"))
        assertEquals(listOf("Bohemian Rhapsody"), found("night opera"))
        assertEquals(listOf("Thunderstruck"), found("acdc"))
        assertEquals(listOf("Thunderstruck"), found("struck"))
        assertEquals(listOf("Killer Queen"), found("queen year:1974"))
        assertEquals(listOf("Bohemian Rhapsody"), found("length:>5"))
    }

    @Test fun whatIsFoundStaysInTheListsOrder() {
        assertEquals(listOf(1, 4), list.find("queen"))
        assertEquals(songs.indices.toList(), list.find(""))
        assertEquals(songs.indices.toList(), list.find("  '"))
        assertTrue(found("metallica").isEmpty())
    }

    @Test fun aLongListIsNeverCut() {
        val many = List(3_000) { song("Song $it", "Someone") }
        assertEquals(3_000, SongListSearch(many).find("song").size)
    }

    // a name that is really there is no reason to guess at others
    @Test fun misspellingsAreOnlyGuessedWhereNothingMatches() {
        val names = listOf(song("Start", "A"), song("Smart", "B"))
        assertEquals(listOf(0), SongListSearch(names).find("start"))
        assertEquals(listOf(1), SongListSearch(names.drop(1) + song("Other", "C")).find("smrat").map { it + 1 })
    }
}
