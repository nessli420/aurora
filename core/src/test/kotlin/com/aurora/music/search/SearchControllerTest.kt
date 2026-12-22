package com.aurora.music.search

import com.aurora.music.data.SearchResults
import com.aurora.music.data.SearchSourceChoice
import com.aurora.music.data.ServerType
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchControllerTest {
    private fun song(title: String, seconds: Int = 200, year: Int = 0, artist: String = "Artist") = Song(title, title, artist, "", "", seconds, year = year)

    private inner class Fake : SearchBackend {
        override var sources = listOf(SearchSourceChoice("library", "Library"), SearchSourceChoice("discovery", "YouTube Music"), SearchSourceChoice("spotify", "Spotify"), SearchSourceChoice("soundcloud", "SoundCloud"))
        override var offline = false
        val asked = ArrayList<String>()
        var loaded: SearchIndex? = SearchIndex(listOf(song("Blue Monday", year = 1983), song("Blue"), song("Red", year = 1983)), emptyList())
        val loading = CompletableDeferred<SearchIndex>()
        var answer: suspend (String) -> SearchResults = { SearchResults(listOf(song("remote $it"))) }
        var saved = emptyList<LyricMatch>()
        var genius: suspend () -> List<LyricMatch> = { emptyList() }
        override fun catalogue(source: String) = when (source) { "discovery" -> ServerType.YOUTUBE_MUSIC; "spotify" -> ServerType.SPOTIFY; "soundcloud", "soundcloud-long-form" -> ServerType.SOUNDCLOUD; else -> null }
        override fun readyIndex() = loaded
        override suspend fun index() = loaded ?: loading.await()
        var warmed = 0
        override fun warm() { warmed++ }
        override suspend fun ask(text: String, source: String): SearchResults { asked += text; return answer(text) }
        override suspend fun withDurations(results: SearchResults) = results.copy(songs = results.songs.map { if (it.durationSec > 0) it else it.copy(durationSec = 100) })
        val scatteredToo = ArrayList<Boolean>()
        override fun savedLyrics(phrase: String, scattered: Boolean): List<LyricMatch> { scatteredToo += scattered; return saved }
        override fun distinct(results: SearchResults) = results.copy(songs = results.songs.groupBy { it.title }.values.map { it.maxBy(Song::bitrateKbps) }.reversed())
        override fun current(results: SearchResults) = results.copy(songs = results.songs.map { it.copy(streamUrl = "now") })
        override suspend fun lyricsOnline(phrase: String): List<LyricMatch> { asked += "lyrics $phrase"; return genius() }
    }

    private val fake = Fake()
    private fun TestScope.controller(source: String) = SearchController(this, fake, { "problem" }, StandardTestDispatcher(testScheduler)).apply { refreshSources(); selectSource(source); runCurrent() }
    private val SearchController.titles get() = state.value.results.songs.map { it.title }

    @Test fun theLibraryAnswersEachKeystrokeAndTheServerOnlyAPause() = runTest {
        val search = controller("library")
        for (typed in listOf("b", "bl", "blu", "blue")) { search.onQuery(typed); runCurrent(); assertEquals(listOf("Blue", "Blue Monday"), search.titles); advanceTimeBy(100) }
        assertTrue(fake.asked.isEmpty())
        assertTrue(search.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("blue"), fake.asked)
        assertEquals(listOf("Blue", "Blue Monday", "remote blue"), search.titles)
        assertFalse(search.state.value.loading)
    }

    @Test fun anOlderAnswerNeverReplacesANewerOne() = runTest {
        val search = controller("discovery")
        // a source that ignores being cancelled and answers late
        fake.answer = { text -> withContext(NonCancellable) { delay(if (text == "old") 5_000 else 10) }; SearchResults(listOf(song(text))) }
        search.onQuery("old"); advanceTimeBy(400)
        search.onQuery("new"); advanceTimeBy(400)
        assertEquals(listOf("new"), search.titles)
        advanceUntilIdle()
        assertEquals(listOf("old", "new"), fake.asked)
        assertEquals(listOf("new"), search.titles)
    }

    @Test fun aCatalogueNarrowsWhatIsThereWhileTypingAndRemembersAnswers() = runTest {
        val search = controller("discovery")
        fake.answer = { text -> if (text == "blu") SearchResults(listOf(song("Blue"), song("Blur"))) else SearchResults(listOf(song("Blue"), song("Blue Jeans"))) }
        search.onQuery("blu"); advanceUntilIdle()
        search.onQuery("blue"); runCurrent()
        assertEquals(listOf("Blue"), search.titles)
        advanceUntilIdle()
        assertEquals(listOf("Blue", "Blue Jeans"), search.titles)
        search.onQuery("blu"); runCurrent()
        assertEquals(listOf("Blue", "Blur"), search.titles)
        assertFalse(search.state.value.loading)
        assertEquals(listOf("blu", "blue"), fake.asked)
    }

    @Test fun aServerThatFailsLeavesTheLibrarysAnswer() = runTest {
        val search = controller("library")
        fake.answer = { error("down") }
        search.onQuery("blue"); advanceUntilIdle()
        assertEquals(listOf("Blue", "Blue Monday"), search.titles)
        assertNull(search.state.value.error)
        search.selectSource("discovery"); advanceUntilIdle()
        assertEquals("problem", search.state.value.error)
    }

    @Test fun aFailedSearchCanBeTriedAgain() = runTest {
        val search = controller("discovery")
        fake.answer = { error("down") }
        search.onQuery("blue"); advanceUntilIdle()
        assertEquals("problem", search.state.value.error)
        fake.answer = { SearchResults(listOf(song("Blue"))) }
        search.run(); runCurrent()
        assertNull(search.state.value.error)
        assertTrue(search.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("Blue"), search.titles)
        assertNull(search.state.value.error)
    }

    @Test fun theServerFillsInUntilTheLibraryIsLoaded() = runTest {
        val index = fake.loaded!!
        fake.loaded = null
        val search = controller("library")
        fake.answer = { SearchResults(listOf(song("Blue"))) }
        search.onQuery("blue"); advanceTimeBy(400)
        assertEquals(listOf("Blue"), search.titles)
        fake.loading.complete(index); advanceUntilIdle()
        assertEquals(listOf("Blue", "Blue Monday"), search.titles)
    }

    @Test fun aYearOnItsOwnListsTheLibraryWithoutAskingAnyone() = runTest {
        val search = controller("library")
        search.setFilters(SearchFilters(1980..1989)); advanceUntilIdle()
        assertEquals(setOf("Blue Monday", "Red"), search.titles.toSet())
        assertTrue(fake.asked.isEmpty())
        assertTrue(search.state.value.searching)
        assertEquals("year:1980-1989", search.typed)
        search.selectSource("discovery"); advanceUntilIdle()
        assertEquals(SearchNote.NEEDS_WORDS, search.state.value.note)
        assertTrue(fake.asked.isEmpty())
    }

    @Test fun wordsFromElsewhereAreSearchedWithoutTheFiltersOfTheLastSearch() = runTest {
        val search = controller("library")
        search.setFilters(SearchFilters(1980..1989)); advanceUntilIdle()
        search.speak("blue"); advanceUntilIdle()
        assertEquals("Blue", search.titles.first())
        assertEquals("blue", search.typed)
        assertEquals("blue", fake.asked.last())
    }

    @Test fun cataloguesSayWhatTheyCantDo() = runTest {
        val search = controller("discovery")
        fake.answer = { SearchResults(listOf(song("Song")), listOf(Album("a", "Old", "", "", 1980, 1), Album("b", "New", "", "", 2020, 1))) }
        search.onQuery("x year:1980"); advanceUntilIdle()
        assertEquals(SearchNote.ALBUM_YEARS_ONLY, search.state.value.note)
        assertEquals(listOf("Old"), search.state.value.results.albums.map { it.title })
        assertTrue(search.titles.isEmpty())
        search.selectSource("soundcloud"); search.onQuery("lyrics:hello there"); advanceUntilIdle()
        assertEquals(SearchNote.NO_LYRICS, search.state.value.note)
        assertEquals(listOf("x"), fake.asked)
        search.selectSource("spotify"); search.onQuery("x year:90s"); advanceUntilIdle()
        assertEquals("x year:1990-1999", fake.asked.last())
        assertEquals(listOf("Song"), search.titles)
    }

    @Test fun lyricsReadFromFilesLaterDoNotAskGeniusAgain() = runTest {
        val search = controller("library")
        search.setFilters(SearchFilters(lyrics = true)); search.onQuery("some words"); runCurrent()
        search.lyricsAdded(); runCurrent()
        advanceUntilIdle()
        assertEquals(listOf("lyrics some words"), fake.asked)
        search.lyricsAdded(); advanceUntilIdle()
        assertEquals(listOf("lyrics some words"), fake.asked)
        assertFalse(search.state.value.loading)
    }

    @Test fun lyricsComeFromWhatIsSavedAndThenFromGenius() = runTest {
        val search = controller("library")
        fake.saved = listOf(LyricMatch("Blue", "Artist", "saved line"))
        fake.genius = { listOf(LyricMatch("Red", "Artist", "online line"), LyricMatch("Not mine", "Artist", "")) }
        search.setFilters(SearchFilters(lyrics = true)); search.onQuery("some words"); runCurrent()
        assertEquals(listOf("Blue"), search.titles)
        assertEquals(SearchNote.LYRICS_GENIUS, search.state.value.note)
        advanceUntilIdle()
        assertEquals(listOf("Blue", "Red"), search.titles)
        assertEquals("online line", search.state.value.results.lyricLines["Red"])
        assertEquals(listOf("lyrics some words"), fake.asked)
        fake.offline = true; fake.asked.clear()
        search.onQuery("some words more"); advanceUntilIdle()
        assertEquals(SearchNote.LYRICS_SAVED, search.state.value.note)
        assertTrue(fake.asked.isEmpty())
    }

    @Test fun aRememberedLineFindsItsSongInAPlainSearch() = runTest {
        val search = controller("library")
        fake.saved = listOf(LyricMatch("Red", "Artist", "how does it feel"))
        fake.answer = { SearchResults() }
        search.onQuery("how does it"); advanceUntilIdle()
        assertEquals(listOf("Red"), search.titles)
        assertEquals("how does it feel", search.state.value.results.lyricLines["Red"])
        assertFalse(true in fake.scatteredToo)
        search.setFilters(SearchFilters(lyrics = true)); runCurrent()
        assertTrue(fake.scatteredToo.last())
    }

    @Test fun anEmptyAnswerIsAskedForAgain() = runTest {
        val search = controller("spotify")
        // what a request that failed looks like
        fake.answer = { SearchResults() }
        search.onQuery("blue"); advanceUntilIdle()
        search.onQuery("blu")
        fake.answer = { SearchResults(listOf(song("Blue"))) }
        search.onQuery("blue"); advanceUntilIdle()
        assertEquals(listOf("Blue"), search.titles)
        assertEquals(listOf("blue", "blue"), fake.asked)
    }

    @Test fun anotherSourcesCopyIsNotListedBesideYours() = runTest {
        val search = controller("library")
        fake.loaded = SearchIndex(listOf(song("Blue").copy(id = "flac", bitrateKbps = 900), song("Blue Monday")), emptyList())
        fake.answer = { SearchResults(listOf(song("Blue").copy(id = "mp3", bitrateKbps = 320), song("Blue Jeans"))) }
        search.onQuery("blue"); advanceUntilIdle()
        assertEquals(listOf("Blue", "Blue Jeans", "Blue Monday"), search.titles)
        assertEquals("flac", search.state.value.results.songs.first().id)
        assertTrue(search.state.value.results.songs.all { it.streamUrl == "now" })
    }

    @Test fun whatOnlyTheServerHasIsRankedAmongTheRest() = runTest {
        val search = controller("library")
        fake.loaded = SearchIndex(listOf(song("Blue Monday"), song("True Blue")), listOf(Album("b", "Blue Lines", "", "", 0, 1)))
        fake.answer = { SearchResults(listOf(song("Blue Jeans"), song("Blue"), song("True Blue")), listOf(Album("a", "Blue", "", "", 0, 1))) }
        search.onQuery("blue"); runCurrent()
        assertEquals(listOf("Blue Monday", "True Blue"), search.titles)
        advanceUntilIdle()
        // added since the library was read, and just what was typed
        assertEquals(listOf("Blue", "Blue Jeans", "Blue Monday", "True Blue"), search.titles)
        assertEquals(listOf("Blue", "Blue Lines"), search.state.value.results.albums.map { it.title })
    }

    @Test fun whatIsOnScreenOnlyMovesForABetterMatchWhenTheLibraryComesIn() = runTest {
        val tracks = List(30) { song("Track $it", artist = "Queen") }
        fake.loaded = null
        val search = controller("library")
        fake.answer = { SearchResults(listOf(tracks[7], tracks[3])) }
        search.onQuery("queen"); advanceTimeBy(400)
        assertEquals(listOf("Track 7", "Track 3"), search.titles)
        fake.loading.complete(SearchIndex(tracks + song("Queen"), emptyList())); advanceUntilIdle()
        assertEquals(listOf("Queen", "Track 7", "Track 3", "Track 0", "Track 1"), search.titles.take(5))
        assertEquals(31, search.titles.toSet().size)
    }

    @Test fun aListIsKnownByTheSearchItCameFrom() = runTest {
        val search = controller("library")
        search.onQuery("blue"); runCurrent()
        val blue = search.state.value.resultsFor
        advanceUntilIdle()
        // the server's additions belong to the same list
        assertEquals(blue, search.state.value.resultsFor)
        fake.loaded = null
        search.onQuery("red"); runCurrent()
        assertEquals(listOf("Blue", "Blue Monday", "remote blue"), search.titles)
        assertEquals(blue, search.state.value.resultsFor)
        advanceTimeBy(400)
        assertEquals(listOf("remote red"), search.titles)
        assertFalse(blue == search.state.value.resultsFor)
        fake.loading.complete(SearchIndex(emptyList(), emptyList())); advanceUntilIdle()
    }

    @Test fun oldResultsAreNotShownUnderWordsTheyDontHave() = runTest {
        val search = controller("discovery")
        search.onQuery("queen"); advanceUntilIdle()
        assertEquals(listOf("remote queen"), search.titles)
        search.onQuery("abba"); runCurrent()
        assertTrue(search.titles.isEmpty())
        assertTrue(search.state.value.loading)
        advanceUntilIdle()
        assertEquals(listOf("remote abba"), search.titles)
    }

    @Test fun aMisspeltWordKeepsItsAnswerWhileItGoesOn() = runTest {
        val search = controller("discovery")
        fake.answer = { SearchResults(listOf(song("Bohemian Rhapsody"))) }
        search.onQuery("bohemain"); advanceUntilIdle()
        search.onQuery("bohemain r"); runCurrent()
        assertEquals(listOf("Bohemian Rhapsody"), search.titles)
        assertTrue(search.state.value.loading)
    }

    @Test fun aLetterTakenBackStartsFromWhatIsOnScreen() = runTest {
        val search = controller("discovery")
        fake.answer = { text -> SearchResults(if (text == "blu") listOf(song("Blue"), song("Blur")) else listOf(song(text))) }
        search.onQuery("blu"); advanceUntilIdle()
        search.onQuery("blue"); advanceUntilIdle()
        search.onQuery("blu"); runCurrent()
        search.onQuery("blur"); runCurrent()
        assertEquals(listOf("Blur"), search.titles)
        assertEquals(listOf("blu", "blue"), fake.asked)
    }

    @Test fun aRecentSearchComesBackTheWayItWasMade() = runTest {
        val search = controller("library")
        search.setFilters(SearchFilters(1980..1989, 0..239)); search.onQuery("blue")
        val recent = search.typed
        search.setFilters(SearchFilters(lyrics = true)); search.onQuery("")
        search.recall(recent); runCurrent()
        assertEquals("blue", search.state.value.query)
        assertEquals(SearchFilters(1980..1989, 0..239), search.state.value.filters)
        assertEquals(listOf("Blue Monday"), search.titles)
        // the year can be changed again
        search.setFilters(SearchFilters()); runCurrent()
        assertEquals(listOf("Blue", "Blue Monday"), search.titles)
        search.recall("lyrics:some words")
        assertEquals("some words", search.state.value.query)
        assertEquals(SearchFilters(lyrics = true), search.state.value.filters)
        search.recall("queen lyrics:gunpowder year:1974")
        assertEquals("queen lyrics:gunpowder", search.state.value.query)
        assertEquals(SearchFilters(1974..1974), search.state.value.filters)
        search.recall("red")
        assertEquals(SearchFilters(), search.state.value.filters)
    }

    @Test fun thePickedSourceIsBackAfterATunnel() = runTest {
        val search = controller("library")
        val sources = fake.sources
        fake.sources = emptyList(); search.refreshSources()
        fake.sources = sources; search.refreshSources()
        assertEquals("library", search.state.value.selectedSource)
        // unless another one was picked, or it is gone
        search.selectSource("spotify")
        fake.sources = sources.filter { it.id != "spotify" }; search.refreshSources()
        assertEquals("discovery", search.state.value.selectedSource)
    }

    @Test fun aYearAndALengthTogetherAreNotAskedOfYouTubeMusic() = runTest {
        val search = controller("discovery")
        search.onQuery("queen year:1970s length:3-5"); advanceUntilIdle()
        assertEquals(SearchNote.YEAR_OR_LENGTH, search.state.value.note)
        assertTrue(fake.asked.isEmpty())
        assertFalse(search.state.value.loading)
        search.selectSource("spotify"); advanceUntilIdle()
        assertEquals(SearchNote.LENGTH_AFTERWARDS, search.state.value.note)
    }

    @Test fun theLibraryIsOnlyReadAheadWhereItIsSearched() = runTest {
        val search = controller("spotify")
        search.open()
        assertEquals(0, fake.warmed)
        search.selectSource("library")
        assertEquals(1, fake.warmed)
    }

    @Test fun clearingTheTextClearsTheResults() = runTest {
        val search = controller("library")
        search.onQuery("blue"); runCurrent()
        search.onQuery(""); runCurrent()
        assertTrue(search.titles.isEmpty())
        assertFalse(search.state.value.loading)
        assertNull(search.state.value.note)
        advanceUntilIdle()
        assertTrue(fake.asked.isEmpty())
    }
}
