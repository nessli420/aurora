package com.aurora.music.data

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RadioAddressTest {
    @Test fun anAddressPlaysHoweverItWasTyped() {
        for ((typed, url) in listOf(
            "radio.example.com:8000/stream" to "http://radio.example.com:8000/stream",
            "  radio.example.com/live \n" to "http://radio.example.com/live",
            "nas:8000" to "http://nas:8000",
            "192.168.1.20:8000/;stream.mp3" to "http://192.168.1.20:8000/;stream.mp3",
            "[2001:db8::1]:8000/live" to "http://[2001:db8::1]:8000/live",
            "http:radio.example.com/live" to "http://radio.example.com/live",
            "Https:/radio.example.com/Live" to "https://radio.example.com/Live",
            "https://https://radio.example.com/live" to "https://radio.example.com/live",
            "радио.рф:8000/Эфир 1" to "http://xn--80aimyg.xn--p1ai:8000/%D0%AD%D1%84%D0%B8%D1%80%201",
        )) assertEquals(typed, url, radioStreamUrl(typed))
    }

    @Test fun anAddressThatPlaysIsNotTouched() {
        for (url in listOf("https://a.b/c", "http://radio.example.com:8000", "http://radio.example.com/;", "http://http:8000/live", "http://https:8443/live",
            "http://proxy.example.com/http://radio.example.com/live", "https://radio.example.com/live?Token=A%20b&x=1#top"))
            assertEquals(url, radioStreamUrl(url))
    }

    @Test fun whatIsNoWebAddressIsRefused() {
        for (typed in listOf("", "  ", "https://", "not a url", "rtsp://radio.example.com/live", "mms://radio.example.com", "file:///C:/Music/song.mp3",
            "C:\\Music\\song.mp3", "/home/me/song.mp3", "\\\\nas\\music\\song.mp3", "mailto:radio@example.com", "javascript:alert(1)", "http://radio.example.com:port/"))
            assertNull(typed, radioStreamUrl(typed))
    }

    @Test fun aStationIsAddedWithAnAddressThatPlays() {
        val station = customStation(" ", "radio.example.com:8000/stream", "Custom")!!
        assertEquals("http://radio.example.com:8000/stream", station.streamUrl)
        assertEquals("radio.example.com", station.name)
        assertEquals("a name to read, not xn--80aimyg", "радио.рф", customStation("", "http://радио.рф/stream", "Custom")!!.name)
        assertTrue(station.custom == true && station.toSong().isRadio())
        assertEquals("Night Radio", customStation(" Night Radio ", "https://a.b/c", "Custom")!!.name)
        assertNull(customStation("Night Radio", "not a url", "Custom"))
        // the id older versions gave the same text, so typing it again repairs that station instead of adding a second one
        assertEquals("custom:${"radio.example.com:8000/stream".hashCode()}", station.uuid)
    }

    @Test fun aStationSavedWithoutItsSchemePlays() {
        fun played(saved: String?) = RadioStation(uuid = "custom:1", streamUrl = saved, custom = true).toSong().streamUrl
        assertEquals("http://radio.example.com:8000/stream", played("radio.example.com:8000/stream"))
        assertEquals("https://radio.example.com/live", played("https://radio.example.com/live"))
        assertEquals("", played(null))
        // nothing here can play it, but it is still what was saved
        assertEquals("rtsp://radio.example.com/live", played("rtsp://radio.example.com/live"))
    }

    @Test fun aListNamesItsFirstStream() {
        assertEquals("https://ice4.example.com/groove-128-mp3", firstStream("""
            [playlist]
            numberofentries=2
            File1=https://ice4.example.com/groove-128-mp3
            Title1=Groove (http://example.com)
            Length1=-1
            File2=https://ice2.example.com/groove-128-mp3
            Version=2
        """.trimIndent()))
        assertEquals("http://ice.example.com:8000/live", firstStream("\uFEFF#EXTM3U\r\n#EXTINF:-1,Live http://example.com\r\n\r\nhttp://ice.example.com:8000/live\r\nhttp://other.example.com/live\r\n"))
        assertEquals("http://ice.example.com/live", firstStream("\uFEFFhttp://ice.example.com/live"))
        assertEquals("a file on somebody's computer is skipped", "http://ice.example.com/live",
            firstStream("C:\\Music\\intro.mp3\nfile:///etc/passwd\nintro.mp3\nhttp://ice.example.com/live"))
        assertNull(firstStream("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\nhttp://hls.example.com/128.m3u8"))
        assertNull(firstStream("<html><body>Not found</body></html>"))
        assertNull(firstStream(""))
    }

    @Test fun aStationPublishedAsAListPlaysTheStreamInIt() = MockWebServer().use { server ->
        val http = OkHttpClient()
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=http://ice.example.com/live\n"))
        assertEquals("http://ice.example.com/live", http.radioStream(server.url("/Listen.PLS?sid=1").toString()))
        assertEquals("/Listen.PLS?sid=1", server.takeRequest().path)

        // anything else goes to the player as it is, and isn't even asked for
        for (path in listOf("/live", "/live.mp3", "/hls/live.m3u8", "/live?list=listen.pls")) {
            val url = server.url(path).toString()
            assertFalse(isRadioList(url))
            assertEquals(url, http.radioStream(url))
        }
        for (url in listOf("aurora-yt://video/1.m3u", "file:///music/mine.m3u", "content://media/1.pls")) assertEquals(url, http.radioStream(url))
        assertEquals(1, server.requestCount)
    }

    @Test fun aListThatIsNoneIsLeftToThePlayer() = MockWebServer().use { server ->
        val url = server.url("/live.m3u").toString()
        // a stream under a misleading name never ends, so only its start is looked at
        server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(64 * 1024) { 0x55 }), 8 * 1024).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
        assertEquals(url, OkHttpClient().radioStream(url))
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(url, OkHttpClient().radioStream(url))
    }

    // so the player waits for the connection as it does with any stream, instead of taking the list for broken audio
    @Test fun aLostConnectionIsReported() {
        val url = MockWebServer().use { it.start(); it.url("/live.pls").toString() }
        assertThrows(IOException::class.java) { OkHttpClient().radioStream(url) }
    }
}
