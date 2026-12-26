package com.aurora.music.desktop.youtube

import com.aurora.music.data.YouTubeLookupChoice
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeResolverTest {
    private val asked = mutableListOf<String>()
    private var refused = emptySet<String>()
    private var visitors = 0

    // youtube's answers to Tonearm and the media they name, while everything NewPipe asks for fails
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val tonearm = request.url.host == "youtubei.googleapis.com" && request.header("X-YouTube-Client-Version") == "0.1"
        asked += when {
            tonearm -> path.substringAfterLast('/')
            request.url.host == "media" -> "$path ${request.header("Range")}"
            else -> { asked += "newpipe"; throw java.io.IOException("offline") }
        }
        val answer = when {
            path.endsWith("/visitor_id") -> """{"responseContext":{"visitorData":"v${++visitors}"}}"""
            path.endsWith("/player") -> if (AGE in body) """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}"""
                else """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID"},"streamingData":{"adaptiveFormats":[
                {"mimeType":"video/mp4; codecs=\"avc1\"","height":360,"url":"https://media/v360"},{"mimeType":"video/webm; codecs=\"vp9\"","height":720,"url":"https://media/vp9"},
                {"mimeType":"video/mp4; codecs=\"avc1\"","height":720,"url":"https://media/h264"},{"mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"url":"https://media/v1080"},
                {"mimeType":"audio/mp4; codecs=\"mp4a\"","url":"https://media/aac?v=$visitors"},{"mimeType":"audio/webm; codecs=\"opus\"","url":"https://media/opus?v=$visitors"}]}}"""
            else -> "sound"
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (path in refused) 403 else 200).message("").body(answer.toResponseBody()).build()
    }.build()
    private var choice = YouTubeLookupChoice.TONEARM
    private val resolver = YoutubeResolver(http, { choice })

    @Test fun theBestStreamIsOpenedOnceAndKept() {
        repeat(2) { assertEquals("https://media/opus?v=1", resolver.resolveSentinel("aurora-yt://video/$ID")) }
        assertEquals(listOf("visitor_id", "player", "/opus bytes=0-"), asked)
    }

    @Test fun aRefusedStreamFallsThroughToTheNext() {
        refused = setOf("/opus")
        assertEquals("https://media/aac?v=1", resolver.resolveVideo(ID))
    }

    @Test fun whatDoesNotOpenIsAskedForOnceMoreAsSomeoneElseAndNeverThroughNewPipe() {
        refused = setOf("/opus", "/aac")
        assertNull(resolver.resolveVideo(ID))
        val once = listOf("visitor_id", "player", "/opus bytes=0-", "/aac bytes=0-")
        assertEquals(once + once, asked)
    }

    @Test fun aVideoThatNeedsAnAccountIsNotAskedForAgain() {
        assertNull(resolver.resolveVideo(AGE))
        assertEquals(listOf("visitor_id", "player"), asked)
    }

    @Test fun aLinkThatStoppedWorkingIsReplacedByAnotherVisitors() {
        val url = resolver.resolveVideo(ID)!!
        resolver.forget(url)
        assertEquals("https://media/opus?v=2", resolver.resolveVideo(ID))
    }

    @Test fun thePictureFitsTheScreenAndPrefersH264() {
        assertEquals("https://media/h264", resolver.resolveVisualStream(ID, 720))
        assertEquals("https://media/v1080", resolver.resolveVisualStream(ID, null))
        assertEquals("https://media/v360", resolver.resolveVisualStream(ID, 200))
    }

    @Test fun onlyNewPipeIsAskedWhenItIsChosen() {
        assertEquals("https://media/opus?v=1", resolver.resolveVideo(ID))
        asked.clear()
        choice = YouTubeLookupChoice.NEWPIPE
        assertNull(resolver.resolveVideo(ID))
        assertEquals(setOf("newpipe"), asked.toSet())
        asked.clear()
        choice = YouTubeLookupChoice.TONEARM
        assertEquals("the links of each are kept", "https://media/opus?v=1", resolver.resolveVideo(ID))
        assertEquals(emptyList<String>(), asked)
    }

    private companion object { const val ID = "aaaaaaaaaaa"; const val AGE = "bbbbbbbbbbb" }
}
