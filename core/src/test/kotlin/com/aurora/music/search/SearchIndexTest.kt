package com.aurora.music.search

import com.aurora.music.data.SearchResults
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchIndexTest {
    private fun song(title: String, artist: String = "Someone", album: String = "Something", seconds: Int = 200, year: Int = 0, albumId: String = "") =
        Song("$artist/$title/$album", title, artist, album, "", seconds, albumId = albumId, year = year)
    private fun album(title: String, artist: String = "Someone", year: Int = 0) = Album("$artist/$title", title, artist, "", year, 10)
    private fun index(vararg songs: Song) = SearchIndex(songs.toList(), emptyList())
    private fun SearchIndex.titles(text: String, filters: SearchFilters = SearchFilters()) = search(SearchQuery.parse(text, filters)).songs.map { it.title }

    private val library = index(
        song("Halo", "Beyoncé", "I Am... Sasha Fierce", 261, 2008), song("Bohemian Rhapsody", "Queen", "A Night at the Opera", 355, 1975),
        song("Bohemian Rhapsody - Live Aid", "Queen", "Live Aid", 145, 1985), song("Killer Queen", "Queen", "Sheer Heart Attack", 180, 1974),
        song("Dancing Queen", "ABBA", "Arrival", 231, 1976), song("1999", "Prince", "1999", 379, 1982), song("Genie in a Bottle", "Christina Aguilera", "Christina Aguilera", 216, 1999),
        song("Thunderstruck", "AC/DC", "The Razors Edge", 292, 1990), song("Enter Sandman", "Metallica", "Metallica", 331, 1991),
        song("Don't Stop Me Now", "Queen", "Jazz", 209, 1978), song("Hoppípolla", "Sigur Rós", "Takk...", 268, 2005), song("99 Problems", "Jay-Z", "The Black Album", 235, 2003),
        song("Smells Like Teen Spirit", "Nirvana", "Nevermind", 301, 1991), song("宇多田の歌", "宇多田ヒカル", "初恋", 240, 2018),
    )

    @Test fun accentsAndPunctuationDontMatter() {
        assertEquals("Halo", library.titles("beyonce").first())
        assertEquals("Hoppípolla", library.titles("hoppipolla").first())
        assertEquals("Hoppípolla", library.titles("SIGUR RÓS").first())
        assertEquals("Thunderstruck", library.titles("acdc").first())
        assertEquals("Thunderstruck", library.titles("ac/dc").first())
        assertEquals("Thunderstruck", library.titles("ac dc").first())
        assertEquals("99 Problems", library.titles("jayz").first())
        assertEquals("Don't Stop Me Now", library.titles("dont stop").first())
    }

    @Test fun typosAreForgiven() {
        assertEquals("Halo", library.titles("beyonse").first())
        assertEquals("Bohemian Rhapsody", library.titles("bohemain rapsody").first())
        assertEquals("Enter Sandman", library.titles("metalica").first())
        assertEquals("Smells Like Teen Spirit", library.titles("nirvanna teen").first())
        assertEquals("Smells Like Teen Spirit", library.titles("smels like").first())
        assertTrue(library.titles("zzzzzz").isEmpty())
    }

    @Test fun wordsMatchInPartsInAnyOrderAndAcrossFields() {
        assertEquals("Bohemian Rhapsody", library.titles("rhapsody queen").first())
        assertEquals("Bohemian Rhapsody", library.titles("queen opera boh").first())
        assertEquals("Thunderstruck", library.titles("struck").first())
        assertEquals("宇多田の歌", library.titles("田ヒ").first())
        assertTrue(library.titles("queen metallica").isEmpty())
    }

    @Test fun smallWordsMayBeMissing() {
        assertEquals("99 Problems", library.titles("99 problems by jay-z").first())
        assertEquals("Thunderstruck", library.titles("the thunderstruck").first())
    }

    @Test fun exactComesBeforePrefixBeforeInsideBeforeTypo() {
        val index = index(song("Starlite"), song("Upstart"), song("Starting Over"), song("Start"), song("Smart"), song("Start Me Up"))
        assertEquals(listOf("Start", "Start Me Up", "Starting Over", "Upstart"), index.titles("start").take(4))
        val typo = index.titles("start").indexOf("Smart")
        assertTrue(typo == -1 || typo > 3)
    }

    @Test fun titleComesBeforeArtistBeforeAlbum() {
        val index = index(song("A", album = "Jazz"), song("B", artist = "Jazz"), song("Jazz"))
        assertEquals(listOf("Jazz", "B", "A"), index.titles("jazz"))
    }

    @Test fun aPlainNumberFindsTheTitleAndThenTheYear() {
        assertEquals(listOf("1999", "Genie in a Bottle"), library.titles("1999"))
        assertEquals("99 Problems", library.titles("99").first())
        assertEquals("Genie in a Bottle", library.titles("aguilera 1999").first())
        assertEquals("Bohemian Rhapsody", library.titles("queen 1975").first())
        assertEquals("Bohemian Rhapsody", library.titles("queen 5:55").first())
    }

    @Test fun yearAndLengthNarrow() {
        assertEquals(setOf("Thunderstruck", "Enter Sandman", "Smells Like Teen Spirit", "Genie in a Bottle"), library.titles("year:90s").toSet())
        assertEquals(listOf("Enter Sandman"), library.titles("metallica", SearchFilters(1990..1999)))
        assertEquals(setOf("Bohemian Rhapsody", "1999", "Enter Sandman", "Smells Like Teen Spirit"), library.titles("length:>5").toSet())
        assertEquals(listOf("Bohemian Rhapsody - Live Aid"), library.titles("queen length:<3"))
        assertTrue(library.titles("queen year:2020").isEmpty())
    }

    @Test fun aSongTakesItsAlbumsYear() {
        val record = album("Blue", "Joni Mitchell", 1971)
        val index = SearchIndex(listOf(song("Carey", "Joni Mitchell", "Blue", albumId = record.id)), listOf(record))
        assertEquals(listOf("Carey"), index.titles("year:1971"))
    }

    @Test fun filtersHideWhatTheyCantJudge() {
        val index = SearchIndex(listOf(song("Blue", year = 1994)), listOf(album("Blue", year = 1994), album("Blue Too", year = 2001)),
            listOf(Artist("a", "Blue", "", 0)), listOf(Playlist("p", "Blue", "", "", 3)))
        val plain = index.search(SearchQuery.parse("blue"))
        assertEquals(listOf(1, 2, 1, 1), listOf(plain.songs.size, plain.albums.size, plain.artists.size, plain.playlists.size))
        val year = index.search(SearchQuery.parse("blue year:1994"))
        assertEquals(listOf(1, 1, 0, 0), listOf(year.songs.size, year.albums.size, year.artists.size, year.playlists.size))
        val length = index.search(SearchQuery.parse("blue length:3"))
        assertEquals(listOf(1, 0, 0, 0), listOf(length.songs.size, length.albums.size, length.artists.size, length.playlists.size))
    }

    @Test fun aServersOwnAnswersAreRankedInAndNeverDoubled() {
        val own = song("Queen of Hearts")
        val added = song("Queen")
        val composer = song("Unrelated")
        val index = index(own)
        val found = SearchResults(listOf(composer, own, added))
        assertEquals(listOf("Queen", "Queen of Hearts", "Unrelated"), index.search(SearchQuery.parse("queen"), found).songs.map { it.title })
        assertEquals(emptyList<Song>(), index.search(SearchQuery.parse("queen year:1980"), found).songs)
    }

    @Test fun aServersReasonForASongOfYoursCountsToo() {
        val nocturne = song("Nocturne", year = 1990)
        val index = index(nocturne, song("Halo"))
        // found by its composer, which no name here has
        val found = SearchResults(listOf(nocturne))
        assertEquals(listOf("Nocturne"), index.search(SearchQuery.parse("chopin"), found).songs.map { it.title })
        assertEquals(listOf("Nocturne"), index.search(SearchQuery.parse("chopin year:1990"), found).songs.map { it.title })
        assertTrue(index.search(SearchQuery.parse("chopin year:1980"), found).songs.isEmpty())
        assertEquals(listOf("Halo", "Nocturne"), index.search(SearchQuery.parse("halo"), SearchResults(listOf(nocturne, nocturne))).songs.map { it.title })
    }

    @Test fun signsBetweenNamesDontHideASong() {
        val index = index(song("Bohemian Rhapsody", "Queen", "A Night at the Opera"), song("Bohemian Rhapsody - Live Aid", "Queen", "Live Aid"), song("2 + 2 = 5", "Radiohead"),
            song("+", "Ed Sheeran"), song("Shape of You", "Ed Sheeran", "÷"), song("Sing", "Ed Sheeran", "x"), song("Dog Days Are Over", "Florence + The Machine"),
            song("Où est la fête ?", "Quelqu’un"), song("Halo", "Beyoncé"))
        assertEquals("Bohemian Rhapsody", index.titles("Queen - Bohemian Rhapsody").first())
        assertEquals("Bohemian Rhapsody - Live Aid", index.titles("Bohemian Rhapsody - Live Aid").first())
        assertEquals("2 + 2 = 5", index.titles("2 + 2 = 5").first())
        assertEquals("Dog Days Are Over", index.titles("florence + the machine").first())
        assertEquals("Où est la fête ?", index.titles("Où est la fête ?").first())
        assertEquals("Halo", index.titles("halo ❤️").first())
        // a sign still counts where a name has it, and on its own
        assertEquals("Shape of You", index.titles("ed sheeran ÷").first())
        assertEquals(listOf("+"), index.titles("+"))
        assertTrue(index.titles("+ year:1990").isEmpty())
    }

    @Test fun onlyRealMisspellingsAreGuessed() {
        assertEquals(listOf("Halo"), index(song("Halo"), song("Hotel"), song("Hello"), song("Hole")).titles("halo"))
        assertEquals(listOf("Killer Queen"), index(song("Killer Queen"), song("Cum On Feel the Noize", "Quiet Riot")).titles("queen"))
        assertEquals(listOf("Halo"), index(song("Halo"), song("Hotel")).titles("hslo"))
    }

    @Test fun lettersWrittenApartAndTogetherAreTheSame() {
        val index = index(song("2 + 2 = 5"), song("Y M C A"), song("A / B"), song("R.E.M. in Concert"))
        assertEquals(listOf("2 + 2 = 5"), index.titles("2+2=5"))
        assertEquals(listOf("Y M C A"), index.titles("Y.M.C.A."))
        assertEquals(listOf("Y M C A"), index.titles("ymca"))
        assertEquals(listOf("A / B"), index.titles("a/b"))
        assertEquals(listOf("R.E.M. in Concert"), index.titles("rem"))
    }

    @Test fun koreanIsFoundAtEveryKeyOfASyllable() {
        val index = index(song("봄날", "방탄소년단"), song("사과", "누군가"))
        for (typed in listOf("ㅂ", "바", "방", "방ㅌ", "방타", "방탄", "방탄ㅅ", "방탄소", "방탄손", "방탄소녀", "방탄소년", "방탄소년ㄷ", "방탄소년다", "방탄소년단"))
            assertEquals(typed, "봄날", index.titles(typed).firstOrNull())
        for (typed in listOf("ㅅ", "사", "삭", "사고", "사과")) assertEquals(typed, "사과", index.titles(typed).firstOrNull())
        assertEquals(listOf("봄날"), index.titles("소년단"))
        // another vowel is another word, not a slip
        assertTrue(index.titles("방턴소년단").isEmpty())
    }

    @Test fun genreFindsSongsAfterTheirNames() {
        val index = index(song("Blue in Green").copy(genre = "Jazz"), song("Jazz Me Blues"), song("One", "Two").copy(genre = "Hip-Hop\u0000Rock"), song("Broken").copy(genre = "ÿþJ\u0000a"))
        assertEquals(listOf("Jazz Me Blues", "Blue in Green"), index.titles("jazz"))
        assertEquals(listOf("Blue in Green"), index.titles("green jazz"))
        assertEquals(listOf("One"), index.titles("hiphop two"))
        assertEquals(listOf("One"), index.titles("rock"))
    }

    @Test fun unknownYearsAndLengthsPassNoFilter() {
        val index = SearchIndex(listOf(song("Undated"), song("Old", year = 1948), song("Unmeasured", seconds = 0), song("Short", seconds = 90)),
            listOf(album("Undated Album"), album("Old Album", year = 1948)))
        val old = index.search(SearchQuery.parse("year:<1950"))
        assertEquals(listOf("Old"), old.songs.map { it.title })
        assertEquals(listOf("Old Album"), old.albums.map { it.title })
        assertEquals(listOf("Short"), index.titles("length:<3"))
    }

    @Test fun aFilterOnItsOwnListsAllItFits() {
        val index = SearchIndex(List(250) { song("Song $it", year = 1994) }, List(90) { album("Album $it", year = 1994) })
        val all = index.search(SearchQuery.parse("year:1990s"))
        assertEquals(250, all.songs.size)
        assertEquals(90, all.albums.size)
        assertEquals(SearchIndex.SONGS, index.titles("song year:1990s").size)
    }

    @Test fun anApostropheIsNothingToSearchFor() {
        assertTrue(library.titles("'").isEmpty())
        assertEquals(listOf("Thunderstruck"), library.titles("' year:1990"))
    }

    @Test fun lyricsFoundElsewhereLeadToYourOwnSongs() {
        val query = SearchQuery.parse("lyrics:is this the real life")
        val r = library.withLyrics(query, listOf(LyricMatch("Bohemian Rhapsody", "Queen", "Is this the real life?"), LyricMatch("Halo", "Someone Else", "no"), LyricMatch("Not Mine", "X", "no")))
        assertEquals(listOf("Bohemian Rhapsody"), r.songs.map { it.title })
        assertEquals("Is this the real life?", r.lyricLines[r.songs.single().id])
        assertTrue(library.withLyrics(SearchQuery.parse("year:1990 lyrics:is this"), listOf(LyricMatch("Bohemian Rhapsody", "Queen", ""))).songs.isEmpty())
    }

    @Test fun lyricsLeadToAnotherVersionWhereTheSongItselfIsMissing() {
        fun found(listed: String, vararg own: Song, text: String = "lyrics:is this") =
            index(*own).withLyrics(SearchQuery.parse(text), listOf(LyricMatch(listed, "Queen", ""))).songs.map { it.title }
        val remaster = song("Bohemian Rhapsody - Remastered 2011", "Queen", year = 2011)
        assertEquals(listOf(remaster.title), found("Bohemian Rhapsody", remaster))
        assertEquals(listOf("Under Pressure (Remastered)"), found("Under Pressure", song("Under Pressure (Remastered)", "Queen")))
        assertEquals(listOf("Under Pressure"), found("Under Pressure (feat. David Bowie) [Live]", song("Under Pressure", "Queen")))
        assertTrue(found("Pressure", song("Under Pressure", "Queen")).isEmpty())
        // the song itself comes alone, unless it is somebody else's or from another year
        assertEquals(listOf("Bohemian Rhapsody"), found("Bohemian Rhapsody", remaster, song("Bohemian Rhapsody", "Queen", year = 1975)))
        assertEquals(listOf(remaster.title), found("Bohemian Rhapsody", remaster, song("Bohemian Rhapsody", "Panic! At The Disco")))
        assertEquals(listOf(remaster.title), found("Bohemian Rhapsody", remaster, song("Bohemian Rhapsody", "Queen", year = 1975), text = "year:2011 lyrics:is this"))
    }

    @Test fun wordsBesideLyricsAreFoundLikeAnyOthers() {
        val line = listOf(LyricMatch("Killer Queen", "Queen", "Gunpowder, gelatine"), LyricMatch("Thunderstruck", "AC/DC", "gunpowder"))
        fun found(text: String) = library.withLyrics(SearchQuery.parse(text), line).songs.map { it.title }
        assertEquals(listOf("Killer Queen"), found("queen lyrics:gunpowder"))
        assertEquals(listOf("Killer Queen"), found("the queen lyrics:gunpowder"))
        assertEquals(listOf("Killer Queen"), found("queen - lyrics:gunpowder"))
        assertEquals(listOf("Thunderstruck"), found("acdc lyrics:gunpowder"))
        assertTrue(found("abba lyrics:gunpowder").isEmpty())
    }

    @Test fun aLargeLibraryAnswersWithinAKeystroke() {
        val syllables = listOf("ka", "lo", "mi", "ren", "tas", "vo", "shi", "gra", "bel", "dun", "for", "qui", "nex", "pal", "zu", "hem")
        val random = java.util.Random(7)
        fun word() = (0..1 + random.nextInt(3)).joinToString("") { syllables[random.nextInt(syllables.size)] }
        val songs = List(50_000) { i -> song("${word()} ${word()} $i", "${word()} ${word()}", word(), 100 + i % 300, 1950 + i % 70) }
        val index = SearchIndex(songs, emptyList())
        val queries = listOf("k", "ka", "kalo", "kalomi", "renvo tas", "graebl dunfro", "1999", "year:90s shi")
        queries.forEach { index.search(SearchQuery.parse(it)) }
        val worst = queries.maxOf { q -> val started = System.nanoTime(); index.search(SearchQuery.parse(q)); (System.nanoTime() - started) / 1_000_000 }
        println("slowest of ${queries.size} searches over 50,000 songs: $worst ms")
        assertTrue("took $worst ms", worst < 1_500)
    }
}
