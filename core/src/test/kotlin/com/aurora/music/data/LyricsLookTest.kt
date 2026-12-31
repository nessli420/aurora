package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LyricsLookTest {
    @get:Rule val temp = TemporaryFolder()
    private val ttf = byteArrayOf(0, 1, 0, 0) + ByteArray(20) { 7 }
    private val otf = "OTTO".toByteArray() + ByteArray(20) { 7 }

    private fun LyricsFonts.add(name: String, bytes: ByteArray, opens: Boolean = true) = add(name, bytes.inputStream()) { opens }

    @Test fun automaticFollowsTheSongAndAPickedSideWins() {
        assertEquals(1f, lyricsSide(LyricsAlign.AUTO, true))
        assertEquals(0f, lyricsSide(LyricsAlign.AUTO, false))
        for (rtl in listOf(true, false)) {
            assertEquals(0f, lyricsSide(LyricsAlign.LEFT, rtl))
            assertEquals(.5f, lyricsSide(LyricsAlign.CENTER, rtl))
            assertEquals(1f, lyricsSide(LyricsAlign.RIGHT, rtl))
        }
    }

    @Test fun mostLettersDecideWhichSideASongReadsFrom() {
        assertTrue(readsRightToLeft(listOf("سلام دنیا، امشب", "oh baby", "می‌خوانم تا سحر")))
        assertTrue(readsRightToLeft(listOf("שלום עולם")))
        assertFalse(readsRightToLeft(listOf("Hello سلام world", "and one more line")))
        assertFalse(readsRightToLeft(listOf("♪", "", "1234 ...")))
        assertFalse(readsRightToLeft(emptyList()))
    }

    @Test fun joinedScriptsAreKnown() {
        for (text in listOf("سلام", "नमस्ते", "a آ")) assertTrue(text, joinsLetters(text))
        for (text in listOf("Hello", "שלום", "こんにちは", "")) assertFalse(text, joinsLetters(text))
    }

    @Test fun anAddedFontIsListedAndStaysAfterARestart() {
        val fonts = LyricsFonts(File(temp.root, "fonts"))
        assertEquals(emptyList<String>(), fonts.names.value)
        assertEquals("Vazir.ttf", fonts.add("Vazir.ttf", ttf))
        // the content names the type, not the file name
        assertEquals("Serif.otf", fonts.add("Serif.ttf", otf))
        assertEquals(listOf("Serif.otf", "Vazir.ttf"), LyricsFonts(File(temp.root, "fonts")).names.value)
        assertEquals("Vazir.ttf", fonts.file("Vazir.ttf")!!.name)
    }

    @Test fun theSameFontIsKeptOnceAndAnotherWithItsNameGetsANumber() {
        val fonts = LyricsFonts(temp.root)
        fonts.add("A.ttf", ttf)
        assertEquals("A.ttf", fonts.add("A.ttf", ttf))
        assertTrue(fonts.add("a.ttf", ttf) in fonts.names.value)
        assertEquals("A 2.ttf", fonts.add("A.ttf", ttf + 1))
        assertTrue(temp.root.list()!!.toList().containsAll(listOf("A 2.ttf", "A.ttf")))
    }

    @Test fun whatIsNoFontLeavesNothingBehind() {
        val fonts = LyricsFonts(temp.root)
        assertNull(fonts.add("page.ttf", "<html>".toByteArray()))
        assertNull(fonts.add("empty.ttf", ByteArray(0)))
        assertNull(fonts.add("broken.ttf", ttf, opens = false))
        assertEquals(0, temp.root.list()!!.size)
    }

    @Test fun namesStayInsideTheFolder() {
        val fonts = LyricsFonts(File(temp.root, "fonts"))
        File(temp.root, "secret.ttf").writeBytes(ttf)
        assertNull(fonts.file("../secret.ttf"))
        assertEquals("evil.ttf", fonts.add("../evil.ttf", ttf))
        assertEquals("Font.ttf", fonts.add("???.ttf", ttf + 2))
        fonts.remove("../secret.ttf")
        assertTrue(File(temp.root, "secret.ttf").exists())
        fonts.remove("evil.ttf")
        assertEquals(listOf("Font.ttf"), fonts.names.value)
    }

    @Test fun ownFontsAreToldFromBuiltInOnes() {
        assertEquals("A.ttf", LyricsFont.ownFile(LyricsFont.own("A.ttf")))
        for (font in listOf(LyricsFont.APP, LyricsFont.SYSTEM, LyricsFont.MANROPE)) assertNull(LyricsFont.ownFile(font))
    }
}
