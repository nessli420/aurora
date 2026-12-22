package com.aurora.music.desktop.natives

import com.aurora.music.desktop.platform.HostPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SpeechNativeTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun windowsOnly() = assumeTrue(HostPlatform.isWindows)

    @Test fun onlyAVoiceOfTheLanguageReadsALine() {
        for (language in listOf("ar", "de", "en", "es", "fr", "hi", "id", "it", "ja", "ko", "nl", "pl", "pt", "ru", "tr", "ur", "zh")) {
            val file = File(temp.root, "$language.wav")
            assertEquals(language, SpeechNative.toWave("1 2 3", file.path, language), file.length() > 44)
        }
        for (language in listOf("la", "xx", "")) {
            val file = File(temp.root, "none-$language.wav")
            assertFalse("latin", SpeechNative.toWave("1 2 3", file.path, language))
            assertFalse(file.exists())
        }
    }
}
