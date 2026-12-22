package com.aurora.music.util

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DecimalInputTest {
    @Test fun commaAndPointAreBothTheDecimalMark() {
        for (text in listOf("98,5", "98.5", " 98,5 ", "+98.5")) assertEquals(text, 98.5, parseDecimal(text)!!, 0.0)
        assertEquals(-3.25, parseDecimal(" -3,25 ")!!, 0.0)
        assertEquals(-3.25, parseDecimal("−3,25")!!, 0.0)
        assertEquals(0.71, parseDecimal("0,71")!!, 0.0)
        assertEquals(32.0, parseDecimal("32")!!, 0.0)
    }

    @Test fun everyAppLanguageReadsBackTheNumbersItPrints() {
        for (tag in listOf("ar", "ar-EG", "ar-SA", "ar-AE", "de", "en", "es", "fr", "hi", "in", "it", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "ur", "zh", "fa", "bn")) {
            val locale = Locale.forLanguageTag(tag)
            for (value in listOf(0.71, -12.5, 1250.25)) assertEquals(tag, value, parseDecimal(String.format(locale, "%.2f", value))!!, 0.0)
            assertEquals(tag, 6.5, parseDecimal(String.format(locale, "%+.1f", 6.5))!!, 0.0)
        }
        assertEquals(0.71, parseDecimal("٠٫٧١")!!, 0.0)
    }

    @Test fun textThatIsNoNumberIsRefused() {
        for (text in listOf("", " ", "abc", "1,2,3", "1.2,3", "5 dB", "NaN", "Infinity", "1e999", "-", ",")) assertNull(text, parseDecimal(text))
    }
}
