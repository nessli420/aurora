package com.aurora.music.data.remote

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class YouTubeServersTest {
    private val server = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
    private val dead = mutableSetOf("rr3---sn-dead.googlevideo.com")
    private val looked = mutableListOf<String>()
    private var clock = 0L
    private val http = OkHttpClient.Builder().addInterceptor(YouTubeServers { clock }).dns(object : Dns {
        // nothing listens on the second loopback address
        override fun lookup(hostname: String): List<InetAddress> {
            looked += hostname
            return listOf(InetAddress.getByName(if (hostname in dead) "127.0.0.2" else "127.0.0.1"))
        }
    }).build()

    @After fun close() { server.shutdown() }

    private fun link(host: String = "rr3---sn-dead", itag: Int = 251) =
        "http://$host.googlevideo.com:${server.port}/videoplayback?itag=$itag&mn=sn-dead,sn-alive&mvi=3&fvip=5&sig=a%2Bb"
    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute().use { it.request.url.host }

    @Test fun aLinkNamesItsSecondServerBothWays() {
        val first = link().toHttpUrl()
        val second = YouTubeServers.backups(first).single()
        assertEquals("rr5---sn-alive.googlevideo.com", second.host)
        assertEquals("the signature stays as it is", first.encodedQuery, second.encodedQuery)
        assertEquals(first, YouTubeServers.backups(second).single())
        assertEquals(emptyList<Any>(), YouTubeServers.backups("https://example.com/a?mn=sn-a,sn-b&fvip=1".toHttpUrl()))
        assertEquals(emptyList<Any>(), YouTubeServers.backups("https://rr3---sn-a.googlevideo.com/a?mn=sn-a&fvip=1&mvi=3".toHttpUrl()))
        assertEquals(emptyList<Any>(), YouTubeServers.backups("https://rr3---sn-a.googlevideo.com/a?mn=sn-a,evil.com%2F&fvip=1&mvi=3".toHttpUrl()))
    }

    @Test fun aSilentServerIsSteppedOverAndRemembered() {
        repeat(3) { server.enqueue(MockResponse()) }
        assertEquals("rr5---sn-alive.googlevideo.com", get(link()))
        looked.clear()
        assertEquals("rr5---sn-alive.googlevideo.com", get(link(itag = 140)))
        assertEquals("the next song doesn't wait for it", emptyList<String>(), looked - "rr5---sn-alive.googlevideo.com")
        dead.clear()
        clock += 11 * 60_000_000_000L
        assertEquals("it gets another chance later", "rr3---sn-dead.googlevideo.com", get(link()))
    }

    @Test fun aRefusalIsAnAnswer() {
        dead.clear()
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals("rr3---sn-dead.googlevideo.com", get(link()))
        assertEquals(1, server.requestCount)
    }

    @Test fun whenNoServerAnswersTheFailureSurfacesAndNoneIsRemembered() {
        dead += "rr5---sn-alive.googlevideo.com"
        assertThrows(IOException::class.java) { get(link()) }
        dead -= "rr3---sn-dead.googlevideo.com"
        server.enqueue(MockResponse())
        assertEquals("rr3---sn-dead.googlevideo.com", get(link()))
    }

    @Test fun theFirstStreamThatOpensComesBackOnTheServerThatAnswered() {
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(MockResponse().setResponseCode(206))
        assertEquals(link("rr5---sn-alive", 140), YouTubeServers.firstOpen(http, listOf(link(), link(itag = 140)), "test"))
        repeat(2) { server.enqueue(MockResponse().setResponseCode(403)) }
        assertNull("all refused", YouTubeServers.firstOpen(http, listOf(link(), link(itag = 140)), "test"))
    }

    @Test fun streamsOnAServerThatDidNotAnswerAreNotTriedOneByOne() {
        dead += "rr5---sn-alive.googlevideo.com"
        assertThrows(IOException::class.java) { YouTubeServers.firstOpen(http, List(6) { link(itag = it) }, "test") }
        assertEquals(listOf("rr3---sn-dead.googlevideo.com", "rr5---sn-alive.googlevideo.com"), looked)
    }
}
