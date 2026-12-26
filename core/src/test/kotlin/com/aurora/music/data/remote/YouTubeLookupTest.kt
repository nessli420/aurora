package com.aurora.music.data.remote

import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeDownloadFormat
import com.aurora.music.data.YouTubeLookupChoice
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.data.YouTubeTrackTags
import com.aurora.music.model.TrackComment
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale

class YouTubeLookupTest {
    private var player = playing()
    private var page = ""
    private val asked = mutableListOf<String>()
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        asked += request.url.encodedPath
        val answer = when (request.url.encodedPath) {
            "/youtubei/v1/visitor_id" -> """{"responseContext":{"visitorData":"v"}}"""
            "/youtubei/v1/player" -> if ("\"WEB\"" in body) ABOUT else player
            "/youtubei/v1/next" -> page
            else -> throw IOException("offline")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("").body(answer.toResponseBody()).build()
    }.build()
    private var choice = YouTubeLookupChoice.TONEARM
    private val lookups = YouTubeLookups(http) { choice }

    @Test fun theSettingNamesTheOnlyLookupThatIsAsked() {
        assertSame(lookups.tonearm, lookups.chosen)
        choice = YouTubeLookupChoice.NEWPIPE
        assertSame(lookups.newPipe, lookups.chosen)
        for (lookup in listOf(lookups.tonearm, lookups.newPipe)) assertSame(lookup, lookups.named(lookup.key))
    }

    @Test fun streamsComeBestFirst() {
        val streams = lookups.tonearm.streams(ID)
        assertEquals(listOf("https://opus/", "https://aac/"), streams.audio.map { it.url })
        assertEquals(listOf(150, 129), streams.audio.map { it.kbps })
        assertEquals(listOf(1080 to false, 1080 to true, 360 to true), streams.video.map { it.height to it.h264 })
        assertTrue(!streams.live && streams.playlist == null)
    }

    @Test fun aLiveStreamPlaysFromItsPlaylist() {
        player = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID","isLive":true},"streamingData":{"hlsManifestUrl":"https://live/"}}"""
        val streams = lookups.tonearm.streams(ID)
        assertTrue(streams.live && streams.audio.isEmpty())
        assertEquals("https://live/" to YouTubeLookup.HLS, streams.playlist!!.let { it.url to it.mimeType })
        assertEquals("nothing to save", emptyList<YouTubeAudioOption>(), lookups.tonearm.download(ID).options)
    }

    @Test fun whatAVideoIsRefusedForTellsWhetherToTryAgain() {
        player = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}"""
        assertThrows(YouTubeLookup.Unavailable::class.java) { lookups.tonearm.streams(ID) }
        player = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""
        assertThrows(IOException::class.java) { lookups.tonearm.streams(ID) }
    }

    @Test fun aDownloadGetsItsTagsFromTheDescription() {
        val download = lookups.tonearm.download(ID)
        assertEquals(YouTubeTrackTags("Song", "Artist, Guest", "Album", "2017"), download.tags)
        assertEquals("https://big", download.thumbnailUrl)
        assertEquals(listOf(YouTubeAudioOption("https://opus/", YouTubeDownloadFormat.OPUS, 150), YouTubeAudioOption("https://aac/", YouTubeDownloadFormat.M4A, 129)), download.options)
    }

    @Test fun commentsComeByPageAndAreNullWhenTurnedOff() {
        fun rows(kind: String, next: String) = """{"onResponseReceivedEndpoints":[{"$kind":{"continuationItems":[{"commentThreadRenderer":{}}$next]}}],"mutations":[
            {"commentEntityPayload":{"properties":{"commentId":"c1","content":{"content":"Nice"},"publishedTime":"2 days ago"},"author":{"displayName":"@fan","avatarThumbnailUrl":"https://a"},"toolbar":{"likeCountNotliked":"1.2K"}}}]}"""
        page = rows("reloadContinuationItemsCommand", """,{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"more"}}}}""")
        val first = lookups.tonearm.comments(ID, null)!!
        assertEquals(listOf(TrackComment("c1", "Nice", -1, "@fan", "https://a", 1200, "2 days ago")), first.comments)
        assertEquals("more", first.next)
        page = rows("appendContinuationItemsAction", "")
        assertNull(lookups.tonearm.comments(ID, first.next)!!.next)
        page = "{}"
        assertNull(lookups.tonearm.comments(ID, null))
    }

    @Test fun agesAreWordedInALanguageYouTubeKnows() {
        assertEquals(listOf("nl", "id", "zh-CN", "zh-TW", "zh-TW", "zh-CN"), listOf("nl-NL", "id", "zh", "zh-TW", "zh-Hant-HK", "zh-Hans-HK").map { TonearmLookup.language(Locale.forLanguageTag(it)) })
    }

    private class Known(private val videos: List<YouTubeLookup.Found>, private val songs: List<YouTubeLookup.Found> = emptyList()) : YouTubeLookup {
        override val key = "known"
        override fun search(query: String, source: YouTubeSearchMatch.Source) = if (source == YouTubeSearchMatch.Source.SONGS) songs else videos
        override fun streams(videoId: String) = YouTubeLookup.Streams(emptyList())
        override fun download(videoId: String) = error("not asked")
        override fun comments(videoId: String, next: Any?) = null
        override fun signatureTimestamp(videoId: String) = null
    }

    private fun video(id: String, title: String, by: String, seconds: Int = 200, plays: Long = 0) = YouTubeLookup.Found(id, title, by, seconds, "", plays)
    private fun knowing(known: Known) = YouTubeLookups(known, lookups.newPipe) { YouTubeLookupChoice.TONEARM }

    @Test fun theArtistsOwnMusicVideoComesFirstAndOtherTakesNever() {
        val found = knowing(Known(listOf(video("cover", "Artist - Song (cover)", "Fan"), video("long", "Artist - Song", "Fan", 900), video("fan", "Artist - Song", "Fan", plays = 5),
            video("popular", "Artist - Song", "Other", plays = 5_000_000), video("own", "Song (Official Video)", "ArtistVEVO"), video("vevo", "Artist - Song (Official Video)", "Artist"), video("other", "Artist - Different", "Artist"))))
        val tried = mutableListOf<String>()
        assertNull(found.musicVideo("Artist, Guest", "Song", 200) { tried += it; null })
        assertEquals(listOf("vevo", "popular", "fan"), tried)
        assertEquals("popular", found.musicVideo("Artist", "Song", 200) { id -> id.takeIf { it != "vevo" } })
        assertNull(found.musicVideo("", "Song", 200) { it })
    }

    @Test fun plainVideosAreOnlyListedWithoutSongs() {
        val videos = listOf(video("a", "A", "B"), video("a", "A", "B"), video("live", "L", "B", 0))
        assertEquals(listOf("a"), knowing(Known(videos)).songs("q").map { it.videoId })
        assertEquals(listOf("s"), knowing(Known(videos, listOf(video("s", "S", "B")))).songs("q").map { it.videoId })
    }

    private companion object {
        const val ID = "aaaaaaaaaaa"
        const val ABOUT = """{"videoDetails":{"videoId":"$ID","shortDescription":"Provided to YouTube by X\n\nSong · Artist · Guest\n\nAlbum","thumbnail":{"thumbnails":[{"url":"https://big","height":1080}]}},
            "microformat":{"playerMicroformatRenderer":{"publishDate":"2017-02-09T05:02:12-08:00"}}}"""
        fun playing() = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$ID","title":"Song","author":"Artist - Topic","lengthSeconds":"212"},"streamingData":{"adaptiveFormats":[
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":360,"fps":30,"url":"https://v360/"},{"mimeType":"video/webm; codecs=\"vp9\"","height":1080,"fps":60,"url":"https://vp9/"},
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"fps":30,"url":"https://v1080/"},
            {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","audioQuality":"AUDIO_QUALITY_MEDIUM","averageBitrate":129000,"url":"https://aac/"},
            {"mimeType":"audio/webm; codecs=\"opus\"","audioQuality":"AUDIO_QUALITY_MEDIUM","averageBitrate":150000,"url":"https://opus/"}]}}"""
    }
}
