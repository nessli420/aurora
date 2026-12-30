package com.aurora.music.data.remote

import com.aurora.music.data.CommunityRating
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.PendingRating
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SubmitResult
import com.aurora.music.data.artwork.CoverSearchRateLimit
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticRecorder
import com.aurora.music.diagnostics.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class RatingClientsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val asked = mutableListOf<String>()
    private var turns = 0
    // the real addresses stay in the clients, only the connection goes to the fake server
    private val http = AuroraHttp.base.newBuilder().addInterceptor { chain ->
        val url = chain.request().url
        asked += "${url.scheme}://${url.host}"
        chain.proceed(chain.request().newBuilder().url(server.url("/").newBuilder().encodedPath(url.encodedPath).encodedQuery(url.encodedQuery).build()).build())
    }.build()

    private class Login(vararg tokens: String?) : MusicBrainzLogin {
        private val left = ArrayDeque(tokens.toList())
        val turnedAway = mutableListOf<String>()
        override val name = MutableStateFlow<String?>("somebody")
        override val refused = MutableStateFlow(false)
        override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit) = error("not here")
        override suspend fun signOut() = Unit
        override suspend fun token() = left.first()
        override suspend fun tokenRefused(token: String) { turnedAway += token; left.removeFirst() }
    }

    private val song = RatingTarget(RatingKind.SONG, SONG, "Song", "Artist")
    private val album = RatingTarget(RatingKind.ALBUM, ALBUM, "Album", "Artist")
    private val fourStars = listOf(PendingRating(RatingKind.SONG, SONG, 4))

    @Before fun start() = server.start()
    @After fun stop() { Diagnostics.recording = null; server.shutdown() }

    private fun musicBrainz(login: MusicBrainzLogin = Login("first", "second")) = MusicBrainzRatings(http, login, listOf(1, 1)) { turns++ }
    private val listenBrainz = ListenBrainzClient(http)
    private fun answer(code: Int, body: String = "") = server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    private fun musicBrainzTakesIt() = answer(200, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<metadata xmlns=\"http://musicbrainz.org/ns/mmd-2.0#\"><message><text>OK</text></message></metadata>\n")
    private fun redirect(code: Int, to: String) = server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", to))
    private fun next(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!
    private fun body(songs: String, albums: String = "") =
        """<?xml version="1.0" encoding="UTF-8"?><metadata xmlns="http://musicbrainz.org/ns/mmd-2.0#">$songs$albums</metadata>"""

    @Test fun songsAndAlbumsGoInOneRequest() = runBlocking {
        musicBrainzTakesIt()
        val waiting = listOf(PendingRating(RatingKind.ALBUM, ALBUM, 5), PendingRating(RatingKind.SONG, SONG, 4), PendingRating(RatingKind.SONG, OTHER, 1))
        assertEquals(SubmitResult.SENT, musicBrainz().send(waiting))
        val request = next()
        assertEquals("POST /ws/2/rating?client=aurora-1.0 HTTP/1.1", request.requestLine)
        assertEquals("Bearer first", request.getHeader("Authorization"))
        assertEquals("application/xml; charset=utf-8", request.getHeader("Content-Type"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("Aurora/"))
        assertEquals(body(
            """<recording-list><recording id="$SONG"><user-rating>80</user-rating></recording><recording id="$OTHER"><user-rating>20</user-rating></recording></recording-list>""",
            """<release-group-list><release-group id="$ALBUM"><user-rating>100</user-rating></release-group></release-group-list>"""), request.body.readUtf8())
        assertEquals(listOf("https://musicbrainz.org"), asked)
        assertEquals(1, turns)
    }

    @Test fun whatASheetReadsGoesBeforeCoversAndWhatIsSentDoesNot() = runBlocking {
        val order = CopyOnWriteArrayList<String>()
        CoverSearchRateLimit.awaitTurn()
        answer(200, "{}")
        // the first one is already waiting out its second
        val covers = List(2) { launch(start = CoroutineStart.UNDISPATCHED) { CoverSearchRateLimit.awaitTurn(); order += "cover" } }
        val sheet = launch(start = CoroutineStart.UNDISPATCHED) { MusicBrainzRatings(http, Login("first")).read(song); order += "sheet" }
        (covers + sheet).joinAll()
        assertEquals(listOf("cover", "sheet", "cover"), order)
        val urgent = mutableListOf<Boolean>()
        musicBrainzTakesIt()
        MusicBrainzRatings(http, Login("first")) { urgent += it }.send(fourStars)
        assertEquals(listOf(false), urgent)
    }

    @Test fun nothingInAnIdBreaksTheXml() = runBlocking {
        musicBrainzTakesIt()
        musicBrainz().send(listOf(PendingRating(RatingKind.SONG, "a\"/><b>&'\u0001", 3)))
        assertEquals(body("""<recording-list><recording id="a&quot;/&gt;&lt;b&gt;&amp;&apos;"><user-rating>60</user-rating></recording></recording-list>"""), next().body.readUtf8())
    }

    @Test fun noStarsRemoveARating() = runBlocking {
        musicBrainzTakesIt()
        assertEquals(SubmitResult.SENT, musicBrainz().send(listOf(PendingRating(RatingKind.ALBUM, ALBUM, 0))))
        assertEquals(body("""<release-group-list><release-group id="$ALBUM"><user-rating>0</user-rating></release-group></release-group-list>"""), next().body.readUtf8())
    }

    @Test fun nothingToSendAsksNobody() = runBlocking {
        assertEquals(SubmitResult.SENT, musicBrainz().send(emptyList()))
        assertEquals(0, server.requestCount)
    }

    @Test fun aRefusedTokenIsReplacedOnce() = runBlocking {
        answer(401); musicBrainzTakesIt()
        val login = Login("first", "second")
        assertEquals(SubmitResult.SENT, musicBrainz(login).send(fourStars))
        val (before, after) = next() to next()
        assertEquals("Bearer first", before.getHeader("Authorization"))
        assertEquals(listOf("Bearer second"), after.headers.values("Authorization"))
        assertEquals(before.body.readUtf8(), after.body.readUtf8())
        assertEquals(listOf("first"), login.turnedAway)
        assertEquals("every request waits for its turn", 2, turns)
    }

    @Test fun aSecondRefusalIsAboutTheLogin() = runBlocking {
        answer(401); answer(401)
        val login = Login("first", "second")
        assertEquals(SubmitResult.UNAUTHORIZED, musicBrainz(login).send(fourStars))
        assertEquals(2, server.requestCount)
        assertEquals(listOf("first"), login.turnedAway)
        answer(401)
        assertEquals("no new token", SubmitResult.UNAUTHORIZED, musicBrainz(Login("first", null)).send(fourStars))
        assertEquals(3, server.requestCount)
    }

    @Test fun signedOutNothingIsSent() = runBlocking {
        assertEquals(SubmitResult.UNAUTHORIZED, musicBrainz(Login(null)).send(fourStars))
        assertEquals(0, server.requestCount)
    }

    @Test fun onlyTheServiceItselfCanRefuseARating() = runBlocking {
        val refused = listOf(400, 413, 415)
        // the last ones are from a filter in between, not from musicbrainz or listenbrainz
        val again = listOf(503, 429, 500, 502, 403, 404, 405, 407, 408, 451)
        for (code in refused + again) {
            val result = if (code in refused) SubmitResult.REJECTED else SubmitResult.RETRY
            // okhttp repeats a 408 by itself
            fun page() = repeat(if (code == 408) 2 else 1) { answer(code, "<html>Blocked by your organisation</html>") }
            page()
            assertEquals("stars $code", result, musicBrainz().send(fourStars))
            page()
            assertEquals("feeling $code", result, listenBrainz.feedback("token", SONG, 1))
        }
    }

    // what a filter or the sign-in of a network puts there instead
    @Test fun anotherPageIsNoReceipt() = runBlocking {
        val sends = listOf<suspend () -> SubmitResult>({ musicBrainz().send(fourStars) }, { listenBrainz.feedback("token", SONG, 1) }, { listenBrainz.listen("token", "Artist", "Song", null, 1_800_000_000) })
        for ((at, send) in sends.withIndex()) {
            for (body in listOf("<html>Sign in to this network</html>", "", "{}", "[]", "\"blocked\"")) {
                answer(200, body)
                assertEquals("$at $body", SubmitResult.RETRY, send())
            }
            for (code in listOf(302, 307, 308)) {
                val before = server.requestCount
                redirect(code, "/login")
                assertEquals("$at $code", SubmitResult.RETRY, send())
                assertEquals("$at $code goes nowhere else", before + 1, server.requestCount)
            }
        }
    }

    @Test fun offlineIsNotAnAnswer() = runBlocking {
        val noRenewal = object : MusicBrainzLogin by Login("first") { override suspend fun token(): String? = throw IOException("offline") }
        assertEquals(SubmitResult.RETRY, musicBrainz(noRenewal).send(fourStars))
        assertNull(musicBrainz(noRenewal).read(song))
        assertEquals(0, server.requestCount)
        server.shutdown()
        assertEquals(SubmitResult.RETRY, musicBrainz().send(fourStars))
        assertNull(musicBrainz().read(song))
        assertNull(musicBrainz(Login(null)).read(song))
        assertEquals(SubmitResult.RETRY, listenBrainz.feedback("token", SONG, 1))
        assertNull(listenBrainz.feedbackOf("somebody", SONG))
    }

    // the shape of the real answers, where both ratings are 0 to 5
    @Test fun readsMyRatingAndEveryonesInOneRequest() = runBlocking {
        answer(200, """{"disambiguation":"","rating":{"value":4.55,"votes-count":90},"user-rating":{"value":4},"id":"$ALBUM","title":"OK Computer"}""")
        assertEquals(RatingReading(4, CommunityRating(4.55f, 90), ALBUM), musicBrainz().read(album))
        val request = next()
        assertEquals("GET /ws/2/release-group/$ALBUM?inc=ratings+user-ratings&fmt=json HTTP/1.1", request.requestLine)
        assertEquals("Bearer first", request.getHeader("Authorization"))
    }

    // musicbrainz sends whoever asks for the old id on to the new one
    @Test fun aMergedSongIsReadUnderItsNewId() = runBlocking {
        redirect(301, "/ws/2/recording/$OTHER?inc=ratings+user-ratings&fmt=json")
        answer(200, """{"id":"$OTHER","rating":{"value":4.4,"votes-count":42},"user-rating":{"value":4}}""")
        assertEquals(RatingReading(4, CommunityRating(4.4f, 42), OTHER), musicBrainz().read(song))
        assertTrue(next().path!!.startsWith("/ws/2/recording/$SONG?"))
        assertEquals("Bearer first", next().getHeader("Authorization"))
    }

    @Test fun anIdInUpperCaseIsNotAnotherSong() = runBlocking {
        answer(200, """{"id":"$SONG","user-rating":{"value":4}}""")
        assertEquals(SONG.uppercase(), musicBrainz().read(song.copy(mbid = SONG.uppercase()))!!.mbid)
    }

    @Test fun notRatedIsNotUnknown() = runBlocking {
        answer(200, """{"rating":{"value":4.4,"votes-count":42},"user-rating":{"value":null},"id":"$SONG"}""")
        assertEquals(RatingReading(0, CommunityRating(4.4f, 42), SONG), musicBrainz().read(song))
        assertTrue(next().path!!.startsWith("/ws/2/recording/$SONG?"))
    }

    // other programs can give any points from 0 to 100, which come back as points * 5 / 100
    @Test fun aFewPointsAreARatingToo() = runBlocking {
        for ((value, stars) in listOf("0.05" to 1, "0.25" to 1, "0.45" to 1, "1.45" to 1, "2.5" to 3, "5" to 5, "0" to 0, "null" to 0)) {
            answer(200, """{"user-rating":{"value":$value}}""")
            assertEquals(value, RatingReading(stars, null, SONG), musicBrainz().read(song))
        }
    }

    @Test fun nobodyRatedItShowsNoAverage() = runBlocking {
        answer(200, """{"rating":{"value":null,"votes-count":0},"user-rating":{"value":null}}""")
        assertEquals(RatingReading(0, null, SONG), musicBrainz().read(song))
        answer(200, """{"rating":{"value":0,"votes-count":0},"user-rating":{"value":5}}""")
        assertEquals(RatingReading(5, null, SONG), musicBrainz().read(song))
    }

    @Test fun withoutALoginTheAverageIsStillThere() = runBlocking {
        answer(200, """{"rating":{"value":4.4,"votes-count":42}}""")
        assertEquals(RatingReading(null, CommunityRating(4.4f, 42), SONG), musicBrainz(Login(null)).read(song))
        val request = next()
        assertEquals("/ws/2/recording/$SONG?inc=ratings&fmt=json", request.path)
        assertNull(request.getHeader("Authorization"))
    }

    @Test fun aRefusedLoginStillLeavesTheAverage() = runBlocking {
        answer(401); answer(401); answer(200, """{"rating":{"value":4.4,"votes-count":42}}""")
        assertEquals(RatingReading(null, CommunityRating(4.4f, 42), SONG), musicBrainz().read(song))
        next(); next()
        assertNull(next().getHeader("Authorization"))
        assertEquals(3, turns)
    }

    @Test fun aBusyServerIsReadAgain() = runBlocking {
        val busy = """{"error":"The MusicBrainz web server is currently busy. Please try again later."}"""
        fun busy(code: Int) = server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "1").setBody(busy))
        busy(503); busy(429); answer(200, """{"rating":{"value":4.4,"votes-count":42},"user-rating":{"value":4}}""")
        assertEquals(RatingReading(4, CommunityRating(4.4f, 42), SONG), musicBrainz().read(song))
        assertEquals("every try waits for its turn", 3, turns)
        repeat(3) { assertEquals("Bearer first", next().getHeader("Authorization")) }

        repeat(3) { busy(503) }
        assertNull("not for ever", musicBrainz().read(song))
        assertEquals(6, server.requestCount)

        busy(503)
        assertEquals("the queue waits for what is sent", SubmitResult.RETRY, musicBrainz().send(fourStars))
        assertEquals(7, server.requestCount)
    }

    @Test fun anAnswerThatIsNoneReadsAsUnknown() = runBlocking {
        for ((code, text) in listOf(404 to "<html>Not Found</html>", 404 to "", 403 to """{"error":"Forbidden"}""", 200 to "<html>Sign in to the hotel network</html>", 200 to "")) {
            answer(code, text)
            assertNull("$code $text", musicBrainz().read(song))
        }
    }

    @Test fun whatMusicBrainzNoLongerHasIsNotRated() = runBlocking {
        answer(404, """{"error":"Not Found","help":"For usage, please see: https://musicbrainz.org/development/mmd"}""")
        assertEquals(RatingReading(0, null, SONG), musicBrainz().read(song))
    }

    @Test fun aValueThatIsNoNumberReadsAsUnknown() = runBlocking {
        for (value in listOf("\"n/a\"", "\"\"", "NaN", "{}")) {
            answer(200, """{"rating":{"value":4.4,"votes-count":42},"user-rating":{"value":$value}}""")
            assertNull(value, musicBrainz().read(song))
        }
        for (value in listOf("NaN", "Infinity", "-1", "88")) {
            answer(200, """{"rating":{"value":$value,"votes-count":42},"user-rating":{"value":4}}""")
            assertEquals(value, RatingReading(4, null, SONG), musicBrainz().read(song))
        }
    }

    @Test fun whoStopsWaitingGetsNoAnswer() = runBlocking {
        val waiting = MusicBrainzRatings(http, Login("first")) { awaitCancellation() }
        val sending = async(start = CoroutineStart.UNDISPATCHED) { waiting.send(fourStars) }
        val reading = async(start = CoroutineStart.UNDISPATCHED) { waiting.read(song) }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val feeling = async(Dispatchers.IO) { listenBrainz.feedbackOf("somebody", SONG) }
        next()
        answer(503)
        val patient = async(Dispatchers.IO) { MusicBrainzRatings(http, Login("first"), listOf(60_000)) {}.read(song) }
        next()
        for (job in listOf(sending, reading, feeling, patient)) {
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
    }

    @Test fun aRecordingNeverHoldsTheToken() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val recorder = DiagnosticRecorder(File(tmp.root, "d"), scope)
        recorder.start(DiagnosticArea.entries.toSet(), true)
        repeat(2) { answer(401) }
        answer(200, """{"status":"ok"}"""); answer(503)
        val login = Login("hush-one", "hush-two")
        musicBrainz(login).send(fourStars)
        listenBrainz.feedback("hush-three", SONG, 1)
        listenBrainz.feedbackOf("shy-person", SONG)
        recorder.stop()
        val text = recorder.state.value.counts.recent.joinToString("\n")
        val files = File(tmp.root, "d").walk().filter { it.isFile }.joinToString("\n") { it.readText() }
        scope.cancel()
        assertTrue(text, "POST" in text)
        for (left in listOf("hush", "Bearer", "Authorization", "shy-person", SONG)) assertFalse("$left in $text", left in text || left in files)
    }

    @Test fun loveAndHateGoToListenBrainz() = runBlocking {
        for (score in listOf(1, -1, 0)) {
            answer(200, """{"status":"ok"}""")
            assertEquals(SubmitResult.SENT, listenBrainz.feedback("token", SONG, score))
            val request = next()
            assertEquals("POST /1/feedback/recording-feedback HTTP/1.1", request.requestLine)
            assertEquals("Token token", request.getHeader("Authorization"))
            assertEquals("""{"recording_mbid":"$SONG","score":$score}""", request.body.readUtf8())
        }
        assertEquals(setOf("https://api.listenbrainz.org"), asked.toSet())
        val answers = listOf(401, 400, 429, 503).map { answer(it, "{}"); listenBrainz.feedback("token", SONG, 1) }
        assertEquals(listOf(SubmitResult.UNAUTHORIZED, SubmitResult.REJECTED, SubmitResult.RETRY, SubmitResult.RETRY), answers)
    }

    @Test fun readsLoveAndHate() = runBlocking {
        fun list(vararg items: String) = """{"feedback":[${items.joinToString()}]}"""
        fun item(mbid: String, score: Int) = """{"created":1,"recording_mbid":"$mbid","recording_msid":null,"score":$score,"user_id":"a b"}"""
        answer(200, list(item(OTHER, 1), item(SONG, -1)))
        assertEquals(-1, listenBrainz.feedbackOf("a b/c", SONG.uppercase()))
        assertEquals("GET /1/feedback/user/a%20b%2Fc/get-feedback-for-recordings?recording_mbids=$SONG HTTP/1.1", next().requestLine)
        for ((body, expected) in listOf(list(item(SONG, 1)) to 1, list(item(SONG, 0)) to 0, list() to 0, "{}" to null, "<html>" to null)) {
            answer(200, body)
            assertEquals(body, expected, listenBrainz.feedbackOf("somebody", SONG))
        }
        for (code in listOf(404, 503)) {
            answer(code, "{}")
            assertNull("code $code", listenBrainz.feedbackOf("somebody", SONG))
        }
    }

    private companion object {
        const val SONG = "b1a9c0e9-d987-4042-ae91-78d6a3267d69"
        const val OTHER = "c410a773-c6eb-4bc0-9df8-042fe6645c63"
        const val ALBUM = "b1392450-e666-3926-a536-22c65f834433"
    }
}
