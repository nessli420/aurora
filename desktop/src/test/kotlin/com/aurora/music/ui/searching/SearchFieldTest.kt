package com.aurora.music.ui.searching

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.aurora.music.R
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Bidi

class SearchFieldTest {
    @After fun reset() = AppStrings.setLocale("")

    private val told = mutableListOf<String>()
    private fun FieldText.type(text: String, caret: Int) = type(TextFieldValue(text, TextRange(caret))) { told += it }

    @Test fun theCaretStaysWhereItIsWhileTypingAndGoesBehindTextFromElsewhere() {
        val field = FieldText("quen")
        assertEquals("on the way back to the page", TextRange(4), field.value.selection)
        field.type("queen", 3)
        field.follow("queen")
        assertEquals(TextRange(3), field.value.selection)
        // a recent search, a spoken one or a clear
        field.follow("queen live")
        assertEquals("queen live", field.value.text)
        assertEquals(TextRange(10), field.value.selection)
        field.follow("")
        assertEquals("", field.value.text)
        // the same recent search again
        field.follow("queen live")
        assertEquals("queen live", field.value.text)
        assertEquals(listOf("queen"), told)
    }

    @Test fun onlyNewWordsAreSearchedFor() {
        val field = FieldText("queen")
        field.type("queen", 0)
        assertEquals(TextRange(0), field.value.selection)
        assertTrue(told.isEmpty())
        field.type("queens", 6)
        field.type("queens", 2)
        assertEquals(listOf("queens"), told)
        field.selectAll()
        assertEquals(TextRange(0, 6), field.value.selection)
        assertEquals(listOf("queens"), told)
    }

    @Test fun theExamplesReadLeftToRightInEveryLanguage() {
        for (tag in listOf("ar", "ur")) {
            AppStrings.setLocale(tag)
            val hint = appString(R.string.search_typed_hint)
            val from = hint.indexOf("year:1994")
            val to = hint.indexOf("lyrics:…") + "lyrics:…".length
            assertTrue(tag, from > 0 && to > from)
            val bidi = Bidi(hint, Bidi.DIRECTION_RIGHT_TO_LEFT)
            val run = (0 until bidi.runCount).first { from in bidi.getRunStart(it) until bidi.getRunLimit(it) }
            assertTrue("$tag: the examples are torn apart", to <= bidi.getRunLimit(run))
            assertEquals("$tag: left to right", 0, bidi.getRunLevel(run) % 2)
        }
    }
}
