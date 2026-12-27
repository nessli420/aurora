package com.aurora.music.data

import com.aurora.music.data.remote.YouTubeMusicClient
import com.aurora.music.data.remote.YouTubeMusicLogin
import com.aurora.music.data.remote.YouTubeMusicTransport
import com.aurora.music.data.remote.YouTubeMusicWebSession
import com.aurora.music.data.remote.string
import com.aurora.music.model.Song
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class YouTubeMusicPlaybackReportingTest {
    private val song = Song("abcdefghijk", "Song", "Artist", "Album", "", 200)
    private val session = Session("https://music.youtube.com", "Listener", "", "", ServerType.YOUTUBE_MUSIC, "channel")
    private fun report(
        event: PlaybackReportEvent = PlaybackReportEvent.START,
        position: Long = 0,
        listened: Long = position,
        state: PlaybackReportState = PlaybackReportState.PLAYING,
        id: String = "listen-1",
        rate: Float = 1f,
    ) = PlaybackReport(song, id, event, state, position, 200_000, listened, 1_000, rate)

    private class Fixture : YouTubeMusicTransport {
        var playerCalls = 0
        var playerFailure: Exception? = null
        var trackingFailure: Exception? = null
        var response = """{"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?ei=opaque&of=identity"},"videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime?ei=opaque&of=identity"}}}"""
        val pings = mutableListOf<Pair<String, Map<String, String>>>()
        var lastBody: JsonObject? = null
        override suspend fun request(endpoint: String, body: JsonObject): JsonObject {
            assertEquals("player", endpoint)
            lastBody = body
            assertEquals("abcdefghijk", body.string("videoId"))
            playerCalls++
            playerFailure?.let { throw it }
            return JsonParser.parseString(response).asJsonObject
        }

        override suspend fun trackPlayback(url: String, parameters: Map<String, String>) {
            trackingFailure?.let { throw it }
            pings += url to parameters
        }
    }

    @Test fun thePlayerRequestCarriesTheSignatureTimestamp() = runBlocking {
        val api = Fixture()
        YouTubeMusicBackend(session, api, signatureTimestamp = { 20739 }).reportPlayback(report())
        assertEquals(20739, api.lastBody!!.getAsJsonObject("playbackContext")
            .getAsJsonObject("contentPlaybackContext").get("signatureTimestamp").asInt)
        assertEquals(1, api.pings.size)
    }

    @Test fun listeningStartsOneAuthenticatedHistoryEntryAndReportsRealIntervals() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report())
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000))
        backend.reportPlayback(report(PlaybackReportEvent.SCROBBLE, 10_000))
        assertEquals(1, api.playerCalls)
        assertEquals(2, api.pings.size)
        assertTrue(api.pings.first().first.startsWith("https://music.youtube.com/api/stats/playback?"))
        assertEquals("0.000", api.pings[1].second["st"])
        assertEquals("10.000", api.pings[1].second["et"])
        assertEquals(1, api.pings.map { it.second["cpn"] }.distinct().size)
        assertTrue(api.pings[0].second["cpn"]!!.matches(Regex("[A-Za-z0-9_-]{16}")))
    }

    @Test fun pausedTimeAndSeeksDoNotBecomeWatchtime() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report())
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000, state = PlaybackReportState.PAUSED))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000, 10_000, PlaybackReportState.PAUSED))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000, 10_000))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 150_000, 10_000))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 160_000, 20_000))
        val heard = api.pings.filter { it.second["st"] != it.second["et"] && "st" in it.second }
        assertEquals(listOf("0.000", "150.000"), heard.map { it.second["st"] })
        assertEquals(listOf("10.000", "160.000"), heard.map { it.second["et"] })
    }

    @Test fun backwardSeekAndBufferingOnlyReportAudioThatAdvanced() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report(position = 100_000, listened = 0))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 20_000, 0))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 30_000, 10_000, PlaybackReportState.BUFFERING))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 30_000, 10_000))
        assertEquals("20.000", api.pings[1].second["st"])
        assertEquals("30.000", api.pings[1].second["et"])
        assertEquals("30.000", api.pings[2].second["st"])
        assertEquals("30.000", api.pings[2].second["et"])
    }

    @Test fun fasterPlaybackRecordsMediaRangeWithItsActualRate() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report(rate = 2f))
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 20_000, 10_000, rate = 2f))
        assertEquals("0.000", api.pings[1].second["st"])
        assertEquals("20.000", api.pings[1].second["et"])
        assertEquals("2.0", api.pings[1].second["rate"])
    }

    @Test fun repeatedRecordingGetsNewSessionAndStopOnlyFlushesRemainingRange() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report())
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000))
        backend.reportPlayback(report(PlaybackReportEvent.STOP, 12_000, state = PlaybackReportState.STOPPED))
        backend.reportPlayback(report(id = "listen-2"))
        assertEquals("10.000", api.pings[2].second["st"])
        assertEquals("12.000", api.pings[2].second["et"])
        assertEquals("1", api.pings[2].second["final"])
        assertNotEquals(api.pings[0].second["cpn"], api.pings[3].second["cpn"])
    }

    @Test fun duplicateStartsAndOrphanPausedOrStoppedReportsDoNotCreateViews() = runBlocking {
        val api = Fixture()
        val backend = YouTubeMusicBackend(session, api)
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, state = PlaybackReportState.PAUSED))
        backend.reportPlayback(report(PlaybackReportEvent.STOP, state = PlaybackReportState.STOPPED))
        backend.reportPlayback(report(PlaybackReportEvent.SCROBBLE, position = 100_000))
        assertEquals(0, api.playerCalls)
        backend.reportPlayback(report())
        backend.reportPlayback(report())
        assertEquals(1, api.playerCalls)
        assertEquals(1, api.pings.size)
    }

    @Test fun failedStartRetriesWithSameNonceWithoutInventingAlreadyHeardRange() = runBlocking {
        val api = Fixture().apply { trackingFailure = IOException("network") }
        val backend = YouTubeMusicBackend(session, api)
        try { backend.reportPlayback(report()); fail("Failure swallowed") } catch (_: IOException) {}
        api.trackingFailure = null
        backend.reportPlayback(report(PlaybackReportEvent.PROGRESS, 10_000))
        assertEquals(1, api.playerCalls)
        assertEquals(2, api.pings.size)
        assertEquals("0.000", api.pings[1].second["st"])
        assertEquals("10.000", api.pings[1].second["et"])
    }

    @Test fun missingTrackingDoesNotPretendThatHistoryWasSaved() = runBlocking {
        val api = Fixture().apply { response = "{}" }
        try { YouTubeMusicBackend(session, api).reportPlayback(report()); fail("Missing history accepted") }
        catch (_: IOException) {}
        assertTrue(api.pings.isEmpty())
    }

    @Test fun aTrackWithoutTrackingLinksIsAskedAboutAndReportedOnce() = runBlocking {
        val api = Fixture().apply { playerFailure = IOException("network") }
        val backend = YouTubeMusicBackend(session, api)
        var failures = 0
        suspend fun send(report: PlaybackReport) = try { backend.reportPlayback(report) } catch (_: IOException) { failures++ }
        send(report())
        api.playerFailure = null
        api.response = "{}"
        send(report(PlaybackReportEvent.PROGRESS, 30_000))
        assertEquals("a lost connection is tried again", 2, api.playerCalls)
        send(report(PlaybackReportEvent.PROGRESS, 60_000))
        send(report(PlaybackReportEvent.STOP, 70_000, state = PlaybackReportState.STOPPED))
        assertEquals(2, api.playerCalls)
        assertEquals(2, failures)
        send(report(id = "listen-2"))
        assertEquals("the next listen is asked about again", 3, api.playerCalls)
    }

    @Test fun cancellationPropagatesThroughPlayerAndTracking() = runBlocking {
        val api = Fixture().apply { playerFailure = CancellationException() }
        val backend = YouTubeMusicBackend(session, api)
        try { backend.reportPlayback(report()); fail("Cancellation swallowed") } catch (_: CancellationException) {}
        api.playerFailure = null
        api.trackingFailure = CancellationException()
        try { backend.reportPlayback(report()); fail("Cancellation swallowed") } catch (_: CancellationException) {}
    }

    private fun credentials() = YouTubeMusicWebSession("SAPISID=fixture; SID=fixture", "visitor", "channel", "2", "1.20260922.09.00", "fixture-agent", "delegated-channel")
    private fun response(request: Request, code: Int = 204) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture").body("".toResponseBody()).build()

    @Test fun trackingCookiesAndSelectedProfileStayOnFixedMusicOrigin() = runBlocking {
        val auth = credentials()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("music.youtube.com", request.url.host)
            assertEquals("GET", request.method)
            assertEquals(auth.cookie, request.header("Cookie"))
            assertEquals(auth.pageId, request.header("X-Goog-PageId"))
            assertEquals("2", request.header("X-Goog-AuthUser"))
            assertEquals("opaque", request.url.queryParameter("ei"))
            assertEquals("10.000", request.url.queryParameter("cmt"))
            val timestamp = request.header("Authorization")!!.substringAfter(' ').substringBefore('_').toLong()
            assertEquals(auth.authorization(timestamp), request.header("Authorization"))
            response(request)
        }.build()
        YouTubeMusicClient({ auth }, http).trackPlayback("https://s.youtube.com/api/stats/playback?ei=opaque&cmt=0", mapOf("cmt" to "10.000"))
    }

    @Test fun foreignTrackingUrlsNeverReceiveAccountCredentials() = runBlocking {
        var credentialsRead = false
        var requests = 0
        val client = YouTubeMusicClient({ credentialsRead = true; credentials() }, OkHttpClient.Builder()
            .addInterceptor { requests++; response(it.request()) }.build())
        val urls = listOf(
            "https://example.com/api/stats/playback", "http://music.youtube.com/api/stats/playback",
            "https://music.youtube.com:444/api/stats/playback", "https://music.youtube.com@evil.test/api/stats/playback",
            "https://username@music.youtube.com/api/stats/playback", "https://music.youtube.com/youtubei/v1/player",
            "https://music.youtube.com/api/stats/playback#fragment", "https://music.youtube.com.evil.test/api/stats/playback",
        )
        for (url in urls) {
            try { client.trackPlayback(url, emptyMap()); fail("Unsafe tracking address accepted") } catch (_: IllegalArgumentException) {}
        }
        assertFalse(credentialsRead)
        assertEquals(0, requests)
    }

    @Test fun unauthorizedTrackingIsReportedAsExpiredAccount() = runBlocking {
        val client = YouTubeMusicClient({ credentials() }, OkHttpClient.Builder()
            .addInterceptor { response(it.request(), 401) }.build())
        try { client.trackPlayback("https://music.youtube.com/api/stats/playback", emptyMap()); fail("Expired session accepted") }
        catch (_: MediaAccountExpiredException) {}
    }

    private fun answer(request: Request, json: String, vararg cookies: String) = response(request, 200).newBuilder()
        .apply { cookies.forEach { addHeader("Set-Cookie", it) } }.body(json.toResponseBody()).build()

    private fun page(loggedIn: Int, button: Boolean = true) = """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"$loggedIn"}]}]}""" +
        (if (button) ""","contents":[{"button":{"navigationEndpoint":{"signInEndpoint":{"hack":true}}}}]}""" else "}")

    @Test fun aLibraryAnsweredForAGuestMeansTheLoginExpired() = runBlocking {
        var body = page(0)
        val http = OkHttpClient.Builder().addInterceptor { answer(it.request(), body) }.build()
        val client = YouTubeMusicClient({ credentials() }, http)
        suspend fun expired(id: String, client: YouTubeMusicClient, endpoint: String = "browse") =
            try { client.request(endpoint, com.aurora.music.data.remote.json("browseId" to id)); false } catch (_: MediaAccountExpiredException) { true }
        listOf("VLLM", "FEmusic_liked_playlists", "FEmusic_liked_albums", "FEmusic_liked_videos", "FEmusic_library_corpus_track_artists")
            .forEach { assertTrue(it, expired(it, client)) }
        // these answer a guest too, and still work without the account
        assertFalse(expired("FEmusic_home", client))
        assertFalse(expired("VLPLfixture", client))
        assertFalse(expired("VLLM", client, "account/account_menu"))
        assertFalse(expired("VLLM", YouTubeMusicClient(null, http)))
        body = page(1)
        assertFalse(expired("VLLM", client))
        body = page(0, button = false)
        assertFalse(expired("VLLM", client))
    }

    @Test fun renewedCookiesReplaceTheOldOnes() {
        val url = "https://music.youtube.com/youtubei/v1/browse".toHttpUrl()
        val login = YouTubeMusicWebSession("SAPISID=one; SID=two; SIDCC=three", "visitor", "channel", "2", pageId = "page")
        fun renewed(vararg headers: String) = login.renewed(headers.map { Cookie.parse(url, it)!! })
        val next = renewed("SID=new; Domain=.youtube.com; Path=/; Max-Age=600; Secure", "SIDCC=newer; Domain=.youtube.com; Path=/; Max-Age=600")
        assertEquals("SAPISID=one; SID=new; SIDCC=newer", next.cookie)
        assertEquals(listOf("visitor", "channel", "2", "page"), listOf(next.visitorData, next.dataSyncId, next.authUser, next.pageId))
        assertSame(login, renewed("SID=; Domain=.youtube.com; Path=/; Max-Age=600"))
        assertSame(login, renewed("SID=EXPIRED; Domain=.youtube.com; Path=/; Expires=Mon, 01-Jan-1990 00:00:00 GMT"))
        assertSame(login, renewed("SID=elsewhere; Path=/youtubei"))
        assertSame(login, renewed("OTHER=1; Domain=.youtube.com; Path=/; Max-Age=600"))
        val elsewhere = Cookie.parse("https://www.youtube.com/".toHttpUrl(), "SID=www; Path=/; Max-Age=600")!!
        assertSame(login, login.renewed(listOf(elsewhere)))
    }

    @Test fun aLoginSendsRenewedCookiesAndSavesTheLastingOnes() = runBlocking {
        var stored = YouTubeMusicWebSession("SAPISID=one; SID=two; SIDCC=three", "visitor").encode()
        var time = System.currentTimeMillis()
        val saves = mutableListOf<String>()
        val login = YouTubeMusicLogin({ stored }, { stored = it; saves += YouTubeMusicWebSession.decode(it).cookie }, { time })
        var renew = "SIDCC=four"
        var code = 200
        val sent = mutableListOf<String?>()
        val client = YouTubeMusicClient(login::session, OkHttpClient.Builder().addInterceptor {
            sent += it.request().header("Cookie")
            answer(it.request(), "{}", "$renew; Domain=.youtube.com; Path=/; Max-Age=86400").newBuilder().code(code).build()
        }.build(), login::renew)
        suspend fun ask() = client.request("browse", JsonObject())
        ask()
        assertTrue("a cookie that always changes was written at once", saves.isEmpty())
        renew = "SID=five"
        ask()
        assertEquals("SAPISID=one; SID=two; SIDCC=four", sent.last())
        assertEquals(listOf("SAPISID=one; SID=five; SIDCC=four"), saves)
        renew = "SIDCC=six"
        time += 11 * 60_000
        ask()
        assertEquals("SAPISID=one; SID=five; SIDCC=six", saves.last())
        renew = "SID=refused"
        code = 401
        try { ask(); fail("Expired session accepted") } catch (_: MediaAccountExpiredException) {}
        assertEquals(2, saves.size)
        // signed out while an answer was on its way
        stored = ""
        login.renew(listOf(Cookie.parse("https://music.youtube.com/".toHttpUrl(), "SID=late; Max-Age=600")!!))
        assertEquals("", stored)
        try { login.session(); fail("Removed login still used") } catch (_: IOException) {}
    }

    @Test fun trackingRedirectsAreRejected() = runBlocking {
        var requests = 0
        val client = YouTubeMusicClient({ credentials() }, OkHttpClient.Builder().addInterceptor {
            requests++
            response(it.request(), 302).newBuilder().header("Location", "https://example.com").build()
        }.build())
        try { client.trackPlayback("https://music.youtube.com/api/stats/playback", emptyMap()); fail("Redirect accepted") }
        catch (_: IOException) {}
        assertEquals(1, requests)
    }

    @Test fun delegatedProfileSurvivesStorageAndRegularProfileDoesNotUseDataSyncAsPageId() = runBlocking {
        assertEquals("delegated-channel", YouTubeMusicWebSession.decode(credentials().encode()).pageId)
        val regular = YouTubeMusicWebSession("SAPISID=fixture", "visitor", "ordinary-user", pageId = "")
        assertEquals("", YouTubeMusicWebSession.decode(regular.encode()).pageId)
        val client = YouTubeMusicClient({ regular }, OkHttpClient.Builder().addInterceptor {
            assertNull(it.request().header("X-Goog-PageId"))
            val body = okio.Buffer().also { buffer -> it.request().body!!.writeTo(buffer) }.readUtf8()
            assertFalse(JsonParser.parseString(body).asJsonObject.getAsJsonObject("context").getAsJsonObject("user").has("onBehalfOfUser"))
            response(it.request(), 200).newBuilder().body("{}".toResponseBody()).build()
        }.build())
        assertEquals(JsonObject(), client.request("player", JsonObject()))
    }
}
