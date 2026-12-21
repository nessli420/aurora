package com.aurora.music.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    private fun words(text: String) = SearchText.words(text).joinToString(" ")

    @Test fun accentsAndSpecialLettersFold() {
        assertEquals("beyonce", words("Beyoncé"))
        assertEquals("bjork", words("Björk"))
        assertEquals("sigur ros", words("Sigur Rós"))
        assertEquals("royksopp", words("Röyksopp"))
        assertEquals("mo", words("MØ"))
        assertEquals("gross", words("Groß"))
        assertEquals("motorhead", words("Moto\u0308rhead"))
        assertEquals("ισως", words("Ίσως").replace('ς', 'ς'))
        assertEquals("елка", words("Ёлка").replace('ё', 'е'))
    }

    @Test fun punctuationAndStylisedNamesFold() {
        assertEquals("dont stop", words("Don’t Stop"))
        assertEquals("kesha", words("Ke\$ha"))
        assertEquals("pink", words("P!nk"))
        assertEquals("simon and garfunkel", words("Simon & Garfunkel"))
        assertEquals("ac dc", words("AC/DC"))
        assertEquals("help", words("Help!"))
    }

    @Test fun otherScriptsKeepTheirMarks() {
        assertNotEquals(words("か"), words("が"))
        assertEquals("हिन्दी", words("हिन्दी"))
        assertEquals("宇多田ヒカル", words("宇多田ヒカル"))
    }

    @Test fun titlesOfOnlySymbolsKeepThem() {
        assertEquals("÷", words("÷"))
        assertTrue(SearchText.words("   ").isEmpty())
    }

    @Test fun namesScoreExactThenStartThenWord() {
        assertEquals(3, SearchText.matchScore("beyonce", "Beyoncé"))
        assertEquals(2, SearchText.matchScore("beyo", "Beyoncé"))
        assertEquals(1, SearchText.matchScore("side", "The Dark Side"))
        assertEquals(0, SearchText.matchScore("ide", "The Dark Side"))
        assertEquals(0, SearchText.matchScore("", "Anything"))
    }

    @Test fun distanceCountsSwapsAsOneAndStopsAtTheLimit() {
        assertEquals(0, SearchText.distance("queen", "queen", 2))
        assertEquals(1, SearchText.distance("qeuen", "queen", 2))
        assertEquals(1, SearchText.distance("quen", "queen", 2))
        assertEquals(2, SearchText.distance("abc", "xyz", 1))
        assertEquals(1, SearchText.distance("metalic", "metallica", 2, start = true))
    }
}
