package com.aurora.music.desktop.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopDjVoiceTest {
    private val file = File("line.wav")

    @Test fun espeakGetsTheLanguageAndNeverTakesALineForOptions() {
        val line = "-M- is new to your rotation this month."
        assertEquals(listOf("espeak-ng", "-v", "de", "-w", "line.wav", "--", line), espeakCommand(line, file, "de"))
    }

    @Test fun macosReadsALineWithAVoiceOfItsLanguage() {
        val voices = """
            Albert              en_US    # Hello! My name is Albert.
            Amélie              fr_CA    # Bonjour! Je m’appelle Amélie.
            Anna                de_DE    # Hallo! Ich heiße Anna.
            Bad News            en_US    # Hello! My name is Bad News.
            Eddy (German (Germany)) de_DE    # Hallo! Ich heiße Eddy.
            Eddy (Spanish (Spain)) es_ES    # ¡Hola! Me llamo Eddy.
            Eddy (Finnish (Finland)) fi_FI    # Hei! Nimeni on Eddy.
            Fiona               en-scotland # Hello, my name is Fiona. I am a Scottish-English voice.
            Majed               ar_001   # مرحبًا! اسمي ماجد.
            Mónica              es_ES    # ¡Hola! Me llamo Mónica.
            Samantha            en_US    # Hello! My name is Samantha.
        """.trimIndent()
        assertEquals("Anna", sayVoice(voices, "de"))
        assertEquals("Mónica", sayVoice(voices, "es"))
        assertEquals("Amélie", sayVoice(voices, "fr"))
        assertEquals("Majed", sayVoice(voices, "ar"))
        assertEquals("Samantha", sayVoice(voices, "en"))
        assertEquals("Eddy (Finnish (Finland))", sayVoice(voices, "fi"))
        assertEquals("Fiona", sayVoice(voices.lines().filter { "Fiona" in it }.joinToString("\n"), "en"))
        assertNull(sayVoice(voices, "ur"))
        assertNull(sayVoice("", "de"))
    }

    @Test fun macosReadsItsOwnLanguageWithTheVoicePickedThere() {
        val voices = "Bad News            en_US    # Hello! My name is Bad News."
        val rest = listOf("-o", "line.wav", "--file-format=WAVE", "--data-format=LEI16@22050", "--", "-M-")
        assertEquals(listOf("/usr/bin/say") + rest, sayCommand("-M-", file, voices, "en", system = "en"))
        assertEquals(listOf("/usr/bin/say", "-v", "Bad News") + rest, sayCommand("-M-", file, voices, "en", system = "de"))
    }

    @Test fun macosStaysSilentWithoutAVoiceForTheLanguage() {
        val voices = "Samantha            en_US    # Hello! My name is Samantha."
        assertNull(sayCommand("-M-", file, voices, "ur", system = "ur"))
        assertNull(sayCommand("-M-", file, voices, "ur", system = "en"))
    }

    @Test fun aProgramThatHangsIsEnded() {
        val before = ProcessHandle.current().children().toList().toSet()
        val began = System.nanoTime()
        assertNull(programOutput(if (HostPlatform.isWindows) listOf("ping", "-n", "60", "127.0.0.1") else listOf("sleep", "60"), 1))
        assertTrue((System.nanoTime() - began) / 1_000_000_000 < 30)
        val left = ProcessHandle.current().children().filter { it !in before && it.isAlive }.toList()
        assertEquals(emptyList<ProcessHandle>(), left)
    }

    @Test fun aProgramAnswersOnlyWhenItSucceeds() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        assertTrue(programOutput(listOf(java, "-version"), 60)!!.contains("version"))
        assertNull(programOutput(listOf(java, "-no-such-option"), 60))
        assertNull(programOutput(listOf("aurora-has-no-such-program"), 60))
    }
}
