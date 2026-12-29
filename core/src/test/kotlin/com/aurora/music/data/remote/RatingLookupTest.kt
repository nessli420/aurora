package com.aurora.music.data.remote

import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingMatcher
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.artwork.CoverArtClient
import com.aurora.music.data.artwork.CoverSearchRateLimit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class RatingLookupTest {
    private val server = MockWebServer()
    private val asked = mutableListOf<HttpUrl>()
    private var turns = 0
    private var answer: (HttpUrl) -> MockResponse = { MockResponse().setResponseCode(404) }
    private val matcher by lazy { RatingMatcher(RatingLookup(server = server.url("/"), waitsMs = listOf(1, 1, 1), beforeRequest = { turns++ })) }
    private val song = RatingSubject(RatingKind.SONG, "Harbor Lights", "The Tides", "Low Water", 200)

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("GET", request.method)
                assertEquals(CoverArtClient.USER_AGENT, request.getHeader("User-Agent"))
                val url = request.requestUrl!!
                assertEquals("json", url.queryParameter("fmt"))
                synchronized(asked) { asked += url }
                return answer(url)
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun find(subject: RatingSubject = song) = runBlocking { matcher.find(subject) }
    private fun json(body: String) = MockResponse().setBody(body)
    private fun recording(id: String, title: String = "Harbor Lights", length: Int = 200_000, more: String = "") =
        """{"id":"$id","title":"$title","length":$length,"artist-credit":[{"name":"The Tides"}],"releases":[{"title":"Low Water","status":"Official","date":"2004-05-01","release-group":{"primary-type":"Album"}}]$more}"""
    private fun found(match: RatingMatch) = (match as RatingMatch.Found).target.mbid
    private val paths get() = asked.map { it.encodedPath.removePrefix("/ws/2/") }

    @Test fun aBusyServerIsAskedAgainAndEveryTryWaitsItsTurn() {
        answer = { if (asked.size < 3) MockResponse().setResponseCode(503) else json("""{"recordings":[${recording("rec")}]}""") }
        val target = (find() as RatingMatch.Found).target
        assertEquals(listOf("rec", "Harbor Lights", "The Tides", "Low Water"), listOf(target.mbid, target.title, target.artist, target.album))
        assertEquals(200, target.lengthSec)
        assertEquals(3, asked.size)
        assertEquals(3, turns)
    }

    @Test fun aServerThatStaysBusyIsNotTheSameAsAMissingSong() {
        answer = { MockResponse().setResponseCode(503) }
        assertEquals(RatingMatch.Unreachable, find())
        assertEquals(4, asked.size)
        assertNull(runBlocking { matcher.search(RatingKind.SONG, "harbor lights") })
    }

    @Test fun offlineIsUnreachableAtOnce() {
        val offline = matcher
        server.shutdown()
        assertEquals(RatingMatch.Unreachable, runBlocking { offline.find(song) })
        assertEquals(1, turns)
    }

    @Test fun aPageInsteadOfAnAnswerIsUnreachable() {
        for (body in listOf("<html>down for repairs</html>", "")) {
            answer = { json(body) }
            assertEquals(RatingMatch.Unreachable, find())
        }
    }

    @Test fun aSongNobodyListsIsMissing() {
        answer = { json("""{"recordings":[]}""") }
        assertEquals(RatingMatch.Missing, find())
        assertEquals(2, asked.size)
        assertEquals(RatingMatch.Missing, find(song.copy(title = " ")))
    }

    @Test fun gapsInAnAnswerDoNoHarm() {
        answer = { json("""{"recordings":[{"id":null},{"id":"a","title":null},{"id":"rec","title":"Harbor Lights","length":null,"disambiguation":null,"video":null,"artist-credit":[{"name":null,"artist":{"name":"The Tides","aliases":null}}],"releases":[{"title":null,"release-group":null,"media":null}]},{"id":"b","title":"Harbor Lights","artist-credit":null,"releases":null}]}""") }
        assertEquals("rec", found(find()))
    }

    private val id = "0a1b2c3d-0000-4000-8000-000000000001"

    @Test fun anIdIsLookedUpFirst() {
        answer = { json(recording(id)) }
        assertEquals(id, found(find(song.copy(mbid = id, videoId = "abc"))))
        assertEquals(listOf("recording/$id"), paths)
        // the file can say anything
        assertEquals("Low Water" to 2004, (find(song.copy(mbid = id, album = "Car Mix")) as RatingMatch.Found).target.run { album to year })
    }

    @Test fun anIdThatIsGoneGoesOnToTheSearch() {
        answer = { if (it.queryParameter("query") == null) MockResponse().setResponseCode(404) else json("""{"recordings":[${recording("rec")}]}""") }
        assertEquals("rec", found(find(song.copy(mbid = id))))
        assertEquals(listOf("recording/$id", "recording"), paths)
        // what isn't an id is never sent as one
        asked.clear()
        assertEquals("rec", found(find(song.copy(mbid = "12/../3"))))
        assertEquals(listOf("recording"), paths)
        assertTrue(asked.single().queryParameter("query")!!.startsWith("recording:"))
    }

    @Test fun theIdOfATrackOrReleaseIsFoundByTheSearch() {
        val live = """{"id":"track's","title":"Harbour Lights","disambiguation":"live","releases":[{"title":"Low Water","media":[{"track":[{"id":"$id","title":"Harbour Lights"}]}]}]}"""
        answer = { if (it.queryParameter("query")?.startsWith("tid:$id OR (recording:") == true) json("""{"recordings":[${recording("rec")},$live]}""") else MockResponse().setResponseCode(404) }
        assertEquals("track's", found(find(song.copy(mbid = id.uppercase()))))
        answer = { if (it.queryParameter("query")?.startsWith("reid:$id OR ((") == true) json("""{"release-groups":[{"id":"group","title":"Low Water","releases":[{"id":"$id"}]}]}""") else MockResponse().setResponseCode(404) }
        assertEquals("group", found(find(RatingSubject(RatingKind.ALBUM, "Low Tide", "The Tides", mbid = id))))
    }

    @Test fun aTrackOrReleaseIsNeverAskedForAsARecordingOrGroup() {
        val track = id.replace("0a1b", "1f3c")
        val answered = """{"recordings":[${recording("other")},{"id":"track's","title":"Harbour Lights","releases":[{"title":"Low Water","media":[{"track":[{"id":"$track","title":"Harbour Lights"}]}]}]}]}"""
        answer = { if (it.queryParameter("query")?.startsWith("tid:$track OR (recording:") == true) json(answered) else MockResponse().setResponseCode(404) }
        assertEquals("track's", found(find(song.copy(partId = track))))
        assertEquals(listOf("recording"), paths)
        // the recording goes first, and the track still counts once that is gone
        asked.clear()
        assertEquals("track's", found(find(song.copy(mbid = id, partId = track.uppercase()))))
        assertEquals(listOf("recording/$id", "recording"), paths)
        asked.clear()
        answer = { if (it.queryParameter("query")?.startsWith("reid:$track OR ((") == true) json("""{"release-groups":[{"id":"group","title":"Low Water","releases":[{"id":"$track"}]}]}""") else MockResponse().setResponseCode(404) }
        val album = (find(RatingSubject(RatingKind.ALBUM, "Low Tide", "The Tides", partId = track)) as RatingMatch.Found).target
        assertEquals("a page that names another release can tell it is this one", "group" to setOf(track), album.mbid to album.releases)
        assertEquals(listOf("release-group"), paths)
        // what isn't an id is never sent as one
        asked.clear()
        find(song.copy(partId = "12 OR 3"))
        assertTrue(asked.none { "tid:" in it.queryParameter("query").orEmpty() })
    }

    private fun linked(video: Boolean) = """{"url-count":1,"urls":[{"relations":[{"recording":{"id":"linked","title":"Harbor Lights","length":262000,"video":$video}}]}]}"""

    @Test fun aYouTubeLinkNamesTheRecording() {
        answer = { json(linked(false)) }
        val target = (find(song.copy(videoId = "a_b-c")) as RatingMatch.Found).target
        assertEquals("this answer names no album", listOf("linked", "The Tides", ""), listOf(target.mbid, target.artist, target.album))
        assertEquals(listOf("https://www.youtube.com/watch?v=a_b-c", "https://music.youtube.com/watch?v=a_b-c"), asked.single().queryParameterValues("resource"))
    }

    @Test fun aLinkToTheMusicVideoIsNotTheSong() {
        answer = { json(if (it.encodedPath.endsWith("/url")) linked(true) else """{"recordings":[${recording("rec")}]}""") }
        assertEquals("rec", found(find(song.copy(videoId = "abc"))))
        // unless there is nothing else, and then the person is asked
        answer = { json(if (it.encodedPath.endsWith("/url")) linked(true) else """{"recordings":[]}""") }
        assertEquals(listOf("linked" to "video"), (find(song.copy(videoId = "abc")) as RatingMatch.Unclear).options.map { it.mbid to it.note })
    }

    @Test fun aLinkNobodyAddedGoesOnToTheSearch() {
        answer = { if (it.encodedPath.endsWith("/url")) MockResponse().setResponseCode(404) else json("""{"recordings":[${recording("rec")}]}""") }
        assertEquals("rec", found(find(song.copy(videoId = "abc"))))
    }

    @Test fun aSearchByHandWantsEveryWordAndThenAnyOfThem() {
        answer = { json("""{"recordings":[${if (asked.size == 1) "" else recording("rec")}]}""") }
        assertEquals(listOf("rec"), runBlocking { matcher.search(RatingKind.SONG, " harbor  \"tides\" ") }!!.map { it.mbid })
        assertEquals("""(recording:"harbor" OR artist:"harbor") AND (recording:"\"tides\"" OR artist:"\"tides\"") AND NOT video:true AND NOT comment:live""", asked[0].queryParameter("query"))
        assertEquals("""recording:"harbor" OR artist:"harbor" OR recording:"\"tides\"" OR artist:"\"tides\""""", asked[1].queryParameter("query"))
        assertEquals(emptyList<Any>(), runBlocking { matcher.search(RatingKind.SONG, " ") })
    }

    @Test fun typingLiveAlsoFindsWhatOnlySaysSoBesideItsTitle() {
        answer = { json("""{"recordings":[${recording("rec")}]}""") }
        runBlocking { matcher.search(RatingKind.SONG, "harbor Live") }
        assertEquals("""(recording:"harbor" OR artist:"harbor") AND (recording:"Live" OR artist:"Live" OR comment:live OR secondarytype:live) AND NOT video:true""", asked.single().queryParameter("query"))
    }

    @Test fun quotesAndSlashesStayInsideTheirPhrase() {
        answer = { json("""{"recordings":[]}""") }
        find(RatingSubject(RatingKind.SONG, """Say "Hi" \ OR *""", """A"B""", durationSec = 100))
        val query = asked.first().queryParameter("query")!!
        assertTrue(query, query.startsWith("""recording:"Say \"Hi\" \\ OR *" AND artist:"A\"B" AND dur:[92000 TO 108000]"""))
    }

    @Test fun placeholdersForMissingTagsAreNotNames() {
        answer = { json("""{"recordings":[${recording("rec")}]}""") }
        for (artist in listOf("Unknown Artist", "<unknown>")) {
            asked.clear()
            assertEquals(listOf("rec"), (find(song.copy(artist = artist, album = "Unknown Album")) as RatingMatch.Unclear).options.map { it.mbid })
            assertEquals("""recording:"Harbor Lights" AND dur:[192000 TO 208000] AND NOT comment:live AND NOT video:true""", asked.single().queryParameter("query"))
        }
        assertEquals(RatingMatch.Missing, find(RatingSubject(RatingKind.ALBUM, "Unknown Album", "The Tides")))
    }

    // without tags the name of the file is the title
    @Test fun aFileNamedAfterArtistAndTitleIsFound() {
        answer = { json("""{"recordings":[${recording("other", title = "The Tides")},${recording("rec")}]}""") }
        assertEquals("rec", found(find(RatingSubject(RatingKind.SONG, "The Tides - Harbor Lights", "Unknown Artist", "Unknown Album", 200))))
        assertTrue(asked.single().queryParameter("query")!!.startsWith("""recording:"Harbor Lights" AND artist:"Tides""""))
    }

    @Test fun aCancelledSearchDoesNotGoOnAsIfItFailed() = runBlocking {
        val slow = MockWebServer().apply {
            protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            enqueue(json("""{"recordings":[]}""").setHeadersDelay(1, TimeUnit.SECONDS))
        }
        val http = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()
        var wentOn = false
        val search = launch(Dispatchers.Default) {
            RatingMatcher(RatingLookup(http, slow.url("/"), beforeRequest = {})).search(RatingKind.SONG, "harbor lights")
            wentOn = true
        }
        slow.takeRequest(5, TimeUnit.SECONDS)
        search.cancelAndJoin()
        slow.shutdown()
        assertFalse(wentOn)
    }

    @Test fun aLookupGoesBeforeCoversAndTheNewestBeforeTheOthers() = runBlocking {
        val order = mutableListOf<String>()
        CoverSearchRateLimit.awaitTurn()
        val all = listOf("cover" to false, "next cover" to false, "lookup" to true, "newer lookup" to true).map { (name, urgent) ->
            launch(start = CoroutineStart.UNDISPATCHED) { CoverSearchRateLimit.awaitTurn(urgent); order += name }
        }
        all.joinAll()
        assertEquals(listOf("newer lookup", "lookup"), order - setOf("cover", "next cover"))
        assertEquals("next cover", order.last())
    }
}
