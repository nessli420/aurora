package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastLinksTest {
    // windows would sign in to the share the first ones name, and the last one never ends
    private val unsafe = listOf("file://evil.example/s/a.png", "file:////198.51.100.7/s/a.png", "file:///%5C%5Cevil.example%5Cs%5Ca.png",
        "\\\\evil.example\\s\\a.png", "//evil.example/s/a.png", "file:///dev/zero")

    private fun episodes(feed: String) = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody("""<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:media="http://search.yahoo.com/mrss/">
            <channel><title>Night Signals</title>$feed</channel></rss>"""))
        runBlocking { PodcastClient().episodes(server.url("/feed").toString()) }
    }

    @Test fun aFeedCannotPointAtFilesOrNetworkShares() {
        for (bad in unsafe) {
            val content = episodes("""
                <itunes:image href="$bad"/><image><url>$bad</url></image>
                <item><title>enclosure</title><enclosure url="$bad" type="audio/mpeg"/></item>
                <item><title>media</title><media:content url="$bad" type="audio/mpeg"/></item>
                <item><title>pictures</title><guid>1</guid><enclosure url="https://show.example/1.mp3" type="audio/mpeg"/>
                  <itunes:image href="$bad"/><media:thumbnail url="$bad"/></item>
                <item><title>second link</title><guid>2</guid><enclosure url="$bad" type="audio/mpeg"/><enclosure url="https://show.example/2.mp3" type="audio/mpeg"/></item>""")
            assertEquals(bad, "", content.imageUrl)
            assertEquals(bad, listOf("https://show.example/1.mp3" to "", "https://show.example/2.mp3" to ""), content.episodes.map { it.audioUrl to it.imageUrl })
        }
    }

    @Test fun aPictureOnTheWebFollowsOneThatIsNot() {
        val content = episodes("""
            <image><url>file://evil.example/s/a.png</url></image><itunes:image href="https://show.example/show.jpg"/>
            <item><title>1</title><enclosure url=" https://show.example/1.mp3 " type="audio/mpeg"/><itunes:image href="file:///a.png"/>
              <media:thumbnail url="https://show.example/1.jpg"/></item>""")
        assertEquals("https://show.example/show.jpg", content.imageUrl)
        assertEquals("https://show.example/1.mp3" to "https://show.example/1.jpg", content.episodes.single().let { it.audioUrl to it.imageUrl })
    }
}
