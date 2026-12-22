package com.aurora.music.playback

import okhttp3.OkHttpClient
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
}
