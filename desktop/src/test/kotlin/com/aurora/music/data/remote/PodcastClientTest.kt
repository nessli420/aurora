package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastClientTest {
    private val feed = """<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:media="http://search.yahoo.com/mrss/">
          <channel>
            <title>Night Signals</title>
            <itunes:author>Aurora Radio</itunes:author>
            <image><url>https://example.com/show.jpg</url><title>ignored</title></image>
            <description><![CDATA[A show about <b>sound</b>.]]></description>
            <item>
              <title>Episode 2 &amp; more</title>
              <enclosure url="https://example.com/2.mp4" type="video/mp4"/>
              <enclosure url="https://example.com/2.mp3" type="audio/mpeg"/>
              <guid>ep-2</guid>
              <pubDate>Tue, 06 Oct 2026 10:00:00 +0000</pubDate>
              <itunes:duration>1:02:03</itunes:duration>
              <itunes:image href="https://example.com/2.jpg"/>
              <description>Second</description>
            </item>
            <item>
              <title>Episode 1</title>
              <media:content url="https://example.com/1.m4a" type="audio/mp4"/>
              <itunes:duration>754</itunes:duration>
              <itunes:summary>First</itunes:summary>
            </item>
            <item><title>No audio</title></item>
          </channel>
        </rss>"""

    @Test fun parsesEpisodesFromAFeed() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(feed))
            val content = PodcastClient().episodes(server.url("/feed").toString())
            assertEquals("Night Signals", content.title)
            assertEquals("Aurora Radio", content.author)
            assertEquals("https://example.com/show.jpg", content.imageUrl)
            assertEquals(2, content.episodes.size)
            val second = content.episodes[0]
            assertEquals("Episode 2 & more", second.title)
            assertEquals("https://example.com/2.mp3", second.audioUrl)
            assertEquals("ep-2", second.id)
            assertEquals(3723, second.durationSec)
            assertEquals("https://example.com/2.jpg", second.imageUrl)
            assertTrue(second.pubDateMs > 0)
            assertEquals("Night Signals", second.podcastTitle)
            val first = content.episodes[1]
            assertEquals("https://example.com/1.m4a", first.audioUrl)
            assertEquals(754, first.durationSec)
            assertEquals("First", first.description)
        }
    }

    @Test fun refusesExternalEntities() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""<?xml version="1.0"?><!DOCTYPE rss [<!ENTITY x SYSTEM "file:///C:/Windows/win.ini">]><rss><channel><title>&x;</title></channel></rss>"""))
            val content = PodcastClient().episodes(server.url("/feed").toString())
            assertEquals("", content.title)
        }
    }

    private fun item(n: Int, title: String = "Episode $n", more: String = "") =
        """<item><title>$title</title>$more<enclosure url="https://example.com/$n.mp3" type="audio/mpeg"/><guid>ep-$n</guid></item>"""
    private fun show(vararg parts: String, declaration: String = """<?xml version="1.0"?>""") =
        "$declaration<rss><channel><title>Night Signals</title>${parts.joinToString("")}</channel></rss>"

    private fun read(response: MockResponse): PodcastClient.FeedContent = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(response)
            PodcastClient().episodes(server.url("/feed").toString())
        }
    }
    private fun read(feed: String) = read(MockResponse().setBody(feed))

    @Test fun keepsAccentsInAnEncodingOnlyTheFeedNames() {
        val feed = show(item(1, "Käse für später"), declaration = """<?xml version="1.0" encoding="ISO-8859-1"?>""")
        val content = read(MockResponse().setHeader("Content-Type", "text/xml").setBody(Buffer().write(feed.toByteArray(Charsets.ISO_8859_1))))
        assertEquals("Käse für später", content.episodes.single().title)
    }

    @Test fun readsFeedsWithCommonMistakes() {
        for ((mistake, feed) in mapOf(
            "a blank line before the declaration" to "\r\n" + show(item(1), item(2)),
            "a control character" to show(item(1, "Bell\u0008"), item(2)),
            "a control character as a reference" to show(item(1, "Bell&#8;"), item(2)),
            "a space only html knows" to show(item(1, "One&nbsp;two"), item(2)),
            "a prefix nobody declared" to show(item(1, more = "<itunes:duration>90</itunes:duration>"), item(2)),
            "markup in the show's description" to show("<description>All about <b>sound<br/></b></description>", item(1), item(2)),
            "markup in an episode's description" to show(item(1, more = "<description><p>First</p></description>"), item(2)),
        )) {
            val content = read(feed)
            assertEquals(mistake, listOf("ep-1", "ep-2"), content.episodes.map { it.id })
            assertFalse(mistake, content.failed)
        }
        assertEquals(90, read(show(item(1, more = "<itunes:duration>90</itunes:duration>"))).episodes.single().durationSec)
        assertEquals("All about sound", read(show("<description>All about <b>sound<br/></b></description>", item(1))).description)
    }

    @Test fun aMistakeKeepsTheEpisodesBeforeIt() {
        for (feed in listOf(show(item(1), item(2), "<item><title>Broken</item>", item(4)), show(item(1), item(2), item(3)).substringBefore("<guid>ep-3"))) {
            val content = read(feed)
            assertEquals("Night Signals", content.title)
            assertEquals(listOf("ep-1", "ep-2"), content.episodes.map { it.id })
            assertFalse(content.failed)
        }
    }

    @Test fun aShowWithoutEpisodesIsNotAFailedOne() {
        val empty = read(show())
        assertEquals("Night Signals", empty.title)
        assertTrue(empty.episodes.isEmpty())
        assertFalse(empty.failed)
        for (page in listOf("", "<html><body><p>Not found</body></html>", "<html><head><title>Moved</title></head></html>")) assertTrue(page, read(page).failed)
        assertTrue(read(MockResponse().setResponseCode(500)).failed)
        // half a feed would look like the whole show, so a dropped connection is an error to try again
        val dropped = read(MockResponse().setBody(show(item(1), item(2), item(3))).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue(dropped.failed)
        assertTrue(dropped.episodes.isEmpty())
    }
}
