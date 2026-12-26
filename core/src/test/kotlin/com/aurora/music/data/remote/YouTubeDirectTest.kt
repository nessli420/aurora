package com.aurora.music.data.remote

import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeDirectTest {
    private var visitors = 0
    private val asked = mutableListOf<String>()
    private var answer: (visitor: String) -> MockResponse = { MockResponse().setBody(player()) }
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.startsWith("/visitor_id")) return MockResponse().setBody("""{"responseContext":{"visitorData":"v${++visitors}"}}""")
                val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
                val visitor = body.obj("context").obj("client").string("visitorData")
                asked += "${body.string("videoId")} $visitor"
                return answer(visitor)
            }
        }
        start()
    }
    private var clock = 0L
    private val direct = YouTubeDirect(OkHttpClient(), server.url("/").toString().trimEnd('/')) { clock }

    @After fun close() { server.shutdown() }

    private fun format(itag: Int, mime: String, extra: String = "", link: String = "https://g/v?itag=$itag") =
        """{"itag":$itag,"mimeType":"$mime","averageBitrate":99000,"url":"$link"$extra}"""

    private fun player(formats: List<String> = listOf(format(251, "audio/webm")), status: String = "OK", id: String = ID, details: String = "") =
        """{"playabilityStatus":{"status":"$status"},"videoDetails":{"videoId":"$id"$details},"streamingData":{"adaptiveFormats":[${formats.joinToString(",")}]}}"""

    @Test fun theBestStreamsComeFirstWithNewPipesNumbers() {
        answer = { MockResponse().setBody(player(listOf(
            format(136, "video/mp4", ""","height":720,"fps":25"""), format(137, "video/mp4", ""","height":1080,"fps":25"""), format(299, "video/mp4", ""","height":1080,"fps":60"""),
            format(249, "audio/webm"), format(140, "audio/mp4"), format(251, "audio/webm"), format(999, "audio/webm")))) }
        val streams = direct.streams(ID)!!
        assertEquals(listOf(160, 128, 99, 50), streams.audio.map { it.kbps })
        assertEquals("https://g/v?itag=251", streams.audio.first().url)
        assertEquals(listOf("https://g/v?itag=299", "https://g/v?itag=137", "https://g/v?itag=136"), streams.video.map { it.url })
    }

    @Test fun linksThatWouldNotPlayAreLeftOutAndDubsComeLast() {
        answer = { MockResponse().setBody(player(listOf(
            format(251, "audio/webm", ""","isDrc":true""", "https://g/drc"),
            format(251, "audio/webm", link = "https://g/v?n=abc"),
            format(251, "audio/webm", ""","type":"FORMAT_STREAM_TYPE_OTF"""", "https://g/segments"),
            """{"itag":251,"mimeType":"audio/webm","signatureCipher":"s=1"}""",
            format(251, "audio/webm", ""","audioTrack":{"audioIsDefault":false}""", "https://g/dub"),
            format(140, "audio/mp4", ""","audioTrack":{"audioIsDefault":true}""", "https://g/original")))) }
        assertEquals(listOf("https://g/original", "https://g/dub"), direct.streams(ID)!!.audio.map { it.url })
    }

    @Test fun whatItCannotPlayIsLeftToNewPipe() {
        for (body in listOf(player(status = "UNPLAYABLE"), player(status = "LOGIN_REQUIRED"), player(id = "bbbbbbbbbbb"), player(details = ""","isLive":true"""),
            player(emptyList()), player(listOf(format(137, "video/mp4"))), """{"playabilityStatus":{"status":"ERROR"}}""")) {
            answer = { MockResponse().setBody(body) }
            assertNull(body, direct.streams(ID))
        }
    }

    @Test fun oneVisitorAsksForEverySong() {
        repeat(3) { assertNotNull(direct.streams(ID)) }
        assertEquals(listOf("$ID v1", "$ID v1", "$ID v1"), asked)
    }

    @Test fun aVisitorWithoutAnAnswerIsReplacedOnce() {
        answer = { if (it == "v1") MockResponse().setResponseCode(400) else MockResponse().setBody(player()) }
        assertNotNull(direct.streams(ID))
        assertEquals(listOf("$ID v1", "$ID v2"), asked)
        asked.clear()
        answer = { MockResponse().setBody("") }
        assertNull(direct.streams(ID))
        assertEquals(listOf("$ID v2", "$ID v3"), asked)
    }

    @Test fun aRefusedVideoIsLeftToNewPipeForAWhileAndTheOthersAskAsANewVisitor() {
        direct.streams(ID)
        direct.refuse(ID)
        asked.clear()
        assertNull(direct.streams(ID))
        assertEquals(emptyList<String>(), asked)
        answer = { MockResponse().setBody(player(id = "bbbbbbbbbbb")) }
        assertNotNull(direct.streams("bbbbbbbbbbb"))
        assertEquals(listOf("bbbbbbbbbbb v2"), asked)
        clock += 11 * 60_000
        answer = { MockResponse().setBody(player()) }
        assertNotNull(direct.streams(ID))
    }

    @Test fun aLostConnectionIsNoAnswer() {
        server.shutdown()
        assertNull(direct.streams(ID))
    }

    private companion object { const val ID = "aaaaaaaaaaa" }
}
