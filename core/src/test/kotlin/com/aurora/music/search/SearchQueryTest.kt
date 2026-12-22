package com.aurora.music.search

import com.aurora.music.data.SearchResults
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
    private fun years(text: String) = SearchQuery.parse("year:$text").years
    private fun length(text: String) = SearchQuery.parse("length:$text").seconds

    @Test fun yearsAreReadInEveryForm() {
        assertEquals(1994..1994, years("1994"))
        assertEquals(1990..1999, years("90s"))
        assertEquals(1990..1999, years("1990s"))
        assertEquals(2010..2019, years("10s"))
        assertEquals(1990..1995, years("1990-1995"))
        assertEquals(2001..2999, years(">2000"))
        assertEquals(2000..2999, years(">=2000"))
        assertEquals(0..1979, years("<1980"))
        assertEquals(1994..2999, years("1994-"))
        assertEquals(1990..1999, years("199"))
    }

    @Test fun lengthsAreReadInEveryForm() {
        assertEquals(223..227, length("3:45"))
        assertEquals(180..239, length("3"))
        assertEquals(180..300, length("3-5"))
        assertEquals(180..270, length("3:00-4:30"))
        assertEquals(0..179, length("<3"))
        assertEquals(0..179, length("<3:00"))
        assertEquals(601..86400, length(">10"))
        assertEquals(601..86400, length(">10:00"))
        assertEquals(88..92, length("90s"))
        assertEquals(3603..3607, length("1:00:05"))
        assertEquals(223..227, SearchQuery.parse("duration:3:45").seconds)
    }

    @Test fun filtersLeaveTheWordsAlone() {
        val q = SearchQuery.parse("blue year:1994 monday length:3-5")
        assertEquals("blue monday", q.text)
        assertEquals(1994..1994, q.years)
        assertEquals(180..300, q.seconds)
        assertEquals("blue", SearchQuery.parse("Year: 1994 blue").text)
        assertEquals(1994..1994, SearchQuery.parse("Year: 1994 blue").years)
    }

    @Test fun aFilterStillBeingTypedIsNoWord() {
        assertEquals("blue", SearchQuery.parse("blue year:").text)
        assertEquals("blue", SearchQuery.parse("blue length:>").text)
        assertNull(SearchQuery.parse("blue year:").years)
    }

    @Test fun plainNumbersStayWords() {
        val q = SearchQuery.parse("1999")
        assertEquals("1999", q.text)
        assertNull(q.years)
        assertEquals("Year: abc", SearchQuery.parse("Year: abc").text.let { "Year: $it" })
        assertEquals("year:abc", SearchQuery.parse("year:abc").text)
    }

    @Test fun lyricsTakeTheRestOfTheLine() {
        val q = SearchQuery.parse("queen lyrics:is this the real life")
        assertEquals("queen", q.text)
        assertEquals("is this the real life", q.lyrics)
        assertEquals("real life", SearchQuery.parse("lyrics:\"real life\"").lyrics)
        assertEquals("real life", SearchQuery.parse("real life", SearchFilters(lyrics = true)).lyrics)
        val both = SearchQuery.parse("lyrics:real life year:1975")
        assertEquals("real life", both.lyrics)
        assertEquals(1975..1975, both.years)
    }

    @Test fun pickedFiltersComeBackFromTheirText() {
        for (filters in listOf(SearchFilters(1990..1999), SearchFilters(seconds = 0..179), SearchFilters(seconds = 601..86400), SearchFilters(seconds = 180..300),
            SearchFilters(1994..1994, 300..600, true), SearchFilters(2000..2999), SearchFilters(0..1979))) {
            val q = SearchQuery.parse(filters.with("real life"))
            assertEquals(filters.years, q.years)
            assertEquals(filters.seconds, q.seconds)
            assertEquals("real life", if (filters.lyrics) q.lyrics else q.text)
        }
    }

    @Test fun narrowingDropsWhatIsUnknown() {
        val songs = listOf(Song("a", "A", "", "", "", 200, year = 1994), Song("b", "B", "", "", "", 200), Song("c", "C", "", "", "", 400, year = 1994))
        val q = SearchQuery.parse("year:1994 length:<5")
        assertEquals(listOf("a"), q.narrow(SearchResults(songs)).songs.map { it.id })
        assertEquals(listOf("a", "b"), q.narrow(SearchResults(songs), trustYears = true).songs.map { it.id })
        assertTrue(SearchQuery.parse("x").narrow(SearchResults(songs)).songs.size == 3)
    }

    @Test fun lessThanDoesNotTakeWhatIsUnknown() {
        val songs = listOf(Song("undated", "A", "", "", "", 200), Song("unmeasured", "B", "", "", "", 0, year = 1970), Song("fits", "C", "", "", "", 100, year = 1970))
        val albums = listOf(Album("undated", "A", "", "", 0, 1), Album("fits", "C", "", "", 1970, 1))
        val before = SearchQuery.parse("year:<1980")
        assertEquals(listOf("unmeasured", "fits"), before.narrow(SearchResults(songs, albums)).songs.map { it.id })
        assertEquals(listOf("fits"), before.narrow(SearchResults(songs, albums)).albums.map { it.id })
        // spotify was asked for the years itself
        assertEquals(listOf("undated", "unmeasured", "fits"), before.narrow(SearchResults(songs, albums), trustYears = true).songs.map { it.id })
        assertEquals(2, before.narrow(SearchResults(songs, albums), trustYears = true).albums.size)
        assertEquals(listOf("fits"), SearchQuery.parse("length:<3").narrow(SearchResults(songs)).songs.map { it.id })
    }

    @Test fun signsAloneAreNothingTyped() {
        assertTrue(SearchQuery.parse("'").isBlank)
        assertTrue(!SearchQuery.parse("' year:1994").isBlank)
        assertTrue(!SearchQuery.parse("+").isBlank)
    }
}
