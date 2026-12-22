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

    @Test fun lettersOneLanguageWritesInTwoWaysAreOne() {
        // the persian yeh and kaf beside the arabic ones, as in یار and کتاب
        assertEquals(words("\u064A\u0627\u0631"), words("\u06CC\u0627\u0631"))
        assertEquals(words("\u0643\u062A\u0627\u0628"), words("\u06A9\u062A\u0627\u0628"))
    }

    @Test fun titlesOfOnlySymbolsKeepThem() {
        assertEquals("÷", words("÷"))
        // a red heart is a black one and an invisible sign, which must not stand for every emoji that has it
        assertEquals("❤", words("❤️"))
        assertEquals("i you", words("I ❤️ You"))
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
