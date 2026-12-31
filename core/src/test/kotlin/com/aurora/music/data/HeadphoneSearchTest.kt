package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadphoneSearchTest {
    private fun own(name: String, source: String = "oratory1990") = EqProfile(name, source, "$source/$name")
    private fun web(name: String) = EqProfile(name, "squig.link", name, EqProvider.SQUIG)
    private fun List<EqProfile>.names() = map { it.name }

    @Test fun aModelIsFoundHoweverItIsWritten() {
        for (query in listOf("hd600", "HD 600", "hd-600", "sennheiser 600", " 600 hd ")) assertTrue(query, HeadphoneSearch.matches("Sennheiser HD 600", query))
        for (query in listOf("hd 650", "", "-")) assertFalse(query, HeadphoneSearch.matches("Sennheiser HD 600", query))
    }

    @Test fun wholeWordsComeBeforePartsOfThem() {
        val found = listOf("Sennheiser HD 6000X", "Sennheiser HD 600 (worn pads)", "XHD 600", "Sennheiser HD 600").map { own(it) }
        for (query in listOf("hd 600", "hd600")) assertEquals(query, listOf("Sennheiser HD 600", "Sennheiser HD 600 (worn pads)"), HeadphoneSearch.ranked(found, query).names().take(2))
        assertEquals("Sennheiser HD 6000X", HeadphoneSearch.ranked(found, "hd 600")[2].name)
    }

    @Test fun theLibraryStandsFirstAmongEquallyGoodMatches() {
        val own = listOf(own("Moondrop Aria 2"), own("Moondrop Arial"))
        val web = listOf(web("Moondrop Aria"))
        assertEquals(listOf("Moondrop Aria 2", "Moondrop Aria", "Moondrop Arial"), HeadphoneSearch.merge(own, web, "aria").names())
        // rows somebody looks at don't move
        assertEquals(listOf("Moondrop Aria 2", "Moondrop Arial", "Moondrop Aria"), HeadphoneSearch.merge(own, web, "aria", append = true).names())
    }

    @Test fun theSameModelOfTwoSourcesStaysTwice() {
        assertEquals(2, HeadphoneSearch.merge(listOf(own("HD 600"), own("HD 600", "crinacle"), own("HD 600")), emptyList(), "hd 600").size)
    }

    @Test fun aShapeSaysWhatTheFiltersDoAndNotThePreamp() {
        val shape = CorrectionShape.of(ParsedEq(-6f, listOf(ParamBand(1_000f, 6f, 1f), ParamBand(8_000f, -4f, 1f))))
        assertEquals(6.0, shape.boostDb, .3)
        assertEquals(-4.0, shape.cutDb, .3)
        assertNull(shape.right)
        val flat = CorrectionShape.of(ParsedEq(-6f, emptyList()))
        assertEquals(0.0, flat.boostDb - flat.cutDb, .001)
    }

    @Test fun aShapeKeepsBothSidesApart() {
        val shape = CorrectionShape.of(ParsedEq(0f, listOf(ParamBand(100f, 2f, 1f)), left = listOf(ParamBand(3_000f, 5f, 2f)), right = listOf(ParamBand(3_000f, -5f, 2f))))
        assertEquals(5.0, shape.left.max(), .4)
        assertEquals(-5.0, shape.right!!.min(), .4)
        assertEquals(5.0, shape.boostDb, .4)
        assertEquals(-5.0, shape.cutDb, .4)
    }
}
