package com.aurora.music.desktop.audio

import com.aurora.music.data.RadioStation
import com.aurora.music.data.customStation
import com.aurora.music.data.toSong
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RadioStationStreamTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aStationPlaysTheStreamBehindItsAddress() {
        val container = DesktopContainer(DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local")))
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=https://ice.example.com/live\nVersion=2\n"))
                fun played(station: RadioStation) = container.streamResolver.resolve(station.toSong()).url
                assertEquals("https://ice.example.com/live", played(customStation("", server.url("/listen.pls").toString(), "Custom")!!))
                assertEquals("http://ice.example.com:8000/live", played(RadioStation("custom:1", "Saved by an older version", "ice.example.com:8000/live", custom = true)))
                assertEquals(1, server.requestCount)
            }
        } finally { container.closeAndJoin() }
    }
}
