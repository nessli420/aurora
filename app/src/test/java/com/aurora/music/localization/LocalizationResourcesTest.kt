package com.aurora.music.localization

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationResourcesTest {
    @Test fun russianResourcesAreCompleteAndHaveUniqueNames() {
        fun strings(directory: String): Map<String, String> {
            val result = mutableMapOf<String, String>()
            File("src/main/res/$directory").listFiles()!!.filter { it.extension == "xml" }.forEach { file ->
                val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                val nodes = document.getElementsByTagName("string")
                for (index in 0 until nodes.length) {
                    val node = nodes.item(index) as Element
                    val name = node.getAttribute("name")
                    assertNull("Duplicate $directory/$name", result.put(name, node.textContent))
                }
            }
            return result
        }
        val english = strings("values")
        val russian = strings("values-ru")
        assertEquals(english.keys - "app_name", russian.keys)
        val format = Regex("(?<!%)%(?:[0-9]+\\$)?[-+0-9.]*[sdf]")
        russian.forEach { (name, text) ->
            assertEquals(name, format.findAll(english.getValue(name)).map { it.value }.sorted().toList(),
                format.findAll(text).map { it.value }.sorted().toList())
        }
    }

    // android auto cuts long tab names, and in many languages the full name starts with the word for songs
    @Test fun theCarsTabForLikedSongsHasAShortName() {
        for (file in File("src/main/res").listFiles()!!.map { File(it, "strings_radio_spoken.xml") }.filter { it.exists() }) {
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            val name = (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("name") == "car_liked" }
                .textContent.replace("\\u2067", "").replace("\\u2069", "")
            assertTrue("${file.parentFile.name}: $name", name.length in 1..14)
        }
    }

    // without the marks a text that starts with a number, a name or a sign is put in the wrong order
    @Test fun arabicAndUrduTextsCarryTheirDirection() {
        val marks = listOf("\\u2067", "\\u2069", "\u2067", "\u2069")
        for (resources in listOf("src/main/res", "../desktop/src/main/res")) for (language in listOf("values-ar", "values-ur")) {
            for (file in File(resources, language).listFiles()!!.filter { it.extension == "xml" }) {
                val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                for (tag in listOf("string", "item")) {
                    val nodes = document.getElementsByTagName(tag)
                    for (index in 0 until nodes.length) {
                        val text = nodes.item(index).textContent
                        if (text.any { it in '\u0600'..'\u06ff' }) assertTrue("$language/${file.name}: $text", marks.any { it in text })
                    }
                }
            }
        }
    }

    @Test fun translatedResourcesAreCompleteAndKeepFormatArguments() {
        fun strings(directory: String) = File("src/main/res/$directory").listFiles()!!.filter { it.extension == "xml" }.flatMap { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("translatable") != "false" }
                .map { it.getAttribute("name") to it.textContent }
        }.toMap()
        val english = strings("values")
        val format = Regex("%%|%(?:[0-9]+\\$)?[-+0-9.]*[sdf]")
        for (directory in listOf("values-tr", "values-es", "values-fr", "values-zh", "values-pt", "values-hi", "values-ur",
            "values-de", "values-it", "values-nl", "values-pl", "values-in", "values-ja", "values-ko", "values-ar")) {
            val translated = strings(directory)
            assertEquals(directory, english.keys - "app_name", translated.keys)
            translated.forEach { (name, text) ->
                assertEquals("$directory/$name", format.findAll(english.getValue(name)).map { it.value }.sorted().toList(),
                    format.findAll(text).map { it.value }.sorted().toList())
            }
        }
    }
}
