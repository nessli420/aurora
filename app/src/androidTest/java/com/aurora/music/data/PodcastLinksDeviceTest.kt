package com.aurora.music.data

import com.aurora.music.data.remote.PodcastClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

// android reads feeds with a parser of its own. the desktop app's gets the same feed in PodcastLinksTest
class PodcastLinksDeviceTest {
    @Test fun aFeedCannotPointAtFiles() {
        for (bad in listOf("file:///data/data/com.aurora.music/databases/a.db", "content://com.android.contacts/contacts/1/photo", "file://evil.example/s/a.png")) {
            val content = MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""<?xml version="1.0" encoding="UTF-8"?>
                    <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:media="http://search.yahoo.com/mrss/">
                    <channel><title>Night Signals</title><itunes:image href="$bad"/><image><url>$bad</url></image>
                    <item><title>enclosure</title><enclosure url="$bad" type="audio/mpeg"/></item>
                    <item><title>media</title><media:content url="$bad" type="audio/mpeg"/></item>
                    <item><title>pictures</title><enclosure url="https://show.example/1.mp3" type="audio/mpeg"/><itunes:image href="$bad"/><media:thumbnail url="$bad"/></item>
                    </channel></rss>"""))
                runBlocking { PodcastClient().episodes(server.url("/feed").toString()) }
            }
            assertEquals(bad, "", content.imageUrl)
            assertEquals(bad, listOf("https://show.example/1.mp3" to ""), content.episodes.map { it.audioUrl to it.imageUrl })
        }
    }
}
