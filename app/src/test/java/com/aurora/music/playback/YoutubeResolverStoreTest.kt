package com.aurora.music.playback

import com.aurora.music.data.YouTubeLookupChoice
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
            {"key":"aaaaaaaaaaa:max:tonearm","videoId":"aaaaaaaaaaa","audio":["https://old"],"expiresAt":1},
            {"key":"dQw4w9WgXcQ:max:tonearm","videoId":"dQw4w9WgXcQ","audio":["https://a/1","https://a/2"],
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
        file.writeText("""[{"key":"dQw4w9WgXcQ:max:tonearm","videoId":"dQw4w9WgXcQ","audio":["https://a/1","https://a/2"],"expiresAt":$later}]""")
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

    // youtube's answers to Tonearm, while everything NewPipe asks for fails
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val tonearm = request.header("X-YouTube-Client-Version") == "0.1"
        asked += if (tonearm) request.url.encodedPath.substringAfterLast('/') else "newpipe"
        if (!tonearm) throw java.io.IOException("offline")
        val visitor = asked.count { it == "visitor_id" }
        val body = if (asked.last() == "visitor_id") """{"responseContext":{"visitorData":"v$visitor"}}"""
            else """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[
                {"mimeType":"video/mp4","height":1080,"fps":25,"url":"https://g/video1080?itag=137"},
                {"mimeType":"video/mp4","height":360,"fps":25,"url":"https://g/video360?itag=134"},
                {"mimeType":"audio/mp4; codecs=\"mp4a\"","averageBitrate":129000,"url":"https://g/aac?itag=140&v=$visitor"},
                {"mimeType":"audio/webm; codecs=\"opus\"","averageBitrate":135000,"url":"https://g/opus?itag=251&v=$visitor"}]}}"""
        okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()

    private fun resolver(file: java.io.File? = null, choice: () -> YouTubeLookupChoice = { YouTubeLookupChoice.TONEARM }) = YoutubeResolver(http, file, choice)

    @Test fun aSongIsOfferedWithItsVideoFromOneLookup() {
        val resolver = resolver()
        val stream = resolver.resolvePlayback("dQw4w9WgXcQ", 480)
        assertEquals("https://g/opus?itag=251&v=1", stream?.url)
        assertEquals("https://g/video360?itag=134", stream?.videoUrl)
        assertEquals(listOf("https://g/opus?itag=251&v=1", "https://g/aac?itag=140&v=1"), resolver.failover.urls(stream!!.url))
        assertEquals("https://g/aac?itag=140&v=1", resolver.shareable(stream.url))
        assertEquals(stream, resolver.resolvePlayback("dQw4w9WgXcQ", 480))
        assertEquals("the second play needs no lookup", listOf("visitor_id", "player"), asked)
    }

    @Test fun onlyNewPipeIsAskedWhenItIsChosen() {
        assertNull(resolver { YouTubeLookupChoice.NEWPIPE }.resolvePlayback("dQw4w9WgXcQ"))
        assertEquals(setOf("newpipe"), asked.toSet())
    }

    @Test fun changingTheSettingLooksASongUpTheOtherWayAlsoAfterARestart() {
        val file = temp.newFile("youtube-streams.json")
        var choice = YouTubeLookupChoice.TONEARM
        val first = resolver(file) { choice }
        assertEquals("https://g/opus?itag=251&v=1", first.resolvePlayback("dQw4w9WgXcQ")?.url)
        choice = YouTubeLookupChoice.NEWPIPE
        assertNull(first.resolvePlayback("dQw4w9WgXcQ"))
        asked.clear()
        assertEquals("https://g/opus?itag=251&v=1", resolver(file).resolvePlayback("dQw4w9WgXcQ")?.url)
        assertEquals("kept over a restart", emptyList<String>(), asked)
    }

    @Test fun refusedLinksAreReplacedByAnotherVisitorsAndNeverThroughNewPipe() {
        val resolver = resolver()
        val url = resolver.resolvePlayback("dQw4w9WgXcQ")!!.url
        val opened = resolver.failover.open(url, { true }) { if ("v=1" in it) throw java.io.IOException("403") else it }
        assertEquals("https://g/opus?itag=251&v=2", opened)
        resolver.forget(resolver.resolvePlayback("dQw4w9WgXcQ")!!.url)
        assertEquals("https://g/opus?itag=251&v=3", resolver.resolvePlayback("dQw4w9WgXcQ")?.url)
        assertEquals(List(3) { listOf("visitor_id", "player") }.flatten(), asked)
    }
}
