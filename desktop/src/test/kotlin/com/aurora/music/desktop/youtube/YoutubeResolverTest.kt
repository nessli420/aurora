package com.aurora.music.desktop.youtube

import com.aurora.music.data.remote.YouTubeDirect
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeResolverTest {
    private val asked = mutableListOf<String>()
    private var refused = emptySet<String>()

    // youtube's own answer for the direct lookup and the media it names, while everything NewPipe asks for fails
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        asked += when (request.url.host) {
            "direct" -> request.url.encodedPath
            "media" -> "${request.url.encodedPath} ${request.header("Range")}"
            else -> { asked += "newpipe"; throw java.io.IOException("offline") }
        }
        val body = when (request.url.encodedPath) {
            "/visitor_id" -> """{"responseContext":{"visitorData":"v"}}"""
            "/player" -> """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID"},"streamingData":{"adaptiveFormats":[
                {"itag":140,"mimeType":"audio/mp4","url":"https://media/aac"},{"itag":251,"mimeType":"audio/webm","url":"https://media/opus"}]}}"""
            else -> "sound"
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (request.url.encodedPath in refused) 403 else 200).message("").body(body.toResponseBody()).build()
    }.build()
    private var on = true
    private val resolver = YoutubeResolver(http, YouTubeDirect(http, "https://direct"), { on })

    @Test fun theDirectLookupOpensTheBestStreamAndKeepsIt() {
        repeat(2) { assertEquals("https://media/opus", resolver.resolveSentinel("aurora-yt://video/$ID")) }
        assertEquals(listOf("/visitor_id", "/player", "/opus bytes=0-"), asked)
    }

    @Test fun aRefusedStreamFallsThroughToTheNext() {
        refused = setOf("/opus")
        assertEquals("https://media/aac", resolver.resolveVideo(ID))
    }

    @Test fun whatDoesNotOpenIsLeftToNewPipe() {
        refused = setOf("/opus", "/aac")
        assertNull(resolver.resolveVideo(ID))
        assertEquals("newpipe", asked.last())
        asked.clear()
        assertNull(resolver.resolveVideo(ID))
        assertEquals("the direct links aren't tried again right away", setOf("newpipe"), asked.toSet())
    }

    @Test fun aLinkThatStoppedWorkingIsLeftToNewPipe() {
        val url = resolver.resolveVideo(ID)!!
        asked.clear()
        resolver.forget(url)
        assertNull(resolver.resolveVideo(ID))
        assertEquals(setOf("newpipe"), asked.toSet())
    }

    @Test fun turnedOffOnlyNewPipeIsAsked() {
        assertEquals("https://media/opus", resolver.resolveVideo(ID))
        asked.clear()
        on = false
        assertNull(resolver.resolveVideo(ID))
        assertEquals(setOf("newpipe"), asked.toSet())
    }

    private companion object { const val ID = "aaaaaaaaaaa" }
}
