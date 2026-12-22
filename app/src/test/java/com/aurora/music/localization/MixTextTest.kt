package com.aurora.music.localization

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class MixTextTest {
    // a word in quotes among a text's arguments stays english in every language
    @Test fun theMixStudioPutsNoEnglishWordsIntoItsTexts() {
        val word = Regex("""appString\(R\.string\.\w+,.*"[a-z]{3,}"""")
        val screens = listOf("src/main/java", "../desktop/src/main/kotlin").map { File(it, "com/aurora/music/ui/screens/player/MixScreen.kt") }
        assertEquals(emptyList<String>(), screens.flatMap { file -> file.readLines().filter(word::containsMatchIn).map { "${file.path}: ${it.trim()}" } })
    }
}
