package com.aurora.music.data

import com.aurora.music.data.remote.PodcastClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// android has an xml parser of its own, which gets the same feeds here as the desktop app's in PodcastClientTest
class PodcastFeedDeviceTest {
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
            "a space only html knows" to show(item(1, "One&nbsp;two"), item(2)),
            "a prefix nobody declared" to show(item(1, more = "<itunes:duration>90</itunes:duration>"), item(2)),
            "an emoji in two halves" to show(item(1, "&#55357;&#56832;"), item(2)),
            "markup in the show's description" to show("<description>All about <b>sound<br/></b></description>", item(1), item(2)),
            "markup in an episode's description" to show(item(1, more = "<description><p>First</p></description>"), item(2)),
        )) {
            val content = read(feed)
            assertEquals(mistake, listOf("ep-1", "ep-2"), content.episodes.map { it.id })
            assertFalse(mistake, content.failed)
        }
        assertEquals("\uD83D\uDE00", read(show(item(1, "&#55357;&#56832;"))).episodes.single().title)
    }

    @Test fun aMistakeKeepsTheEpisodesBeforeIt() {
        val content = read(show(item(1), item(2), "<item><title>Broken</item>", item(4)))
        assertEquals(listOf("ep-1", "ep-2"), content.episodes.map { it.id })
        assertFalse(content.failed)
    }

    @Test fun aShowWithoutEpisodesIsNotAFailedOne() {
        val empty = read(show())
        assertTrue(empty.episodes.isEmpty())
        assertFalse(empty.failed)
        for (page in listOf("", "<html><body><p>Not found</body></html>", "<html><head><title>Moved</title></head></html>")) assertTrue(page, read(page).failed)
        assertTrue(read(MockResponse().setResponseCode(500)).failed)
    }
}
