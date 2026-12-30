package com.aurora.music.data

import com.aurora.music.R
import com.aurora.music.ui.screens.settings.SettingsDestination
import com.aurora.music.ui.screens.settings.SettingsDestinations
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import com.aurora.music.ui.whatsnew.WhatsNewCatalog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// what the f-droid version leaves out may not be named anywhere in it
class LeftOutTest {
    private val leftOut = Regex("chromecast|cast, dlna|translat|language pack|natural (dj )?voice|supertonic", RegexOption.IGNORE_CASE)
    private val english = File("src/main/res/values").listFiles()!!.filter { it.extension == "xml" }.flatMap { file ->
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        (0 until nodes.length).map { nodes.item(it) as Element }.map { it.getAttribute("name") to it.textContent }
    }.toMap()
    private val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun naming(texts: List<Int>) = texts.map { english.getValue(names.getValue(it)) }.filter { leftOut.containsMatchIn(it) }

    @Test fun theSettingsSearchDoesNotFindIt() =
        assertEquals(emptyList<String>(), naming(SettingsSearchIndex.shown(simpleMode = false).flatMap { listOfNotNull(it.title, it.subtitle) }))

    @Test fun noSettingsPageNamesIt() {
        val texts = listOf("labelRes", "descriptionRes").map { SettingsDestination::class.java.getDeclaredField(it).apply { isAccessible = true } }
        assertEquals(emptyList<String>(), naming(SettingsDestinations.all.flatMap { page -> texts.map { it.getInt(page) } }))
    }

    @Test fun theTourDoesNotNameIt() =
        assertEquals(emptyList<String>(), naming(WhatsNewCatalog.releases.flatMap { release -> release.features.flatMap { listOf(it.title, it.body) } + release.fixes }))

    @Test fun googlesClosedLibrariesAreNotIncluded() {
        val google = listOf("com.google.android.gms.cast.framework.CastContext", "com.google.android.gms.tasks.Task",
            "com.google.mlkit.nl.translate.Translation", "androidx.media3.cast.CastPlayer")
        assertEquals(emptyList<String>(), google.filter { runCatching { Class.forName(it, false, javaClass.classLoader) }.isSuccess })
    }
}
