package com.aurora.music.playback

import com.aurora.music.data.remote.YouTubeDirect
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class YoutubeResolverStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aSavedResolutionPlaysAfterARestartWithoutExtracting() {
        val file = temp.newFile("youtube-streams.json")
        val later = System.currentTimeMillis() + 3_600_000
        file.writeText("""[
            {"key":"aaaaaaaaaaa:max","videoId":"aaaaaaaaaaa","audio":["https://old"],"expiresAt":1},
            {"key":"dQw4w9WgXcQ:max","videoId":"dQw4w9WgXcQ","audio":["https://a/1","https://a/2"],
             "video":["https://v/1","https://a/1"],"bitrate":160,"expiresAt":$later}]""")
        val resolver = YoutubeResolver(store = file)
        val stream = resolver.resolvePlayback("dQw4w9WgXcQ")
        assertEquals("https://a/1", stream?.url)
        assertEquals("https://v/1", stream?.videoUrl)
        assertEquals(listOf("https://a/1", "https://a/2"), resolver.failover.urls("https://a/1"))
        assertEquals(listOf("https://v/1", "https://a/1"), resolver.failover.urls("https://v/1"))
    }

    @Test fun aRefusedLinkIsNotHandedOutAgain() {
        val file = temp.newFile("youtube-streams.json")
        val later = System.currentTimeMillis() + 3_600_000
        file.writeText("""[{"key":"dQw4w9WgXcQ:max","videoId":"dQw4w9WgXcQ","audio":["https://a/1","https://a/2"],"expiresAt":$later}]""")
        val offline = OkHttpClient.Builder().addInterceptor { throw java.io.IOException("offline") }.build()
        val resolver = YoutubeResolver(offline, file)
        assertEquals("https://a/1", resolver.resolvePlayback("dQw4w9WgXcQ")?.url)
        resolver.forget("https://a/1")
        assertNull(runCatching { resolver.resolvePlayback("dQw4w9WgXcQ") }.getOrNull())
    }

    @Test fun aResumedSongContinuesFromAFreshLinkOfTheSameFormat() {
        val failover = YoutubeResolver().failover
        val url = failover.offer(listOf("https://g/v?itag=251&clen=9&expire=1", "https://g/v?itag=140&clen=7&expire=1")) {
            listOf("https://g/v?itag=140&clen=7&expire=2", "https://g/v?itag=251&clen=9&expire=2")
        }
        val opened = failover.open(url, { true }, resumed = true) { if ("expire=1" in it) throw java.io.IOException(it) else it }
        assertEquals("https://g/v?itag=251&clen=9&expire=2", opened)
    }

    @Test fun aSpeakerGetsTheAacStreamOfASongAndTheOpusOneOnlyWithoutIt() {
        fun shared(vararg urls: String) = YoutubeResolver().run { shareable(failover.offer(urls.toList())) }
        val opus = "https://g/v?itag=251&mime=audio%2Fwebm&clen=9"
        assertEquals("https://g/v?itag=140&clen=7", shared(opus, "https://g/v?itag=140&clen=7"))
        assertEquals("https://g/v?mime=audio%2Fmp4&clen=8", shared(opus, "https://g/v?mime=audio%2Fmp4&clen=8"))
        assertEquals(opus, shared(opus, "https://g/v?itag=250&mime=audio%2Fwebm&clen=5"))
        assertEquals(opus, shared(opus))
    }

    private val asked = mutableListOf<String>()

    // youtube's own answer for the direct lookup, while everything NewPipe asks for fails
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        val direct = url.host == "direct"
        asked += if (direct) url.encodedPath else "newpipe"
        if (!direct) throw java.io.IOException("offline")
        val body = if (url.encodedPath == "/visitor_id") """{"responseContext":{"visitorData":"v"}}"""
            else """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[
                {"itag":137,"mimeType":"video/mp4","height":1080,"fps":25,"url":"https://g/video1080?itag=137"},
                {"itag":134,"mimeType":"video/mp4","height":360,"fps":25,"url":"https://g/video360?itag=134"},
                {"itag":140,"mimeType":"audio/mp4","url":"https://g/aac?itag=140"},
                {"itag":251,"mimeType":"audio/webm","url":"https://g/opus?itag=251"}]}}"""
        okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    private fun resolver(file: java.io.File? = null, on: () -> Boolean = { true }) =
        YoutubeResolver(http, file, YouTubeDirect(http, "https://direct"), on)

    @Test fun theDirectLookupGivesTheSameKindOfStreamsWithoutNewPipe() {
        val resolver = resolver()
        val stream = resolver.resolvePlayback("dQw4w9WgXcQ", 480)
        assertEquals("https://g/opus?itag=251", stream?.url)
        assertEquals("https://g/video360?itag=134", stream?.videoUrl)
        assertEquals(listOf("https://g/opus?itag=251", "https://g/aac?itag=140"), resolver.failover.urls(stream!!.url))
        assertEquals("https://g/aac?itag=140", resolver.shareable(stream.url))
        assertEquals(stream, resolver.resolvePlayback("dQw4w9WgXcQ", 480))
        assertEquals("the second play needs no lookup", listOf("/visitor_id", "/player"), asked)
    }

    @Test fun turnedOffOnlyNewPipeIsAsked() {
        assertNull(resolver(on = { false }).resolvePlayback("dQw4w9WgXcQ"))
        assertEquals(setOf("newpipe"), asked.toSet())
    }

    @Test fun turningTheSettingLooksASongUpTheOtherWayAlsoAfterARestart() {
        val file = temp.newFile("youtube-streams.json")
        var on = true
        val first = resolver(file) { on }
        assertEquals("https://g/opus?itag=251", first.resolvePlayback("dQw4w9WgXcQ")?.url)
        on = false
        assertNull(first.resolvePlayback("dQw4w9WgXcQ"))
        asked.clear()
        assertEquals("https://g/opus?itag=251", resolver(file).resolvePlayback("dQw4w9WgXcQ")?.url)
        assertEquals("kept over a restart", emptyList<String>(), asked)
    }

    @Test fun aSongWhoseDirectLinksAreRefusedIsLeftToNewPipe() {
        val resolver = resolver()
        val url = resolver.resolvePlayback("dQw4w9WgXcQ")!!.url
        asked.clear()
        runCatching { resolver.failover.open(url, { true }) { throw java.io.IOException("403") } }
        assertEquals(setOf("newpipe"), asked.toSet())
        asked.clear()
        resolver.forget(url)
        assertNull(resolver.resolvePlayback("dQw4w9WgXcQ"))
        assertEquals(setOf("newpipe"), asked.toSet())
    }
}
