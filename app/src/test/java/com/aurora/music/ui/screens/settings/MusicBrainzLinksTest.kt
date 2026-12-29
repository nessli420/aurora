package com.aurora.music.ui.screens.settings

import com.aurora.music.R
import com.aurora.music.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class MusicBrainzLinksTest {
    // a website can open these, so a new one needs a look at what the app does with it
    @Test fun onlyTheTwoSignInsComeBackFromTheBrowser() {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("data")
        val links = (0 until nodes.length).map { nodes.item(it) as Element }
        assertEquals(setOf("aurora://spotify", "aurora://musicbrainz"), links.map { "${it.getAttribute("android:scheme")}://${it.getAttribute("android:host")}" }.toSet())
    }

    @Test fun theSearchOpensThePageItself() {
        val rows = SettingsSearchIndex.shown(simpleMode = true).filter { it.route == Routes.SETTINGS_INTEGRATION_MUSICBRAINZ }
        assertTrue(rows.map { it.title }.containsAll(listOf(R.string.musicbrainz_connect, R.string.musicbrainz_disconnect)))
    }
}
