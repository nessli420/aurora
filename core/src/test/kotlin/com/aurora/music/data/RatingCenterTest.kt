package com.aurora.music.data

import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MusicBrainzRatings
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class RatingCenterTest {
    @get:Rule val tmp = TemporaryFolder()

    // both services: tokens are "person-number", and everybody has their own ratings
    private val stars = ConcurrentHashMap<String, Int>()
    private val feelings = ConcurrentHashMap<String, Int>()
    private val average = ConcurrentHashMap<String, CommunityRating>()
    private val refusedTokens = ConcurrentHashMap.newKeySet<String>()
    // what arrived, such as "alice song=4 album=0"
    private val sent = CopyOnWriteArrayList<String>()
    @Volatile private var online = true
    @Volatile private var busy = false
    // addresses with this in them don't answer
    @Volatile private var silent: String? = null
    @Volatile private var held: Held? = null

    // songs that neither service knows
    private val unknown = ConcurrentHashMap.newKeySet<String>()
    // new ids by the old ones, which only musicbrainz follows
    private val merged = ConcurrentHashMap<String, String>()

    // keeps the answers of both services on their way until it is let go
    private class Held(val part: String) {
        val answered = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
    }

    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
    }
    private val http = AuroraHttp.base.newBuilder().addInterceptor { chain ->
        if (!online) throw IOException("offline")
        val request = chain.request()
        val answer = chain.proceed(request.newBuilder().url(server.url("/").newBuilder().encodedPath(request.url.encodedPath).encodedQuery(request.url.encodedQuery).build()).build())
        held?.takeIf { it.part in request.url.toString() }?.let { it.answered.complete(Unit); runBlocking { it.go.await() } }
        answer
    }.build()

    @Before fun start() = server.start()
    @After fun stop() { held?.go?.complete(Unit); server.shutdown() }

    private fun answer(request: RecordedRequest): MockResponse {
        val token = request.getHeader("Authorization")?.substringAfter(' ')
        val person = token?.substringBefore('-')
        val path = request.requestUrl!!.pathSegments
        fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
        return when {
            busy || silent?.let { it in request.path!! } == true -> MockResponse().setResponseCode(503)
            token != null && token in refusedTokens -> MockResponse().setResponseCode(401)
            path.last() == "rating" -> {
                val given = RATED.findAll(request.body.readUtf8()).associate { it.groupValues[1] to it.groupValues[2].toInt() / 20 }
                if (given.keys.any { it in unknown }) return MockResponse().setResponseCode(400)
                given.forEach { (mbid, value) -> stars["$person ${merged[mbid] ?: mbid}"] = value }
                sent += "$person " + given.entries.joinToString(" ") { "${it.key}=${it.value}" }
                MockResponse().setBody("<metadata><message><text>OK</text></message></metadata>")
            }
            path.last() == "recording-feedback" -> {
                val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
                if (body["recording_mbid"].asString in unknown) return MockResponse().setResponseCode(400)
                feelings["$person ${body["recording_mbid"].asString}"] = body["score"].asInt
                sent += "$person ${body["recording_mbid"].asString}:${body["score"].asInt}"
                json("""{"status":"ok"}""")
            }
            path.last() == "get-feedback-for-recordings" -> {
                val mbid = request.requestUrl!!.queryParameter("recording_mbids")
                json("""{"feedback":[{"recording_mbid":"$mbid","score":${feelings["${path[3]} $mbid"] ?: 0}}]}""")
            }
            path.last() in unknown -> json("""{"error":"Not Found"}""").setResponseCode(404)
            else -> {
                val mbid = merged[path.last()] ?: path.last()
                val all = average[mbid]
                val mine = if (person == null) "" else ""","user-rating":{"value":${stars["$person $mbid"]}}"""
                json("""{"id":"$mbid","rating":{"value":${all?.average},"votes-count":${all?.votes ?: 0}}$mine}""")
            }
        }
    }

    private class Login(name: String?) : MusicBrainzLogin {
        override val name = MutableStateFlow(name)
        override val refused = MutableStateFlow(false)
        @Volatile var token: String? = name?.let { "$it-1" }
        // comes with the next token, as from metabrainz
        @Volatile var lateName: String? = null
        fun signIn(name: String, token: String = "$name-1") { this.token = token; this.name.value = name; refused.value = false }
        override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit) = error("not here")
        override suspend fun signOut() { token = null; refused.value = false; name.value = null }
        override suspend fun token(): String? { lateName?.let { name.value = it; lateName = null }; return token }
        override suspend fun tokenRefused(token: String) { this.token = null; refused.value = true }
    }

    private val song = RatingTarget(RatingKind.SONG, "song", "Song", "Artist", "Album", 1999, 200)
    private val other = RatingTarget(RatingKind.SONG, "other", "Other", "Artist")
    private val album = RatingTarget(RatingKind.ALBUM, "album", "Album", "Artist")
    private val subject = RatingSubject(RatingKind.SONG, "Song", "Artist", "Album", 200)

    private var login: MusicBrainzLogin = Login("alice")
    private val fake get() = login as Login
    private var listener: Flow<ListenBrainzAccount> = MutableStateFlow(ListenBrainzAccount())
    private val listens get() = listener as MutableStateFlow<ListenBrainzAccount>
    private fun listener(name: String, token: String = "$name-1") = ListenBrainzAccount(token, name)
    private val lookups = CopyOnWriteArrayList<RatingSubject>()
    private var lookUp: suspend (RatingSubject) -> RatingMatch = { RatingMatch.Found(song) }
    private var serverIds: suspend (RatingSubject) -> RatingSubject = { it }
    // all on one server, or on the one before the slash
    private var serverOf: (String) -> String? = { it.substringBefore('/', "") }
    private val files = Files()
    private val sendStars = MutableStateFlow(true)
    @Volatile private var tries = 0

    private class Files : LocalCatalog by NoDeviceFiles {
        override var songs = emptyList<Song>()
        override var albums = emptyList<Album>()
        override var isLoaded = true
        override fun song(id: String) = songs.firstOrNull { it.id == id }
        // what is there now, by number and title
        fun are(vararg now: Pair<String, String>) {
            songs = now.map { (id, title) -> Song(id, title, "Artist", "Album", "", 200) }
            albums = now.map { (id, title) -> Album(id, title, "Artist", "", 1999, 1) }
        }
    }

    // one start of the app
    private class Run(val center: RatingCenter, private val job: Job) : SongRatings by center {
        suspend fun kill() { job.cancelAndJoin(); center.flushNow() }
    }

    private fun TestScope.open(dir: File = tmp.root): Run {
        val job = SupervisorJob(backgroundScope.coroutineContext.job)
        return Run(RatingCenter(dir, CoroutineScope(backgroundScope.coroutineContext + job), login, listener, { lookups += it; lookUp(it) },
            { kind, text -> if (online) listOf(song.copy(kind = kind, title = text)) else null }, { MusicBrainzRatings(http, it) { tries++ } }, ListenBrainzClient(http), sendStars, serverIds = { serverIds(it) }, serverOf = { serverOf(it) }, device = files), job)
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest(timeout = 5.minutes, testBody = body)

    // all at once, or an answer that arrives meanwhile is in it too
    private suspend fun SongRatings.now(target: RatingTarget = song) = withContext(Dispatchers.Unconfined) { state(target).first() }
    private suspend fun SongRatings.until(target: RatingTarget = song, check: (RatingState) -> Boolean) = state(target).first(check)
    private suspend fun SongRatings.untilSent(target: RatingTarget = song) = until(target) { !it.starsWaiting && !it.feelingWaiting }

    // finding

    @Test fun aFoundMatchIsSavedAndNobodyIsAskedAgain() = test {
        val ratings = open()
        assertNull(ratings.known(subject))
        assertTrue(lookups.isEmpty())
        assertEquals(RatingMatch.Found(song), ratings.find(subject))
        assertEquals(song, ratings.known(subject))
        ratings.kill()
        val again = open()
        assertEquals(song, again.known(subject))
        assertEquals(RatingMatch.Found(song), again.find(subject.copy(videoId = "from another source")))
        assertEquals(listOf(subject), lookups)
    }

    @Test fun anUncertainAnswerCountsUntilTheNextStart() = test {
        val ratings = open()
        val titles = listOf(RatingMatch.Missing, RatingMatch.Unclear(listOf(song, other))).mapIndexed { i, match -> subject.copy(title = "Song $i") to match }
        for ((which, match) in titles) {
            lookUp = { RatingMatch.Unreachable }
            assertEquals(RatingMatch.Unreachable, ratings.find(which))
            lookUp = { match }
            repeat(3) { assertEquals(match, ratings.find(which)) }
            assertNull(ratings.known(which))
        }
        assertEquals("nothing that couldn't be reached is remembered, and the rest is asked once", 4, lookups.size)
        // the id of another source can tell more
        lookUp = { RatingMatch.Found(song) }
        assertEquals(RatingMatch.Found(song), ratings.find(titles[0].first.copy(mbid = "1")))
        ratings.choose(titles[1].first, other)
        assertEquals(RatingMatch.Found(other), ratings.find(titles[1].first))
        ratings.kill()
        lookUp = { RatingMatch.Missing }
        assertEquals(RatingMatch.Missing, open().find(subject.copy(title = "Song 2")))
        assertEquals(6, lookups.size)
    }

    @Test fun noneOfTheseIsRememberedUntilOneIsPicked() = test {
        lookUp = { RatingMatch.Unclear(listOf(song, other)) }
        val ratings = open()
        ratings.find(subject)
        ratings.chooseNone(subject)
        assertEquals(RatingMatch.Missing, ratings.find(subject))
        ratings.kill()
        val again = open()
        assertNull(again.known(subject))
        assertTrue(again.isMissing(subject))
        assertEquals(RatingMatch.Missing, again.find(subject))
        assertEquals(1, lookups.size)
        again.choose(subject, other)
        assertEquals(other, again.known(subject))
        assertFalse(again.isMissing(subject))
        assertEquals(RatingMatch.Found(other), again.find(subject))
    }

    @Test fun noneOfTheseGoesIntoABackupLikeAMatch() = test {
        val old = open(tmp.newFolder())
        old.chooseNone(subject)
        val here = open()
        here.center.saved.restoreBackup(old.center.saved.exportBackup(null)!!)
        assertEquals(RatingMatch.Missing, here.find(subject))
        assertNull(here.known(subject))
        assertTrue(lookups.isEmpty())
        here.choose(subject, song)
        assertEquals(RatingMatch.Found(song), here.find(subject))
    }

    private val guest = subject.copy(title = "Song (feat. Ann Lee)")

    @Test fun aMatchIsNotUsedForAnotherVersion() = test {
        val versions = listOf(subject to guest, subject to subject.copy(artist = "Artist feat. Ann Lee"), guest to guest.copy(title = "Song [ft. Bob Ray]")) +
            listOf("バード" to "ハート", "तेरा" to "तेरी", "เสื้อ" to "เสือ").flatMap { (one, two) -> listOf(one to two, "Artist - $one" to "Artist - $two", "$one $two" to "$two $one", "Song ($one)" to "Song ($two)") }.flatMap { (one, two) -> RatingKind.entries.map { RatingSubject(it, one, "Artist") to RatingSubject(it, two, "Artist") } }
        for ((one, two) in versions) {
            assertEquals("the shared key can't tell them apart", one.key, two.key)
            val dir = tmp.newFolder()
            val ratings = open(dir)
            ratings.choose(one, song)
            assertNull("$two", ratings.known(two))
            ratings.choose(two, other)
            ratings.kill()
            assertEquals("$one", listOf(song, other), open(dir).let { again -> listOf(one, two).map { again.known(it) } })
        }
    }

    @Test fun theSameVersionSharesItsMatchHoweverItIsWritten() = test {
        val ratings = open()
        ratings.choose(guest, song)
        for (same in listOf(subject.copy(artist = "Artist feat. Ann Lee"), subject.copy(artist = "Artist & Ann Lee"), guest.copy(title = "Song ft. Ann Lee", artist = "The Artist, Ann Lee"), guest.copy(videoId = "1")))
            assertEquals("$same", song, ratings.known(same))
        // a guest on one song says nothing about the album
        ratings.choose(RatingSubject(RatingKind.ALBUM, "Album", "Artist feat. Ann Lee"), album)
        assertEquals(album, ratings.known(RatingSubject(RatingKind.ALBUM, "Album", "Artist")))
    }

    // an album only known from a song by the same artist

    private val page = RatingSubject(RatingKind.ALBUM, "Album", "Artist")
    private val ofSong = page.copy(ofSong = true)
    private val soundtrack = RatingTarget(RatingKind.ALBUM, "soundtrack", "Album", "Various Artists")
    private val second = album.copy(mbid = "second")

    @Test fun theAlbumOfASongIsKnownOnItsPageToo() = test {
        lookUp = { RatingMatch.Found(album) }
        val ratings = open()
        ratings.find(ofSong)
        assertEquals(listOf(album, album), listOf(page, ofSong).map { ratings.known(it) })
        // one was wrong, and so was the other
        ratings.choose(ofSong, second)
        assertEquals(listOf(second, second), listOf(page, ofSong).map { ratings.known(it) })
        ratings.choose(page, album)
        assertEquals(listOf(album, album), listOf(page, ofSong).map { ratings.known(it) })
    }

    @Test fun aSongAsksForItsAlbumAlthoughThePageHasOne() = test {
        lookUp = { if (it.ofSong) RatingMatch.Unclear(listOf(album, soundtrack)) else RatingMatch.Found(album) }
        val ratings = open()
        ratings.find(page)
        assertNull(ratings.known(ofSong))
        assertTrue(ratings.find(ofSong) is RatingMatch.Unclear)
        for (pick in listOf(soundtrack, null)) {
            if (pick == null) ratings.chooseNone(ofSong) else ratings.choose(ofSong, pick)
            assertEquals("the page keeps its own", listOf(album, pick), listOf(page, ofSong).map { ratings.known(it) })
        }
        ratings.choose(ofSong, second)
        ratings.kill()
        assertEquals("one by the artist of the page is what was only found for it", listOf(second, second), open().let { again -> listOf(page, ofSong).map { again.known(it) } })
    }

    @Test fun aSoundtrackPickedForASongIsNotTheAlbumOfItsArtist() = test {
        lookUp = { RatingMatch.Unclear(listOf(album, soundtrack)) }
        val ratings = open()
        ratings.choose(ofSong, soundtrack)
        assertEquals(listOf(null, soundtrack), listOf(page, ofSong).map { ratings.known(it) })
        // unless that is who the song is by
        ratings.choose(ofSong.copy(artist = "Various Artists"), soundtrack)
        assertEquals(soundtrack, ratings.known(page.copy(artist = "Various Artists")))
    }

    @Test fun theVersionsToPickFromAreTheSameAfterOneWasPicked() = test {
        lookUp = { RatingMatch.Unclear(listOf(song, other)) }
        val first = open()
        first.find(subject)
        first.choose(subject, other)
        assertEquals(listOf(song, other), first.versions(subject))
        assertEquals(other, first.known(subject))
        assertEquals("they are still there", 1, lookups.size)
        first.kill()

        val second = open()
        repeat(2) { assertEquals(listOf(song, other), second.versions(subject)) }
        assertEquals("asked for once after a new start", 2, lookups.size)
        assertEquals("what was picked stays", other, second.known(subject))
        lookUp = { RatingMatch.Unreachable }
        assertNull(second.versions(subject.copy(title = "Other")))
        lookUp = { RatingMatch.Found(song) }
        assertEquals("sure at once", emptyList<RatingTarget>(), second.versions(subject.copy(title = "Other")))
        second.kill()
    }

    private fun SongRatings.on(album: RatingSubject) = known(album)?.mbid

    @Test fun anAlbumOfASongIsKnownOnThePageOfWhoeverMadeIt() = test {
        val ratings = open()
        lookUp = { RatingMatch.Unclear(listOf(soundtrack)) }
        ratings.find(ofSong)
        ratings.choose(ofSong, soundtrack)
        assertEquals(listOf("soundtrack", null, null), listOf("Various Artists", "Artist", "Somebody").map { ratings.on(page.copy(artist = it)) })
        // one was wrong, and so was the other
        ratings.choose(ofSong, soundtrack.copy(mbid = "another"))
        assertEquals("another", ratings.on(page.copy(artist = "Various Artists")))
        // the second of two finds the album of both
        val both = page.copy(title = "Duets", artist = "First & Second")
        lookUp = { RatingMatch.Found(album.copy(mbid = "both", title = "Duets", artist = "First & Second")) }
        ratings.find(both.copy(artist = "Second", ofSong = true))
        assertEquals("both", ratings.on(both))
        ratings.kill()
        assertEquals(listOf("another", "both"), open().let { again -> listOf(page.copy(artist = "Various Artists"), both).map { again.on(it) } })
    }

    @Test fun aPageWithAMatchOfItsOwnKeepsIt() = test {
        val ratings = open()
        val various = page.copy(artist = "Various Artists")
        ratings.choose(various, second)
        ratings.choose(ofSong, soundtrack)
        assertEquals(listOf("second", "soundtrack"), listOf(various, ofSong).map { ratings.on(it) })
        ratings.chooseNone(various)
        ratings.choose(ofSong, soundtrack.copy(mbid = "another"))
        assertTrue(ratings.isMissing(various))
    }

    @Test fun greatestHitsOfOneArtistNeverHaveTheStarsOfAnothers() = test {
        val ratings = open()
        val (tides, foxgloves) = listOf("The Tides", "The Foxgloves").map { page.copy(title = "Greatest Hits", artist = it) }
        fun hits(of: RatingSubject) = RatingTarget(RatingKind.ALBUM, "hits of ${of.artist}", "Greatest Hits", of.artist)
        fun pages() = listOf(tides, foxgloves).map { ratings.on(it) }
        lookUp = { RatingMatch.Found(hits(it)) }
        ratings.find(tides.copy(ofSong = true))
        ratings.rate(hits(tides), 5)
        assertEquals(listOf("hits of The Tides", null), pages())
        // picked for a song by the others, also when it was a slip
        ratings.choose(foxgloves.copy(ofSong = true), hits(tides))
        assertEquals(listOf("hits of The Tides", null), pages())
        ratings.choose(foxgloves.copy(ofSong = true), hits(foxgloves))
        assertEquals(listOf("hits of The Tides", "hits of The Foxgloves"), pages())
        assertEquals(listOf(5, 0), listOf(tides, foxgloves).map { ratings.now(ratings.known(it)!!).stars })
    }

    @Test fun anAlbumOfTwoArtistsIsNotTheOneThatEachHasOfThatName() = test {
        val ratings = open()
        val pages = listOf("Ella Fitzgerald & Louis Armstrong", "Ella Fitzgerald", "Louis Armstrong").map { page.copy(title = "The Best Of", artist = it) }
        val both = album.copy(mbid = "both", title = "The Best Of", artist = pages[0].artist)
        lookUp = { RatingMatch.Found(both) }
        // a song of the second one, of the first one, and the page itself
        for (from in listOf(pages[2].copy(ofSong = true), pages[1].copy(ofSong = true), pages[0])) {
            ratings.find(from)
            assertEquals("$from", listOf("both", null, null), pages.map { ratings.on(it) })
        }
        ratings.choose(pages[2].copy(ofSong = true), both.copy(mbid = "another"))
        assertEquals(listOf("another", null, null), pages.map { ratings.on(it) })
    }

    @Test fun anArtistInAnotherScriptIsStillTheOneOfTheSong() = test {
        val ratings = open()
        val script = album.copy(artist = "\u041a\u0438\u043d\u043e")
        lookUp = { RatingMatch.Unclear(listOf(script, second)) }
        ratings.find(ofSong)
        ratings.choose(ofSong, script)
        assertEquals(listOf("album", "album"), listOf(page, page.copy(artist = script.artist)).map { ratings.on(it) })
    }

    // servers know the release group of an album or one release of it, and songs and long lists neither

    @Test fun aPageWithAnIdKnowsWhatWasFoundWithoutOne() = test {
        lookUp = { RatingMatch.Found(album.copy(releases = setOf("release"))) }
        val ratings = open()
        ratings.find(ofSong)
        assertEquals("album", ratings.on(page.copy(partId = "release")))
        assertNull("another one of that name", ratings.on(page.copy(partId = "other")))
        assertEquals("the same release group whoever it is filed under", "album", ratings.on(page.copy(artist = "Somebody", mbid = "ALBUM")))
        assertNull("another one of that name", ratings.on(page.copy(mbid = "other")))
        assertEquals(1, lookups.size)
    }

    @Test fun albumsOfOneNameAreToldApartByTheirReleases() = test {
        val (blue, green) = listOf("Blue", "green").map { page.copy(partId = it) }
        lookUp = { RatingMatch.Found(album.copy(mbid = "group of ${it.partId.lowercase()}")) }
        val ratings = open()
        ratings.find(blue)
        assertNull(ratings.on(green))
        ratings.find(green)
        ratings.kill()
        val again = open()
        assertEquals("its name can be either", listOf("group of blue", "group of green", null), listOf(blue, green, page).map { again.on(it) })
        again.choose(page, second)
        assertEquals(listOf("group of blue", "group of green", "second"), listOf(blue, green, page).map { again.on(it) })
    }

    // the page names the release its server has, and a song or a long list only the album on that server

    @Test fun albumsOfOneNameAreToldApartHoweverTheFirstOneWasFound() = test {
        val (blue, green) = listOf("blue", "green").map { page.copy(partId = it, itemId = "$it on the server") }
        fun group(of: String) = album.copy(mbid = "group of $of", releases = setOf(of, "$of again"))
        lookUp = { if (it.partId.isEmpty()) RatingMatch.Unclear(listOf(group("blue"), group("green"))) else RatingMatch.Found(group(it.partId)) }
        val ratings = open()
        val songs = listOf(blue, green).map { it.copy(partId = "", ofSong = true) }
        ratings.find(songs[0])
        ratings.choose(songs[0], group("blue"))
        assertEquals(listOf("group of blue", null, "group of blue", null), (listOf(blue, green) + songs).map { ratings.on(it) })
        assertEquals(RatingMatch.Found(group("green")), ratings.find(green))
        assertEquals("a song of it knows what its page has", listOf("group of blue", "group of green", "group of blue", "group of green"), (listOf(blue, green) + songs).map { ratings.on(it) })
        // a wrong one is put right for that album alone
        ratings.choose(songs[1], second)
        ratings.kill()
        assertEquals(listOf("group of blue", "second", "group of blue", "second"), open().let { again -> (listOf(blue, green) + songs).map { again.on(it) } })
    }

    @Test fun anotherReleaseOfAnAlbumIsStillThatAlbum() = test {
        lookUp = { RatingMatch.Found(album.copy(releases = setOf("cd", "vinyl"))) }
        val ratings = open()
        ratings.find(page.copy(partId = "cd", itemId = "1"))
        val others = listOf(page.copy(partId = "Vinyl", itemId = "2"), page.copy(artist = "Somebody", partId = "vinyl"), page.copy(mbid = "merged", partId = "vinyl"))
        assertEquals(List(3) { "album" }, others.map { ratings.on(it) })
        assertNull(ratings.on(page.copy(partId = "somebody else's", itemId = "2")))
        ratings.kill()
        assertEquals(List(3) { "album" }, open().let { again -> others.map { again.on(it) } })
        assertEquals(1, lookups.size)
    }

    @Test fun whatWasPickedInAListWithoutIdsCountsOnThePageThatHasThem() = test {
        val pages = listOf(page.copy(mbid = "group", partId = "release", itemId = "7"), subject.copy(partId = "track", itemId = "8"), subject.copy(title = "Other", mbid = "recording", itemId = "9"))
        val listed = pages.map { it.copy(mbid = "", partId = "") }
        lookUp = { RatingMatch.Unreachable }
        val ratings = open()
        listed.forEach { ratings.choose(it, if (it.kind == RatingKind.ALBUM) second else other) }
        assertEquals(listOf("second", "other", "other"), pages.map { ratings.on(it) })
        assertEquals("also in a library with several accounts", listOf("second", "other", "other"), pages.map { ratings.on(it.copy(itemId = "0\u0001${it.itemId}")) })
        assertEquals("another one of that name", listOf(null, null, null), pages.map { ratings.on(it.copy(itemId = "elsewhere")) })
        // and the other way round
        ratings.choose(pages[1], song)
        assertEquals("song", ratings.on(listed[1]))
    }

    @Test fun aSongOfAnAlbumByManyIsKnownOnThePageWhateverItsReleaseIs() = test {
        val various = page.copy(artist = "Various Artists", partId = "release", itemId = "7")
        val song = ofSong.copy(itemId = "7")
        val ratings = open()
        ratings.choose(song, soundtrack)
        assertEquals(listOf("soundtrack", null), listOf(various, various.copy(itemId = "8")).map { ratings.on(it) })
        ratings.choose(various, second)
        ratings.choose(song, soundtrack.copy(mbid = "another"))
        assertEquals("it is the same album", "another", ratings.on(various))
    }

    @Test fun songsWithTheSameNamesAreToldApartByTheirIds() = test {
        val (first, second) = listOf("A", "b").map { subject.copy(title = "[untitled]", mbid = it) }
        lookUp = { RatingMatch.Found(song.copy(mbid = it.mbid.lowercase())) }
        val ratings = open()
        assertEquals(RatingMatch.Found(song.copy(mbid = "a")), ratings.find(first))
        assertNull(ratings.known(second))
        assertEquals(RatingMatch.Found(song.copy(mbid = "b")), ratings.find(second))
        assertEquals("a", ratings.known(first.copy(mbid = "a"))!!.mbid)
        assertNull("a source without ids can't tell which of them it has", ratings.known(first.copy(mbid = "")))
        assertEquals(2, lookups.size)
        ratings.choose(second, other)
        ratings.kill()
        assertEquals(listOf("a", "other", null), listOf(first, second, first.copy(mbid = "")).map { open().known(it)?.mbid })
    }

    @Test fun aPickDoesNotReachAnotherSongThatHadNone() = test {
        val (first, second) = listOf("a", "b").map { subject.copy(mbid = it) }
        val ratings = open()
        ratings.chooseNone(first); ratings.chooseNone(second)
        ratings.choose(first, song)
        assertEquals(listOf(song, null), listOf(first, second).map { ratings.known(it) })
        assertEquals(RatingMatch.Missing, ratings.find(second))
    }

    @Test fun aPickWithoutAnIdAlsoCountsWhereTheSongHasOne() = test {
        val ratings = open()
        val server = subject.copy(mbid = "1")
        ratings.find(server)
        assertEquals(song, ratings.known(subject))
        ratings.choose(subject, other)
        assertEquals(other, ratings.known(server))
    }

    // lists that leave the ids out, or a library without tags: only the item on the server tells two of one name apart

    private fun SongRatings.says(what: RatingSubject) = if (isMissing(what)) "none" else known(what)?.mbid
    private fun group(of: String) = album.copy(mbid = "group of $of", releases = setOf("$of release"))
    private val listed = page.copy(itemId = "7")
    private val tagged = listed.copy(partId = "release")

    @Test fun twoAlbumsOfOneNameOnAServerEachHaveTheirOwn() = test {
        lookUp = { RatingMatch.Unclear(listOf(group("blue"), group("green"))) }
        val (blue, green) = listOf("1", "2").map { page.copy(itemId = it) }
        val ratings = open(); runCurrent()
        ratings.chooseNone(blue)
        assertNull(ratings.says(green))
        ratings.find(blue); ratings.choose(blue, group("blue")); ratings.rate(group("blue"), 5)
        assertNull("the other one is asked about", ratings.says(green))
        assertTrue(ratings.find(green) is RatingMatch.Unclear)
        for (pick in listOf("green", "another")) {
            ratings.choose(green, group(pick))
            assertEquals(listOf("group of blue", "group of $pick"), listOf(blue, green).map { ratings.says(it) })
        }
        assertEquals(5, ratings.now(ratings.known(blue)!!).stars)
    }

    @Test fun twoSongsOfOneNameInAListAreLookedUpEachForItself() = test {
        val (first, second) = listOf("1", "2").map { subject.copy(title = "Interlude", itemId = it) }
        lookUp = { RatingMatch.Found(song.copy(mbid = "recording ${it.itemId}")) }
        val ratings = open()
        ratings.find(first)
        assertEquals(RatingMatch.Found(song.copy(mbid = "recording 2")), ratings.find(second))
        assertEquals(listOf("recording 1", "recording 2"), listOf(first, second).map { ratings.says(it) })
    }

    // a single and the album it is from, of which a song or a list only gives the name
    @Test fun theIdOfAPageBeatsWhatWasOnlyFoundByItsName() = test {
        fun listed(mbid: String) = RatingCandidate(RatingKind.ALBUM, mbid, "Lover", "Artist", listOf("Artist"), listOf("Lover"), setOf("$mbid release"), types = setOf(mbid), releases = listOf(CandidateRelease("Lover", setOf(mbid))))
        val groups = listOf(listed("album"), listed("single"))
        lookUp = { s -> groups.firstOrNull { s.partId in it.partIds }?.let { RatingMatch.Found(it.target()) } ?: rankRatings(s, groups) }
        val single = page.copy(title = "Lover", partId = "single release", itemId = "7")
        for (first in listOf(single.copy(partId = "", ofSong = true), single.copy(partId = ""), single)) {
            val ratings = open(tmp.newFolder())
            ratings.find(first); ratings.find(single)
            assertEquals("$first", listOf("single", "single"), listOf(first, single).map { ratings.says(it) })
        }
    }

    @Test fun anAlbumByManyIsOneAlbumOnItsPageAndForAllItsSongs() = test {
        val various = tagged.copy(artist = "Various Artists")
        val (one, two) = listOf("One", "Two").map { listed.copy(artist = it, ofSong = true) }
        lookUp = { RatingMatch.Unclear(listOf(soundtrack, second)) }
        val ratings = open()
        ratings.find(one); ratings.choose(one, soundtrack)
        ratings.find(two)
        assertEquals("nobody is asked again", 1, lookups.size)
        assertEquals(List(3) { "soundtrack" }, listOf(one, two, various).map { ratings.says(it) })
        ratings.choose(various, soundtrack.copy(mbid = "right"))
        assertEquals(List(3) { "right" }, listOf(one, two, various).map { ratings.says(it) })
    }

    // sources without ids, and a guest whose own album has the name of the one he is on
    @Test fun whatWasFoundForAGuestIsNotTheAlbumHeIsOn() = test {
        fun of(artist: String) = RatingCandidate(RatingKind.ALBUM, "of the $artist", "Duets", artist, listOf(artist), listOf("Duets"), setOf("$artist release"), types = setOf("album"), releases = listOf(CandidateRelease("Duets", setOf("album"))))
        lookUp = { s -> rankRatings(s, listOf(of("Host"), of("Guest")).filter { it.artist == s.artist }) }
        val onPage = listed.copy(title = "Duets", artist = "Host")
        val (guest, another) = listOf("Guest", "Somebody").map { onPage.copy(artist = it, ofSong = true) }
        val dir = tmp.newFolder()
        var ratings = open(dir)
        ratings.find(guest)
        assertEquals(listOf("of the Guest", null, null), listOf(guest, onPage, another).map { ratings.says(it) })
        assertEquals("nor when nothing else is found", RatingMatch.Missing, ratings.find(another))
        ratings.find(onPage)
        ratings.kill(); ratings = open(dir)
        assertEquals("the page knows whose it is", List(3) { "of the Host" }, listOf(guest, onPage, another).map { ratings.says(it) })
        // a pick is no guess
        ratings.choose(guest, second)
        assertEquals(List(3) { "second" }, listOf(guest, onPage, another).map { ratings.says(it) })
    }

    @Test fun whatIsSaidAboutTheAlbumOfASongCountsOnItsPageAndInLists() = test {
        lookUp = { RatingMatch.Found(album) }
        val ofIt = listed.copy(ofSong = true)
        val ratings = open()
        ratings.find(tagged)
        ratings.chooseNone(ofIt)
        assertEquals(List(3) { "none" }, listOf(ofIt, listed, tagged).map { ratings.says(it) })
        ratings.choose(ofIt, soundtrack)
        assertEquals(List(3) { "soundtrack" }, listOf(ofIt, listed, tagged).map { ratings.says(it) })
        ratings.chooseNone(tagged)
        ratings.choose(listed, album)
        ratings.kill()
        assertEquals("also after none on the page", List(3) { "album" }, open().let { again -> listOf(ofIt, listed, tagged).map { again.says(it) } })
    }

    @Test fun anOlderBackupLeavesWhatWasPickedSinceAlone() = test {
        lookUp = { RatingMatch.Found(album) }
        val old = open(tmp.newFolder())
        old.find(tagged)
        val backup = old.center.saved.exportBackup(null)!!
        for (rated in listOf(true, false)) {
            val here = open(tmp.newFolder()); runCurrent()
            here.choose(listed, second)
            if (rated) here.rate(second, 5)
            here.center.saved.restoreBackup(backup)
            assertEquals(listOf("second", "second"), listOf(listed, tagged).map { here.says(it) })
        }
        // what was only found here makes room for what was picked there
        old.choose(tagged, second)
        val here = open(tmp.newFolder())
        here.find(listed)
        here.center.saved.restoreBackup(old.center.saved.exportBackup(null)!!)
        assertEquals(listOf("second", "second"), listOf(listed, tagged).map { here.says(it) })
    }

    // the same song or album on another server

    @Test fun aPersonIsAskedOnceAndNotForEachServer() = test {
        lookUp = { RatingMatch.Unclear(listOf(song, other)) }
        val servers = listOf("one/1", "two/a", "three/x").map { subject.copy(itemId = it) }
        val ratings = open()
        ratings.find(servers[0]); ratings.choose(servers[0], other)
        for (there in servers + servers[2].copy(mbid = "unknown to musicbrainz")) assertEquals(RatingMatch.Found(other), ratings.find(there))
        assertEquals("only the id was worth a try", 2, lookups.size)
        // it was wrong, and so it was everywhere else
        ratings.choose(servers[1], song)
        assertEquals("what was picked for one stays", listOf("other", "song"), servers.take(2).map { ratings.says(it) })
        // two are known by now, so its name alone says nothing
        assertTrue(ratings.find(subject.copy(itemId = "four/1")) is RatingMatch.Unclear)
    }

    @Test fun aPickCountsMoreThanAGuessOnAnotherServerButLessThanAnId() = test {
        lookUp = { RatingMatch.Found(if (it.partId.isEmpty()) album else group("blue")) }
        val ratings = open()
        val guessed = page.copy(itemId = "one/1")
        ratings.find(guessed)
        assertEquals("found once", "album", ratings.says(page.copy(itemId = "two/1")))
        ratings.choose(page.copy(itemId = "two/1"), second)
        assertEquals(listOf("second", "second"), listOf(guessed, page.copy(itemId = "three/1")).map { ratings.says(it) })
        val exact = guessed.copy(partId = "blue release")
        ratings.find(exact)
        assertEquals(listOf("group of blue", "group of blue", "second"), listOf(exact, guessed, page.copy(itemId = "two/1")).map { ratings.says(it) })
        assertNull("it can be either", ratings.says(page.copy(itemId = "three/1")))
    }

    @Test fun aServerThatKnowsMoreThanItsListIsAskedBeforeAName() = test {
        val ids = mapOf("two/1" to "a", "two/2" to "b", "three/1" to "a")
        serverIds = { it.copy(mbid = ids[it.itemId].orEmpty()) }
        lookUp = { RatingMatch.Found(song.copy(mbid = "recording ${it.mbid}")) }
        val ratings = open()
        val songs = listOf("one/1", "two/1", "two/2", "three/1").map { subject.copy(itemId = it) }
        ratings.choose(songs[0], other)
        for (one in songs) ratings.find(one)
        assertEquals(listOf("other", "recording a", "recording b", "recording a"), songs.map { ratings.says(it) })
        assertEquals("the same id is the same song", 2, lookups.size)
        // and goes with it wherever it is, whatever it is called there
        ratings.choose(songs[1], song)
        val elsewhere = subject.copy(title = "Song (feat. Ann Lee)", album = "Hits", mbid = "A", itemId = "four/1")
        assertEquals(listOf("other", "song", "recording b", "song", "song"), (songs + elsewhere).map { ratings.says(it) })
    }

    // a song that a server has twice, once in a list without ids
    @Test fun aPickGoesWithTheIdAndLeavesWhatWasPickedForTheOtherOne() = test {
        val (first, second) = listOf("1", "2").map { subject.copy(mbid = "a", itemId = it) }
        val ratings = open()
        ratings.find(first)
        ratings.choose(second, other)
        assertEquals(List(3) { "other" }, listOf(first, first.copy(mbid = ""), second).map { ratings.says(it) })
        ratings.choose(first.copy(mbid = ""), song)
        assertEquals(listOf("song", "song", "other"), listOf(first, first.copy(mbid = ""), second).map { ratings.says(it) })
        // said once more on another server, and then for one of them only
        ratings.chooseNone(first.copy(itemId = "elsewhere/1"))
        assertEquals(listOf("none", "none"), listOf(first, second).map { ratings.says(it) })
        ratings.choose(second, other)
        assertEquals(listOf("none", "other"), listOf(first, second).map { ratings.says(it) })
    }

    @Test fun aLookupOnAnotherServerChangesNoPick() = test {
        val picked = listOf("one/1", "one/2").map { subject.copy(mbid = "a", itemId = it) }
        val ratings = open()
        ratings.choose(picked[0], song); ratings.choose(picked[1], other)
        serverIds = { it.copy(mbid = "a") }
        val there = subject.copy(itemId = "two/1")
        ratings.find(there)
        assertEquals(listOf("song", "other", "other"), (picked + there).map { ratings.says(it) })
    }

    // a file has another number after it moved and on every other device

    @Test fun aFileKeepsWhatWasPickedWhereverItGoes() = test {
        serverOf = { it.substringBefore('/', ON_DEVICE) }
        for ((what, right, wrong) in listOf(Triple(subject, song, other), Triple(page, album, second), Triple(page.copy(ofSong = true), album, second))) {
            fun at(id: String) = what.copy(itemId = id)
            files.are("1" to what.title)
            val ratings = open(tmp.newFolder())
            ratings.choose(at("1"), wrong)
            assertNull("both are there", ratings.says(at("2")))
            files.are("2" to what.title)
            assertEquals(wrong.mbid, ratings.says(at("2")))
            // a server has its own
            ratings.choose(at("server/2"), right)
            assertEquals(listOf(wrong.mbid, right.mbid), listOf("2", "server/2").map { ratings.says(at(it)) })
            // put right there, and moved again
            ratings.choose(at("2"), right)
            files.are("3" to what.title)
            assertEquals(right.mbid, ratings.says(at("3")))
            ratings.chooseNone(at("3"))
            val backup = ratings.center.saved.exportBackup(null)!!
            // where the old number is another file's
            files.are("3" to "Something Else", "4" to what.title)
            val there = open(tmp.newFolder())
            there.center.saved.restoreBackup(backup)
            assertEquals(RatingMatch.Missing, there.find(at("4")))
        }
        assertEquals(0, lookups.size)
    }

    @Test fun twoFilesOfOneNameEachKeepTheirOwn() = test {
        serverOf = { ON_DEVICE }
        val (first, second, third) = listOf("1", "2", "3").map { subject.copy(itemId = it) }
        val ratings = open()
        files.are("1" to "Song", "2" to "Song")
        ratings.choose(first, song); ratings.choose(second, other)
        files.are("3" to "Song")
        assertNull("it can be either", ratings.says(third))
        lookUp = { RatingMatch.Unclear(listOf(song, other)) }
        assertTrue(ratings.find(third) is RatingMatch.Unclear)
        // a card that is back
        files.are("1" to "Song", "2" to "Song", "3" to "Song")
        ratings.choose(third, song.copy(mbid = "third"))
        assertEquals(listOf("song", "other", "third"), listOf(first, second, third).map { ratings.says(it) })
        // nothing is gone before the files were read
        files.are(); files.isLoaded = false
        assertNull(ratings.says(subject.copy(itemId = "4")))
    }

    @Test fun whileMusicBrainzIsAwayANameSaysNothingAboutAnId() = test {
        lookUp = { RatingMatch.Unreachable }
        val ratings = open()
        ratings.choose(listed, album)
        assertEquals(RatingMatch.Unreachable, ratings.find(page.copy(partId = "other release", itemId = "elsewhere/1")))
    }

    @Test fun whatThePersonPickedAlwaysWins() = test {
        val ratings = open()
        val answer = CompletableDeferred<RatingMatch>()
        lookUp = { answer.await() }
        val search = launch { assertEquals(RatingMatch.Found(other), ratings.find(subject)) }
        runCurrent()
        assertEquals(1, lookups.size)
        ratings.choose(subject, other)
        answer.complete(RatingMatch.Found(song))
        search.join()
        assertEquals(other, ratings.known(subject))
        ratings.choose(subject, song)
        ratings.choose(subject, other)
        ratings.kill()
        assertEquals(RatingMatch.Found(other), open().find(subject))
        assertEquals(1, lookups.size)
    }

    @Test fun aSearchGoesOnWhenTheMenuThatStartedItCloses() = test {
        val ratings = open()
        val answer = CompletableDeferred<RatingMatch>()
        lookUp = { answer.await() }
        val menu = launch { ratings.find(subject) }
        runCurrent()
        menu.cancelAndJoin()
        val sheet = launch { assertEquals(RatingMatch.Found(song), ratings.find(subject)) }
        runCurrent()
        answer.complete(RatingMatch.Found(song))
        sheet.join()
        assertEquals(1, lookups.size)
    }

    @Test fun aLookupNobodyWaitsForAnyMoreEnds() = test {
        val ratings = open()
        var ended = 0
        lookUp = { try { CompletableDeferred<RatingMatch>().await() } finally { ended++ } }
        val menu = launch { ratings.find(subject) }
        val same = launch { ratings.find(subject) }
        runCurrent()
        menu.cancelAndJoin()
        advanceTimeBy(60_000)
        assertEquals("somebody still waits", 0, ended)
        same.cancelAndJoin()
        advanceTimeBy(1_000)
        assertEquals("the sheet may still come", 0, ended)
        advanceTimeBy(5_000)
        assertEquals(1, ended)
        lookUp = { RatingMatch.Found(song) }
        assertEquals(RatingMatch.Found(song), ratings.find(subject))
        assertEquals(2, lookups.size)
    }

    @Test fun titlesWithoutLettersAreNotTakenForEachOther() = test {
        val ratings = open()
        val divide = RatingSubject(RatingKind.ALBUM, "\u00f7", "Artist")
        val multiply = divide.copy(title = "\u00d7")
        assertEquals("the shared key can't tell them apart", divide.key, multiply.key)
        ratings.choose(divide, album)
        assertNull(ratings.known(multiply))
        assertEquals(album, ratings.known(divide.copy(title = " \u00f7 ")))
    }

    @Test fun aSearchByNameIsPassedOn() = test {
        val ratings = open()
        assertEquals("some name", ratings.search(RatingKind.ALBUM, "some name")!!.single().title)
        online = false
        assertNull(ratings.search(RatingKind.ALBUM, "some name"))
    }

    // rating

    @Test fun aRatingShowsAtOnceIsKeptOnDiskAndGoesOutOnceOnline() = test {
        online = false
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.rate(song, 4)
        ratings.feel(song, -1)
        assertEquals(RatingState(4, -1, starsWaiting = true, feelingWaiting = true), ratings.now())
        ratings.kill()
        val again = open()
        assertEquals(RatingState(4, -1, starsWaiting = true, feelingWaiting = true), again.now())
        assertTrue(sent.isEmpty())
        online = true
        assertEquals(RatingState(4, -1), again.untilSent())
        assertEquals(setOf("alice song=4", "alice song:-1"), sent.toSet())
        again.kill()
        assertEquals(RatingState(4, -1), open().now())
    }

    @Test fun starsGoTogetherAndFeelingsOneByOne() = test {
        val names = MutableSharedFlow<String?>(replay = 1)
        login = object : MusicBrainzLogin by Login("alice") { override val name = names }
        val account = MutableSharedFlow<ListenBrainzAccount>(replay = 1)
        listener = account
        // whoever was here last time counts until the settings are read
        File(tmp.root, "ratings.json").writeText("""{"musicBrainz":"alice","listenBrainz":"alice"}""")
        val ratings = open()
        ratings.rate(song, 5); ratings.rate(other, 2); ratings.rate(album, 3); ratings.rate(other, 1)
        ratings.feel(song, 1); ratings.feel(other, -1)
        runCurrent()
        assertTrue(sent.isEmpty())
        names.emit("alice")
        account.emit(listener("alice"))
        listOf(song, other, album).forEach { ratings.untilSent(it) }
        assertEquals(listOf("alice album=3 other=1 song=5"), sent.filter { '=' in it }.map { line -> "alice " + line.split(' ').drop(1).sorted().joinToString(" ") })
        assertEquals(setOf("alice song:1", "alice other:-1"), sent.filter { ':' in it }.toSet())
    }

    @Test fun loveAndHateLeaveRoomForListens() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.feel(song, 1)
        ratings.untilSent()
        assertEquals("the first one goes out at once", 0, currentTime)
        val from = System.nanoTime()
        val more = List(5) { song.copy(mbid = "s$it") }
        more.forEach { ratings.feel(it, 1) }
        more.forEach { ratings.untilSent(it) }
        val took = currentTime + (System.nanoTime() - from) / 1_000_000
        assertTrue("$took ms", took >= 4_000)
        assertEquals(6, sent.size)
    }

    @Test fun aBusyServiceIsAskedAgain() = test {
        busy = true
        val ratings = open()
        runCurrent()
        ratings.rate(song, 4)
        advanceTimeBy(60_000)
        assertTrue(ratings.now().starsWaiting)
        assertFalse(ratings.accounts.value.musicBrainzRefused)
        busy = false
        ratings.untilSent()
        assertEquals(listOf("alice song=4"), sent)
    }

    @Test fun aConnectionThatIsBackEndsTheWait() = test {
        online = false
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.rate(song, 4); ratings.feel(song, 1)
        advanceTimeBy(20 * 60_000)
        online = true
        val from = currentTime
        ratings.center.flush()
        ratings.untilSent()
        assertTrue("${currentTime - from} ms", currentTime - from < 5_000)
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    @Test fun starsWaitWhileSendingIsOff() = test {
        listens.value = listener("alice")
        sendStars.value = false
        val ratings = open()
        runCurrent()
        assertEquals(0, ratings.center.waitingStars.first())
        ratings.rate(song, 4); ratings.rate(other, 1); ratings.rate(other, 2); ratings.feel(song, 1)
        ratings.until { !it.feelingWaiting }
        ratings.center.flush()
        advanceTimeBy(3_600_000)
        assertEquals(RatingState(4, 1, starsWaiting = true), ratings.now())
        assertEquals(2, ratings.center.waitingStars.first())
        assertEquals(0, tries)
        sendStars.value = true
        ratings.untilSent(); ratings.untilSent(other)
        assertEquals(listOf("alice song:1", "alice song=4 other=2"), sent)
        assertEquals(0, ratings.center.waitingStars.first())
        // nobody else's number either
        sendStars.value = false
        runCurrent()
        ratings.rate(song, 1)
        assertEquals(1, ratings.center.waitingStars.first())
        fake.name.value = ""
        runCurrent()
        assertEquals(0, ratings.center.waitingStars.first())
    }

    // on real threads, with a disk that takes a moment
    @Test fun aStarThatGoesBackWhileAnotherRatingIsSentStillArrives() = runBlocking<Unit> {
        sendStars.value = false
        val job = SupervisorJob()
        val ratings = RatingCenter(tmp.root, CoroutineScope(Dispatchers.Default + job), login, listener, lookUp, { _, _ -> null }, { MusicBrainzRatings(http, it) {} }, ListenBrainzClient(http), sendStars)
        ratings.accounts.first { it.musicBrainz == "alice" }
        ratings.rate(other, 3); ratings.rate(song, 4)
        val request = Held("ws/2/rating").also { held = it }
        synchronized(ratings.part("stars").part("queue").part("writer")) {
            sendStars.value = true
            // the queue has taken both by then
            Thread.sleep(300)
            ratings.rate(song, 5)
        }
        request.answered.await()
        ratings.rate(song, 4)
        request.go.complete(Unit)
        ratings.untilSent(); ratings.untilSent(other)
        job.cancelAndJoin()
        assertEquals(mapOf("alice song" to 4, "alice other" to 3), stars.toMap())
    }

    private fun Any.part(name: String): Any = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)!!

    @Test fun whatAServiceTurnsDownForGoodIsNotShownAsSaved() = test {
        listens.value = listener("alice")
        unknown += "song"
        val ratings = open()
        runCurrent()
        ratings.rate(song, 5); ratings.rate(other, 2); ratings.feel(song, 1)
        ratings.untilSent(); ratings.untilSent(other)
        assertEquals("and the sheet can say so", RatingState(starsTurnedDown = true, feelingTurnedDown = true), ratings.now())
        assertEquals(RatingState(2), ratings.now(other))
        ratings.refresh(song)
        online = false
        ratings.rate(song, 4)
        assertEquals("until another one is given", RatingState(4, starsWaiting = true, feelingTurnedDown = true), ratings.now())
        online = true
        ratings.center.flush()
        ratings.untilSent()
        assertTrue(ratings.now().starsTurnedDown)
        fake.signIn("bob"); listens.value = listener("bob")
        runCurrent()
        assertEquals("nor to anybody else", RatingState(), ratings.now())
        ratings.kill()
        assertEquals(RatingState(), open().now())
        assertEquals(listOf("alice other=2"), sent)
    }

    @Test fun aNewerRatingOutlivesTheOneThatIsTurnedDown() = test {
        unknown += "song"
        val ratings = open()
        runCurrent()
        val request = Held("ws/2/rating").also { held = it }
        ratings.rate(song, 5)
        request.answered.await()
        unknown.clear()
        ratings.rate(song, 3)
        request.go.complete(Unit)
        assertEquals(RatingState(3), ratings.untilSent())
        assertEquals(3, stars["alice song"])
    }

    @Test fun noneTakesARatingBack() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.rate(song, 5); ratings.feel(song, 1)
        ratings.untilSent()
        ratings.rate(song, 0); ratings.feel(song, 0)
        assertEquals(RatingState(starsWaiting = true, feelingWaiting = true), ratings.now())
        assertEquals(RatingState(), ratings.untilSent())
        assertEquals(listOf(0, 0), listOf(stars["alice song"], feelings["alice song"]))
    }

    @Test fun oddValuesAndLoveForAnAlbumGoNowhere() = test {
        listens.value = listener("alice")
        // as if somebody had changed the files
        File(tmp.root, "ratings.json").writeText("""{"musicBrainz":"alice","listenBrainz":"alice"}""")
        File(tmp.root, "musicbrainz_stars.json").writeText("""[{"kind":"SONG","mbid":"odd","value":9},{"kind":"SONG","mbid":"fine","value":2}]""")
        File(tmp.root, "listenbrainz_feelings.json").writeText("""[{"kind":"SONG","mbid":"odd","value":-7}]""")
        val ratings = open()
        listOf(-1, 6, 100, Int.MIN_VALUE).forEach { ratings.rate(song, it) }
        listOf(-2, 2, 5).forEach { ratings.feel(song, it) }
        ratings.feel(album, 1)
        assertEquals(RatingState(), ratings.now())
        assertEquals(RatingState(), ratings.now(album))
        ratings.rate(other, 1); ratings.feel(other, 1)
        listOf("odd", "fine", "other").forEach { ratings.untilSent(song.copy(mbid = it)) }
        assertEquals(mapOf("alice fine" to 2, "alice other" to 1), stars.toMap())
        assertEquals(mapOf("alice other" to 1), feelings.toMap())
    }

    @Test fun onlyAConnectedServiceTakesRatings() = test {
        login = Login(null)
        listens.value = listener("alice").copy(enabled = false)
        val ratings = open()
        runCurrent()
        assertEquals(RatingAccounts(listenBrainz = "alice"), ratings.accounts.value)
        ratings.rate(song, 4)
        ratings.feel(song, 1)
        assertEquals(RatingState(feeling = 1, feelingWaiting = true), ratings.now())
        ratings.untilSent()
        fake.signIn("alice")
        runCurrent()
        assertEquals(RatingAccounts("alice", "alice"), ratings.accounts.value)
        assertEquals(RatingState(feeling = 1), ratings.now())
        ratings.rate(other, 2)
        ratings.untilSent(other)
        assertEquals("love goes out with listens switched off, and stars from before the login don't", listOf("alice song:1", "alice other=2"), sent)
    }

    // reading

    @Test fun theSheetShowsWhatTheServicesHave() = test {
        listens.value = listener("alice")
        stars["alice song"] = 3; feelings["alice song"] = 1; average["song"] = CommunityRating(4.35f, 12)
        stars["alice album"] = 2; feelings["alice album"] = 1
        val ratings = open()
        runCurrent()
        ratings.refresh(song); ratings.refresh(album)
        assertEquals(RatingState(3, 1, community = CommunityRating(4.35f, 12)), ratings.now())
        assertEquals(RatingState(2), ratings.now(album))
        // taken back on the website
        stars.clear(); feelings.clear(); average.clear()
        ratings.refresh(song)
        assertEquals(RatingState(), ratings.now())
        assertTrue(sent.isEmpty())
    }

    // the website is only asked when a sheet opens
    @Test fun theAverageCountsWhatIsGivenHereAtOnce() = test {
        suspend fun SongRatings.shows() = now().community?.let { "%.2f of %d".format(Locale.ROOT, it.average, it.votes) }
        average["song"] = CommunityRating(3f, 3)
        val ratings = open()
        runCurrent()
        ratings.rate(other, 4)
        assertNull("nobody asked about this one", ratings.now(other).community)
        ratings.refresh(song)
        assertEquals("3.00 of 3", ratings.shows())
        online = false
        ratings.rate(song, 5)
        assertEquals("3.50 of 4", ratings.shows())
        ratings.rate(song, 1)
        assertEquals("another one of the same person", "2.50 of 4", ratings.shows())
        ratings.rate(song, 0)
        assertEquals("3.00 of 3", ratings.shows())
        ratings.rate(song, 5)
        online = true
        ratings.center.flush()
        ratings.untilSent()
        average["song"] = CommunityRating(3.5f, 4)
        ratings.refresh(song)
        assertEquals("it is in there by now", "3.50 of 4", ratings.shows())
        ratings.kill()

        val again = open()
        runCurrent()
        assertEquals("3.50 of 4", again.shows())
        again.rate(song, 0)
        assertEquals("3.00 of 3", again.shows())
        again.untilSent()
        average["song"] = CommunityRating(5f, 1); stars["alice song"] = 5
        again.refresh(song)
        again.rate(song, 0)
        assertNull("nobody else rated it", again.shows())
        again.rate(song, 5)
        fake.signIn("bob")
        runCurrent()
        assertEquals("that one is not theirs", "5.00 of 1", again.shows())
        again.kill()
    }

    @Test fun everyonesRatingComesWithoutALogin() = test {
        login = Login(null)
        average["song"] = CommunityRating(3f, 1)
        val ratings = open()
        runCurrent()
        ratings.refresh(song)
        assertEquals(RatingState(community = CommunityRating(3f, 1)), ratings.now())
    }

    @Test fun aFailedReadChangesNothing() = test {
        listens.value = listener("alice")
        stars["alice song"] = 3; feelings["alice song"] = 1; average["song"] = CommunityRating(4f, 2)
        val ratings = open()
        runCurrent()
        ratings.refresh(song)
        val before = ratings.now()
        assertEquals(RatingState(3, 1, community = CommunityRating(4f, 2)), before)
        online = false
        ratings.refresh(song)
        online = true; busy = true
        ratings.refresh(song)
        assertEquals(before, ratings.now())
    }

    @Test fun whatWaitsIsNotOverwritten() = test {
        listens.value = listener("alice")
        stars["alice song"] = 1; feelings["alice song"] = -1; average["song"] = CommunityRating(2f, 5)
        val ratings = open()
        runCurrent()
        // reading works while sending doesn't
        refusedTokens += "alice-1"
        ratings.rate(song, 5); ratings.feel(song, 1)
        ratings.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        ratings.refresh(song)
        assertEquals(RatingState(5, 1, starsWaiting = true, feelingWaiting = true, community = CommunityRating(2f, 5)), ratings.now())
        // and it is still there once it has gone out
        fake.signIn("alice", "alice-2"); listens.value = listener("alice", "alice-2")
        assertEquals(RatingState(5, 1, community = CommunityRating(2f, 5)), ratings.untilSent())
    }

    @Test fun whatChangedWhileTheAnswerWasOnItsWayStays() = test {
        listens.value = listener("alice")
        for (part in listOf("ws/2/recording", "get-feedback")) for (send in listOf(false, true)) {
            stars["alice song"] = 2; feelings["alice song"] = -1
            val ratings = open(tmp.newFolder())
            runCurrent()
            val hold = Held(part).also { held = it }
            val reading = launch { ratings.refresh(song) }
            hold.answered.await()
            online = send
            // the answer is older than these, also when they were sent in the meantime
            ratings.rate(song, 5); ratings.feel(song, 1)
            if (send) ratings.untilSent()
            hold.go.complete(Unit)
            reading.join()
            assertEquals("$part $send", RatingState(5, 1, !send, !send), ratings.now())
            ratings.kill()
            held = null; online = true
        }
    }

    @Test fun anAnswerForSomebodyWhoSignedOutIsNotKept() = test {
        stars["alice song"] = 2
        val ratings = open()
        runCurrent()
        val hold = Held("ws/2/recording").also { held = it }
        val reading = launch { ratings.refresh(song) }
        hold.answered.await()
        fake.signOut()
        runCurrent()
        fake.signIn("bob")
        runCurrent()
        hold.go.complete(Unit)
        reading.join()
        assertEquals(RatingState(), ratings.now())
        assertEquals(emptyMap<String, Int>(), ratings.center.saved.saved.value.stars)
    }

    @Test fun theRatingOfSomebodyWhoSignedOutIsNotTakenOutOfTheAverageOfTheNext() = test {
        stars["alice song"] = 1; average["song"] = CommunityRating(3f, 3)
        val ratings = open()
        runCurrent()
        val hold = Held("ws/2/recording").also { held = it }
        val reading = launch { ratings.refresh(song) }
        hold.answered.await()
        fake.signOut()
        runCurrent()
        hold.go.complete(Unit)
        reading.join()
        assertEquals(mapOf("song" to CommunityRating(3f, 3)), ratings.center.saved.saved.value.community)
        fake.signIn("bob")
        runCurrent()
        assertEquals(CommunityRating(3f, 3), ratings.now().community)
    }

    // songs and albums that musicbrainz put together

    private val moved = song.copy(mbid = "new")

    private fun merge(from: String = "song", to: String = "new") { merged[from] = to; stars.remove("alice $from")?.let { stars["alice $to"] = it } }

    @Test fun aMergedSongKeepsItsMatchAndItsRatings() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.find(subject); ratings.find(subject.copy(mbid = "1"))
        ratings.rate(song, 4); ratings.feel(song, 1)
        ratings.untilSent()
        merge(); average["new"] = CommunityRating(4f, 9)
        ratings.refresh(ratings.known(subject)!!)
        val now = RatingState(4, 1, community = CommunityRating(4f, 9))
        assertEquals(listOf(moved, moved), listOf(subject, subject.copy(mbid = "1")).map { ratings.known(it) })
        assertEquals(now, ratings.untilSent(moved))
        ratings.kill()

        val again = open()
        runCurrent()
        again.untilSent(song); again.untilSent(moved)
        repeat(2) { again.refresh(again.known(subject)!!) }
        assertEquals(now, again.now(moved))
        assertEquals("nothing is left under the old id", RatingState(), again.now(song))
        assertEquals(mapOf("alice new" to 4), stars.toMap())
        // listenbrainz doesn't put them together by itself
        assertEquals(mapOf("alice new" to 1, "alice song" to 0), feelings.toMap())
        assertEquals(setOf("alice song=4", "alice song:1", "alice new:1", "alice song:0"), sent.toSet())
    }

    @Test fun theVersionsToPickFromHaveTheNewId() = test {
        lookUp = { RatingMatch.Unclear(listOf(song, other, moved)) }
        val ratings = open()
        runCurrent()
        ratings.find(subject); ratings.choose(subject, song); ratings.rate(song, 4); ratings.untilSent()
        merge()
        ratings.refresh(song)
        // the search can still have the old one after this
        for (which in listOf(subject, subject.copy(title = "Song again"))) assertEquals(listOf(moved, other), ratings.versions(which))
        // from a list that was open all the time
        ratings.choose(subject, song)
        ratings.kill()
        val again = open()
        runCurrent()
        assertEquals(moved, again.known(subject))
        assertEquals(4, again.now(again.known(subject)!!).stars)
    }

    @Test fun whatWaitsForAMergedSongGoesOutUnderTheNewIdOnly() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.find(subject)
        ratings.rate(song, 5); ratings.feel(song, -1)
        ratings.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        stars["alice song"] = 2
        merge()
        ratings.refresh(song)
        val waits = RatingState(5, -1, starsWaiting = true, feelingWaiting = true)
        assertEquals(listOf(waits, waits), listOf(moved, song).map { ratings.now(it) })
        assertEquals(1, ratings.center.waitingStars.first())
        ratings.kill()
        val again = open()
        again.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        assertEquals(waits, again.now(moved))
        fake.signIn("alice", "alice-2"); listens.value = listener("alice", "alice-2")
        assertEquals(RatingState(5, -1), again.untilSent(moved))
        again.untilSent(song)
        assertEquals(listOf("alice new=5"), sent.filter { '=' in it })
        assertEquals("the new one first, or closing the app now would lose it", listOf("alice new:-1", "alice song:0"), sent.filter { ':' in it })
    }

    @Test fun theNewIdKeepsARatingOfItsOwn() = test {
        listens.value = listener("alice")
        sendStars.value = false
        val ratings = open()
        runCurrent()
        ratings.rate(song, 5); ratings.rate(moved, 2)
        ratings.feel(song, 1)
        ratings.until { !it.feelingWaiting }
        // on the website, for what is one song now
        feelings["alice new"] = -1
        merge()
        ratings.refresh(song)
        assertEquals(RatingState(2, -1, starsWaiting = true), ratings.now(moved))
        sendStars.value = true
        ratings.untilSent(moved)
        ratings.kill()
        open().untilSent(song)
        assertEquals(setOf("alice song:1", "alice song:0", "alice new=2"), sent.toSet())
        assertEquals(mapOf("alice new" to -1, "alice song" to 0), feelings.toMap())
    }

    @Test fun aFeelingOfTheNewIdIsNotOverwrittenWhileListenBrainzIsAway() = test {
        listens.value = listener("alice")
        average["new"] = CommunityRating(4f, 9)
        for (givenHere in listOf(true, false)) {
            val dir = tmp.newFolder()
            val ratings = open(dir)
            runCurrent()
            ratings.find(subject)
            ratings.feel(song, 1)
            if (givenHere) ratings.feel(moved, -1) else feelings["alice new"] = -1
            ratings.untilSent(); ratings.untilSent(moved)
            merge()
            silent = "feedback"
            repeat(2) { ratings.refresh(ratings.known(subject)!!) }
            assertEquals("the average is there anyway", RatingState(0, 1, community = CommunityRating(4f, 9)), ratings.now())
            silent = null
            ratings.refresh(ratings.known(subject)!!)
            assertEquals(moved, ratings.known(subject))
            assertEquals(RatingState(0, -1, community = CommunityRating(4f, 9)), ratings.untilSent(moved))
            ratings.kill()
            open(dir).run { untilSent(song); kill() }
            assertEquals("$givenHere", mapOf("alice new" to -1, "alice song" to 0), feelings.toMap())
            feelings.clear(); merged.clear()
        }
    }

    @Test fun aLoveFromTheWebsiteIsNotLostWhenListenBrainzMissesAQuestion() = test {
        listens.value = listener("alice")
        for (id in listOf("song", "new")) {
            feelings.clear(); merged.clear()
            feelings["alice song"] = 1
            val ratings = open(tmp.newFolder())
            runCurrent()
            ratings.find(subject)
            merge()
            silent = "recording_mbids=$id"
            ratings.refresh(ratings.known(subject)!!)
            silent = null
            ratings.refresh(ratings.known(subject)!!)
            assertEquals(id, RatingState(0, 1), ratings.untilSent(ratings.known(subject)!!))
            assertEquals(id, 1, feelings["alice new"])
            ratings.kill()
        }
    }

    @Test fun whatWaitsIsNewerThanWhatTheNewIdHasAlsoWhileListenBrainzIsAway() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.feel(song, 1); ratings.feel(moved, 1)
        ratings.untilSent(); ratings.untilSent(moved)
        merge()
        silent = "feedback"
        ratings.feel(song, -1)
        ratings.refresh(song)
        silent = null
        ratings.center.flush()
        assertEquals(RatingState(0, -1), ratings.untilSent(moved))
        ratings.refresh(moved)
        assertEquals(RatingState(0, -1), ratings.now(moved))
        ratings.kill()
        open().untilSent(song)
        assertEquals(mapOf("alice new" to -1, "alice song" to 0), feelings.toMap())
    }

    @Test fun aSheetThatStillHasTheOldIdRatesTheNewOne() = test {
        listens.value = listener("alice")
        stars["alice song"] = 1
        val ratings = open()
        runCurrent()
        merge()
        val hold = Held("ws/2/recording").also { held = it }
        val reading = launch { ratings.refresh(song) }
        hold.answered.await()
        // newer than the answer that is on its way
        ratings.rate(song, 5)
        hold.go.complete(Unit)
        reading.join()
        assertEquals(5, ratings.now().stars)
        ratings.untilSent()
        sent.clear()
        ratings.rate(song, 3); ratings.feel(song, 1)
        assertEquals(RatingState(3, 1), ratings.untilSent())
        ratings.refresh(song)
        assertEquals(listOf(RatingState(3, 1), RatingState(3, 1)), listOf(song, moved).map { ratings.now(it) })
        assertEquals(setOf("alice new=3", "alice new:1"), sent.toSet())
    }

    @Test fun aSheetThatClosesInTheMiddleOfAMergeLosesNothing() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.find(subject)
        ratings.feel(song, 1)
        ratings.untilSent()
        merge()
        val hold = Held("recording_mbids=new").also { held = it }
        val reading = launch { ratings.refresh(song) }
        hold.answered.await()
        reading.cancelAndJoin()
        held = null
        hold.go.complete(Unit)
        ratings.refresh(ratings.known(subject)!!)
        assertEquals(RatingState(0, 1), ratings.untilSent(moved))
        ratings.kill()
        open().run { untilSent(song); refresh(known(subject)!!); assertEquals(RatingState(0, 1), now(moved)) }
        // an app that is killed while it sends does that again
        assertEquals(listOf("alice song:1", "alice new:1", "alice song:0"), sent.distinct())
    }

    // as after a login while the sheet is open
    @Test fun twoReadsOfAMergeMoveItOnce() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.find(subject)
        ratings.feel(song, 1)
        ratings.untilSent()
        merge()
        val hold = Held("recording_mbids=new").also { held = it }
        val late = launch { ratings.refresh(song) }
        hold.answered.await()
        held = null
        ratings.refresh(song)
        ratings.untilSent(moved)
        hold.go.complete(Unit)
        late.join()
        assertEquals("its answer is older than the love that was sent since", RatingState(0, 1), ratings.now(moved))
    }

    @Test fun whatIsStillToBeTakenFromTheOldIdIsNotTakenFromTheNewOne() = test {
        listens.value = listener("alice")
        // closed right after the love went to the new id, and an older backup brought the old match back
        File(tmp.root, "ratings.json").writeText("""{"feelings":{"new":1},"musicBrainz":"alice","listenBrainz":"alice"}""")
        File(tmp.root, QUEUES[1]).writeText("""[{"kind":"SONG","mbid":"song","value":0}]""")
        feelings["alice new"] = 1; feelings["alice song"] = 1
        merge()
        refusedTokens += "alice-1"
        val ratings = open()
        ratings.accounts.first { it.listenBrainzRefused }
        ratings.refresh(song)
        listens.value = listener("alice", "alice-2")
        ratings.untilSent(moved)
        ratings.feel(other, 1); ratings.untilSent(other)
        assertEquals(mapOf("alice new" to 1, "alice song" to 0, "alice other" to 1), feelings.toMap())
    }

    @Test fun aLoveFromABackupMovesOnceItsOwnerIsHere() = test {
        for (own in listOf(0, -1)) {
            listens.value = ListenBrainzAccount()
            feelings.clear(); merged.clear(); sent.clear()
            feelings["alice song"] = 1; feelings["alice new"] = own
            val ratings = open(tmp.newFolder())
            runCurrent()
            ratings.find(subject)
            merge()
            ratings.center.saved.restoreBackup("""{"feelings":{"song":1},"listenBrainz":"alice"}""")
            ratings.refresh(ratings.known(subject)!!)
            assertTrue(sent.isEmpty())
            listens.value = listener("alice")
            runCurrent()
            ratings.refresh(ratings.known(subject)!!)
            val now = if (own == 0) 1 else own
            assertEquals(RatingState(0, now), ratings.untilSent(moved))
            assertEquals(moved, ratings.known(subject))
            ratings.feel(other, 1); ratings.untilSent(other)
            assertEquals(mapOf("alice new" to now, "alice song" to 0, "alice other" to 1), feelings.toMap())
            ratings.kill()
        }
    }

    @Test fun aMergedAlbumKeepsItsStars() = test {
        lookUp = { RatingMatch.Found(album) }
        sendStars.value = false
        val ratings = open()
        runCurrent()
        ratings.find(page)
        ratings.rate(album, 3)
        merge("album", "new album")
        ratings.refresh(album)
        assertEquals(album.copy(mbid = "new album"), ratings.known(page))
        assertEquals(RatingState(3, starsWaiting = true), ratings.now(ratings.known(page)!!))
        sendStars.value = true
        ratings.untilSent(album)
        assertEquals(listOf("alice new album=3"), sent)
    }

    // a wrong version in the rating sheet

    private val third = RatingTarget(RatingKind.SONG, "third", "Third", "Artist")

    private suspend fun TestScope.sheet(dir: File = tmp.root) = open(dir).also { ratings ->
        ratings.accounts.first { it == RatingAccounts("alice", "alice") }
        ratings.sheet(true)
    }

    private suspend fun SongRatings.allSent() = listOf(song, other, third, moved).forEach { untilSent(it) }

    @Test fun aVersionLeftBehindGetsBackWhatOnlyTheWebsiteHad() = test {
        listens.value = listener("alice")
        for (early in listOf(true, false)) {
            stars += mapOf("alice song" to 5, "alice other" to 2); stars -= "alice third"
            feelings += mapOf("alice song" to -1, "alice other" to -1); feelings -= "alice third"
            val ratings = sheet(tmp.newFolder())
            val hold = Held("song").also { held = it }
            val reading = launch { ratings.refresh(song) }
            hold.answered.await()
            held = null
            if (!early) { hold.go.complete(Unit); reading.join() }
            ratings.rate(song, 4); ratings.feel(song, 1)
            assertEquals(4 to 1, ratings.now().run { this.stars to feeling })
            hold.go.complete(Unit); reading.join()
            ratings.allSent()
            assertEquals("$early", 4 to 1, stars["alice song"] to feelings["alice song"])

            ratings.correct(song, other)
            assertEquals(RatingState(4, 1, starsWaiting = true, feelingWaiting = true), ratings.now(other))
            ratings.refresh(other)
            ratings.allSent()
            assertEquals("$early", 4 to 1, stars["alice other"] to feelings["alice other"])

            ratings.correct(other, third)
            ratings.refresh(third)
            ratings.allSent()
            assertEquals("$early", mapOf("alice song" to 5, "alice other" to 2, "alice third" to 4), stars.toMap())
            assertEquals("$early", mapOf("alice song" to -1, "alice other" to -1, "alice third" to 1), feelings.toMap())
            ratings.kill()
        }
    }

    @Test fun nothingGoesOutOverARatingThatCannotBeRead() = test {
        listens.value = listener("alice")
        stars["alice song"] = 5; feelings["alice song"] = -1
        val ratings = sheet()
        silent = "song"
        ratings.refresh(song)
        ratings.rate(song, 4); ratings.feel(song, 1)
        ratings.center.flush()
        delay(600_000)
        assertEquals(RatingState(4, 1, starsWaiting = true, feelingWaiting = true), ratings.now())
        assertTrue("$sent", sent.isEmpty())
        // the right one can be read
        ratings.correct(song, other)
        ratings.refresh(other)
        ratings.allSent()
        assertEquals(mapOf("alice song" to 5, "alice other" to 4), stars.toMap())
        assertEquals(mapOf("alice song" to -1, "alice other" to 1), feelings.toMap())
        assertEquals("nothing is known about it again", setOf("other"), ratings.center.saved.saved.value.stars.keys)
        silent = null
        ratings.refresh(song)
        assertEquals(RatingState(5, -1), ratings.now())
    }

    @Test fun whatWaitsForAnAnswerGoesOutWithIt() = test {
        listens.value = listener("alice")
        for (offline in listOf(true, false)) {
            stars["alice song"] = 5; feelings["alice song"] = -1
            val ratings = sheet(tmp.newFolder())
            if (offline) online = false else silent = "song"
            ratings.refresh(song)
            ratings.rate(song, 4); ratings.feel(song, 1)
            delay(1_000)
            online = true; silent = null
            // a busy website says nothing when it is back
            if (offline) ratings.center.flush()
            ratings.allSent()
            assertEquals(4 to 1, stars["alice song"] to feelings["alice song"])
            ratings.correct(song, null)
            ratings.allSent()
            assertEquals(5 to -1, stars["alice song"] to feelings["alice song"])
            ratings.kill()
        }
    }

    @Test fun aSheetThatClosesSendsWhatWasGiven() = test {
        listens.value = listener("alice")
        stars["alice song"] = 5; feelings["alice song"] = -1
        silent = "song"
        val ratings = sheet()
        ratings.rate(song, 4); ratings.feel(song, 1)
        ratings.sheet(false)
        ratings.allSent()
        assertEquals(4 to 1, stars["alice song"] to feelings["alice song"])
        // the next time it is open that is a rating from before
        ratings.sheet(true)
        ratings.correct(song, other)
        ratings.allSent()
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    @Test fun whatIsTakenBackToWhatItWasDoesNotMove() = test {
        listens.value = listener("alice")
        stars += mapOf("alice song" to 3, "alice other" to 5); feelings += mapOf("alice song" to 1, "alice other" to -1)
        val had = stars.toMap() to feelings.toMap()
        val ratings = sheet()
        ratings.refresh(song)
        ratings.rate(song, 5); ratings.rate(song, 3)
        ratings.feel(song, 0); ratings.feel(song, 1)
        ratings.correct(song, other)
        ratings.refresh(other)
        ratings.allSent()
        assertEquals(had, stars.toMap() to feelings.toMap())
        assertEquals(listOf(RatingState(3, 1), RatingState(5, -1)), listOf(song, other).map { ratings.now(it) })
    }

    // somebody who saw no stars gave some by mistake and took them away again
    @Test fun aSlipBeforeTheAnswerDeletesNothing() = test {
        listens.value = listener("alice")
        for (closes in listOf(true, false)) {
            stars["alice song"] = 5; feelings["alice song"] = -1
            val ratings = sheet(tmp.newFolder())
            silent = "song"
            ratings.rate(song, 4); ratings.rate(song, 0)
            ratings.feel(song, 1); ratings.feel(song, 0)
            if (closes) ratings.sheet(false)
            silent = null
            ratings.refresh(song)
            ratings.allSent()
            assertEquals("$closes", RatingState(5, -1), ratings.now())
            assertTrue("$sent", sent.isEmpty())
            ratings.kill()
        }
    }

    // the same once the website has answered, as nobody saw what it has
    @Test fun aSlipThatIsTakenAwayBringsBackWhatNobodySaw() = test {
        listens.value = listener("alice")
        val old = album.copy(mbid = "old album")
        // what aurora still shows of an earlier day, and whether the app is closed instead of the sheet
        for (shown in listOf(0 to 0, 3 to 1)) for (killed in listOf(false, true)) {
            stars += mapOf("alice song" to shown.first, "alice old album" to shown.first); feelings["alice song"] = shown.second
            val dir = tmp.newFolder()
            var ratings = sheet(dir)
            for (one in listOf(song, old)) ratings.refresh(one)
            stars += mapOf("alice song" to 5, "alice old album" to 5); feelings["alice song"] = -1
            for (one in listOf(song, old)) {
                val hold = Held(one.mbid.replace(" ", "%20")).also { held = it }
                val reading = launch { ratings.refresh(one) }
                hold.answered.await()
                held = null
                ratings.rate(one, 4); ratings.feel(one, if (shown.second == 0) 1 else 0)
                hold.go.complete(Unit); reading.join()
                ratings.untilSent(one)
                assertEquals("$shown", 4, stars["alice ${one.mbid}"])
                ratings.rate(one, shown.first); ratings.feel(one, shown.second)
                ratings.untilSent(one)
            }
            if (killed) { ratings.kill(); ratings = open(dir) }
            ratings.sheet(false)
            for (one in listOf(song, old)) assertEquals("$shown $killed", 5, ratings.now(one).stars)
            ratings.accounts.first { it == RatingAccounts("alice", "alice") }
            ratings.untilSent(); ratings.untilSent(old)
            assertEquals("$shown $killed", listOf(5, 5, -1), listOf(stars["alice song"], stars["alice old album"], feelings["alice song"]))
            ratings.kill()
        }
    }

    @Test fun whatIsTakenOffAVersionBringsBackWhatLayUnderIt() = test {
        listens.value = listener("alice")
        stars["alice other"] = 5; feelings["alice other"] = -1
        val ratings = sheet()
        ratings.refresh(song)
        ratings.rate(song, 4); ratings.feel(song, 1)
        ratings.correct(song, other)
        ratings.refresh(other)
        ratings.allSent()
        ratings.rate(other, 0); ratings.feel(other, 0)
        ratings.allSent()
        ratings.sheet(false)
        assertEquals(RatingState(5, -1, starsWaiting = true, feelingWaiting = true), ratings.now(other))
        ratings.allSent()
        assertEquals(mapOf("alice song" to 0, "alice other" to 5) to mapOf("alice song" to 0, "alice other" to -1), stars.toMap() to feelings.toMap())
    }

    // it was there to see, but only the slip over it was taken away
    @Test fun aSlipThatIsTakenAwayLeavesTheOlderOneToTheWrongVersion() = test {
        listens.value = listener("alice")
        for (again in listOf(false, true)) {
            stars.clear(); feelings.clear()
            stars["alice song"] = 5; feelings["alice song"] = -1
            val ratings = sheet(tmp.newFolder())
            ratings.refresh(song)
            ratings.rate(song, 4); ratings.feel(song, 1)
            // back to what it was, and that is what goes now
            if (again) { ratings.rate(song, 5); ratings.feel(song, -1) }
            ratings.rate(song, 0); ratings.feel(song, 0)
            ratings.allSent()
            assertEquals(0 to 0, stars["alice song"] to feelings["alice song"])
            ratings.correct(song, other)
            ratings.refresh(other)
            ratings.allSent()
            assertEquals("$again", if (again) 0 to 0 else 5 to -1, stars["alice song"] to feelings["alice song"])
            assertEquals("nothing moves", listOf(null, null), listOf(stars["alice other"], feelings["alice other"]))
            ratings.kill()
        }
    }

    @Test fun anOpenSheetSaysWhenMusicBrainzNoLongerHasTheVersion() = test {
        listens.value = listener("alice")
        unknown += "song"
        val ratings = sheet()
        ratings.refresh(song)
        ratings.rate(song, 4)
        assertEquals(RatingState(starsTurnedDown = true), ratings.untilSent())
        ratings.sheet(false)
        assertEquals(RatingState(starsTurnedDown = true), ratings.now())
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun oneAnswerIsWaitedForHoweverLongItTakes() = test {
        listens.value = listener("alice")
        val ratings = sheet()
        val hold = Held("ws/2/recording/song").also { held = it }
        val reading = launch { ratings.refresh(song) }
        hold.answered.await()
        ratings.rate(song, 4)
        // the window comes back again and again
        repeat(20) { ratings.center.flush(); delay(10_000) }
        assertEquals(1, tries)
        assertEquals(RatingState(4, starsWaiting = true), ratings.now())
        held = null
        hold.go.complete(Unit); reading.join()
        ratings.untilSent()
        assertEquals("read once and sent once", 2, tries)
        assertEquals(4, stars["alice song"])
    }

    // as when the page behind the sheet asks too, and no longer needs to know once there are stars
    @Test fun aQuestionThatIsGivenUpTakesNoOtherWithIt() = test {
        listens.value = listener("alice")
        for (both in listOf(true, false)) {
            tries = 0
            val ratings = sheet(tmp.newFolder())
            val hold = Held("ws/2/recording/song").also { held = it }
            val first = launch { ratings.refresh(song) }
            hold.answered.await()
            held = null
            val page = Held("ws/2/recording/song").also { held = it }
            val second = launch { ratings.refresh(song) }
            page.answered.await()
            held = null
            ratings.rate(song, 4)
            second.cancelAndJoin()
            if (!both) first.cancelAndJoin()
            hold.go.complete(Unit); page.go.complete(Unit)
            first.join()
            // nobody waits for an answer any more, so it is asked for again
            if (!both) ratings.center.flush()
            ratings.untilSent()
            assertEquals("reads and the one that is sent", if (both) 3 else 4, tries)
            ratings.kill()
        }
    }

    @Test fun aVersionInBetweenThatHadJustAsManyPassesThemOn() = test {
        listens.value = listener("alice")
        stars["alice other"] = 4; feelings["alice other"] = 1
        val ratings = sheet()
        ratings.refresh(song)
        ratings.rate(song, 4); ratings.feel(song, 1)
        for ((from, to) in listOf(song to other, other to third)) { ratings.correct(from, to); ratings.refresh(to) }
        ratings.allSent()
        assertEquals(mapOf("alice song" to 0, "alice other" to 4, "alice third" to 4), stars.toMap())
        assertEquals(mapOf("alice song" to 0, "alice other" to 1, "alice third" to 1), feelings.toMap())
    }

    @Test fun whatWasSeenAndTakenAwayStaysAway() = test {
        listens.value = listener("alice")
        stars += mapOf("alice song" to 5, "alice other" to 3); feelings += mapOf("alice song" to 1, "alice other" to -1)
        val ratings = sheet()
        ratings.refresh(song)
        ratings.rate(song, 0); ratings.feel(song, 0)
        ratings.correct(song, other)
        ratings.refresh(other)
        ratings.allSent()
        assertEquals(mapOf("alice song" to 0, "alice other" to 3) to mapOf("alice song" to 0, "alice other" to -1), stars.toMap() to feelings.toMap())
        // but not what lay under the ones that came from another version
        ratings.rate(third, 4); ratings.feel(third, 1)
        ratings.correct(third, other)
        ratings.refresh(other)
        ratings.allSent()
        ratings.rate(other, 0); ratings.feel(other, 0)
        ratings.allSent()
        ratings.correct(other, song)
        ratings.allSent()
        assertEquals(3 to -1, stars["alice other"] to feelings["alice other"])
        assertEquals(0 to 0, stars["alice song"] to feelings["alice song"])
    }

    @Test fun whatStillWaitedBeforeTheSheetComesBack() = test {
        listens.value = listener("alice")
        sendStars.value = false
        stars["alice song"] = 5
        val ratings = open()
        ratings.accounts.first { it == RatingAccounts("alice", "alice") }
        ratings.rate(song, 3)
        ratings.sheet(true)
        ratings.refresh(song)
        ratings.rate(song, 4)
        ratings.correct(song, other)
        ratings.refresh(other)
        assertEquals(listOf(3, 4), listOf(song, other).map { ratings.now(it).stars })
        sendStars.value = true
        ratings.allSent()
        assertEquals(mapOf("alice song" to 3, "alice other" to 4), stars.toMap())
    }

    @Test fun anAppThatClosesHalfwayLosesNothing() = test {
        listens.value = listener("alice")
        fun reset() { sent.clear(); stars.clear(); feelings.clear(); stars["alice song"] = 5; feelings["alice song"] = -1 }
        // before the website said what it has
        reset()
        silent = "song"
        val first = tmp.newFolder()
        sheet(first).run { rate(song, 4); feel(song, 1); kill() }
        val again = open(first)
        again.accounts.first { it.musicBrainz != null && it.listenBrainz != null }
        assertEquals(RatingState(4, 1, starsWaiting = true, feelingWaiting = true), again.now())
        silent = null
        // android opens the sheet again
        again.sheet(true)
        again.refresh(song)
        again.allSent()
        assertEquals(4 to 1, stars["alice song"] to feelings["alice song"])
        again.kill()
        sheet(first).run { correct(song, other); refresh(other); allSent(); kill() }
        assertEquals(mapOf("alice song" to 5, "alice other" to 4) to mapOf("alice song" to -1, "alice other" to 1), stars.toMap() to feelings.toMap())

        // after the version was picked
        reset()
        val second = tmp.newFolder()
        sheet(second).run { refresh(song); rate(song, 4); feel(song, 1); allSent(); online = false; correct(song, other); kill() }
        online = true
        open(second).run { sheet(false); accounts.first { it.musicBrainz != null && it.listenBrainz != null }; allSent(); kill() }
        assertEquals(mapOf("alice song" to 5, "alice other" to 4) to mapOf("alice song" to -1, "alice other" to 1), stars.toMap() to feelings.toMap())
    }

    @Test fun signingOutEndsWhatCouldStillMove() = test {
        listens.value = listener("alice")
        for (read in listOf(true, false)) for (next in listOf("alice", "bob")) {
            stars.clear(); feelings.clear()
            stars += mapOf("alice song" to 5, "$next other" to 2); feelings += mapOf("alice song" to -1, "$next other" to -1)
            fake.signIn("alice"); listens.value = listener("alice")
            val ratings = sheet(tmp.newFolder())
            silent = "song".takeUnless { read }
            ratings.refresh(song)
            ratings.rate(song, 4); ratings.feel(song, 1)
            if (read) ratings.allSent()
            fake.signOut(); listens.value = ListenBrainzAccount()
            runCurrent()
            ratings.correct(song, other)
            fake.signIn(next); listens.value = listener(next)
            ratings.accounts.first { it == RatingAccounts(next, next) }
            silent = null
            ratings.correct(song, other)
            ratings.refresh(other)
            ratings.allSent()
            val song = if (read) 4 to 1 else 5 to -1
            assertEquals("$read $next", mapOf("alice song" to song.first, "$next other" to 2) to mapOf("alice song" to song.second, "$next other" to -1), stars.toMap() to feelings.toMap())
            ratings.kill()
        }
    }

    @Test fun aWrongVersionThatWasMergedMeanwhileIsLeftUnderItsNewId() = test {
        listens.value = listener("alice")
        for (away in listOf(false, true)) {
            stars.clear(); feelings.clear(); merged.clear()
            stars["alice song"] = 2; feelings["alice song"] = -1
            merge()
            val ratings = sheet(tmp.newFolder())
            silent = "get-feedback".takeIf { away }
            val hold = Held("ws/2/recording").also { held = it }
            val reading = launch { ratings.refresh(song) }
            hold.answered.await()
            ratings.rate(song, 4); ratings.feel(song, 1)
            held = null
            hold.go.complete(Unit)
            reading.join()
            if (away) {
                ratings.until { !it.starsWaiting }
                assertEquals("listenbrainz said nothing yet", mapOf("alice song" to -1), feelings.toMap())
                silent = null
                ratings.refresh(song)
            }
            ratings.allSent()
            assertEquals("$away", 4 to 1, stars["alice new"] to feelings["alice new"])
            ratings.correct(moved, third)
            ratings.refresh(third)
            ratings.allSent()
            assertEquals("$away", mapOf("alice new" to 2, "alice third" to 4), stars.toMap())
            assertEquals("$away", 1 to -1, feelings["alice third"] to feelings["alice new"])
            ratings.kill()
        }
    }

    // listenbrainz still has something else for each id
    @Test fun aWrongVersionThatWasMergedKeepsTheFeelingOfItsNewId() = test {
        listens.value = listener("alice")
        // what the old and the new id have, what is given, and what the new id has afterwards
        for ((old, new, given, left) in listOf(listOf(-1, 1, -1, 1), listOf(-1, 1, 1, 1), listOf(1, -1, 1, -1), listOf(0, -1, 1, -1), listOf(-1, 0, 1, -1))) {
            for (seen in listOf(false, true)) for (sends in listOf(true, false)) {
                feelings.clear(); merged.clear(); refusedTokens.clear()
                fake.signIn("alice"); listens.value = listener("alice")
                feelings["alice song"] = old; feelings["alice new"] = new
                merge()
                val dir = tmp.newFolder()
                val ratings = sheet(dir)
                if (!sends) refusedTokens += "alice-1"
                val hold = Held(if (seen) "ws/2/recording" else "recording").also { held = it }
                val reading = launch { ratings.refresh(song) }
                hold.answered.await()
                if (seen) ratings.until { it.feeling == old }
                val what = "$old $new $given seen=$seen sends=$sends"
                val gives = !seen || given != old
                if (gives) ratings.feel(song, given)
                held = null
                hold.go.complete(Unit); reading.join()
                assertEquals("$what is still shown", if (gives) given else new, ratings.now(moved).feeling)
                refusedTokens.clear(); listens.value = listener("alice", "alice-${if (sends) 1 else 2}")
                ratings.correct(moved, third)
                ratings.refresh(third)
                ratings.allSent()
                ratings.kill()
                // what still waits for the old id only shows after a restart
                open(dir).run { untilSent(song); kill() }
                assertEquals(what, listOf(0, left, if (gives) given else null), listOf("song", "new", "third").map { feelings["alice $it"] })
            }
        }
    }

    // the website puts the wrong and the right one together
    @Test fun aVersionThatIsTheSameSongByNowKeepsWhatWasGiven() = test {
        listens.value = listener("alice")
        for (sends in listOf(true, false)) {
            stars.clear(); feelings.clear(); merged.clear()
            stars["alice song"] = 2
            sendStars.value = true
            val ratings = sheet(tmp.newFolder())
            ratings.refresh(song)
            ratings.rate(song, 4)
            ratings.allSent()
            merge("other", "song")
            sendStars.value = sends
            runCurrent()
            ratings.correct(song, other)
            ratings.refresh(other)
            assertEquals("$sends", listOf(4, 4), listOf(song, other).map { ratings.now(it).stars })
            if (!sends) {
                ratings.correct(other, third)
                ratings.refresh(third)
                sendStars.value = true
            }
            ratings.allSent()
            assertEquals("$sends", if (sends) mapOf("alice song" to 4) else mapOf("alice song" to 2, "alice third" to 4), stars.toMap())
            ratings.kill()
        }
    }

    // accounts

    @Test fun signingOutForgetsWhatBelongsToThatServiceOnly() = test {
        listens.value = listener("alice")
        average["song"] = CommunityRating(4f, 2)
        val ratings = open()
        runCurrent()
        ratings.find(subject)
        ratings.refresh(song)
        ratings.rate(song, 4); ratings.feel(song, 1)
        ratings.untilSent()
        online = false
        ratings.rate(other, 5); ratings.feel(other, -1)
        fake.signOut()
        runCurrent()
        assertEquals(RatingAccounts(listenBrainz = "alice"), ratings.accounts.value)
        assertEquals(RatingState(feeling = 1, community = CommunityRating(4f, 2)), ratings.now())
        assertEquals(RatingState(feeling = -1, feelingWaiting = true), ratings.now(other))
        listens.value = ListenBrainzAccount(username = "alice")
        runCurrent()
        assertEquals(RatingAccounts(), ratings.accounts.value)
        assertEquals(RatingState(), ratings.now(other))
        assertEquals(song, ratings.known(subject))
        ratings.kill()

        online = true
        sent.clear()
        fake.signIn("alice"); listens.value = listener("alice")
        val again = open()
        runCurrent()
        assertEquals(RatingState(community = CommunityRating(4f, 2)), again.now())
        assertEquals(RatingState(), again.now(other))
        again.rate(album, 1); again.untilSent(album)
        again.feel(song, 1); again.untilSent()
        assertEquals("nothing from before came back", listOf("alice album=1", "alice song:1"), sent)
        assertEquals(song, again.known(subject))
    }

    @Test fun ratingsNeverLandOnAnotherProfile() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.rate(song, 5); ratings.rate(other, 4); ratings.feel(song, 1); ratings.feel(other, -1)
        ratings.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        fake.signIn("bob"); listens.value = listener("bob")
        runCurrent()
        assertEquals(RatingAccounts("bob", "bob"), ratings.accounts.value)
        assertEquals(RatingState(), ratings.now())
        ratings.rate(song, 1); ratings.feel(song, -1)
        ratings.untilSent()
        assertEquals(setOf("bob song=1", "bob song:-1"), sent.toSet())
    }

    @Test fun aNameWithADotlessIIsSomebodyElse() = test {
        login = Login("yildiz"); listens.value = listener("yildiz")
        refusedTokens += "yildiz-1"
        val ratings = open()
        runCurrent()
        ratings.rate(song, 5); ratings.feel(song, 1)
        ratings.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        fake.signIn("y\u0131ld\u0131z", "bob-1"); listens.value = listener("y\u0131ld\u0131z", "bob-1")
        runCurrent()
        assertEquals(RatingState(), ratings.now())
        ratings.rate(other, 1); ratings.feel(other, -1)
        ratings.untilSent(other)
        assertEquals(setOf("bob other=1", "bob other:-1"), sent.toSet())
    }

    @Test fun aTokenOfSomebodyWhoJustSignedInIsNotUsed() = test {
        for (noticed in listOf(false, true)) {
            sent.clear()
            val dir = tmp.newFolder()
            online = false
            login = Login("alice")
            open(dir).run { runCurrent(); rate(song, 5); kill() }
            // bob signs in right when a token for alice is asked for
            lateinit var late: Run
            login = object : MusicBrainzLogin by Login("alice") {
                override val name = MutableStateFlow<String?>("alice")
                override suspend fun token(): String {
                    name.value = "bob"
                    if (noticed) late.accounts.first { it.musicBrainz == "bob" }
                    return "bob-1"
                }
            }
            late = open(dir)
            assertEquals(RatingState(5, starsWaiting = true), late.now())
            online = true
            late.accounts.first { it.musicBrainz == "bob" && !it.musicBrainzRefused }
            assertEquals(RatingState(), late.now())
            late.rate(other, 2)
            late.untilSent(other)
            assertEquals(listOf("bob other=2"), sent)
            late.kill()
        }
    }

    // on real threads, where a switch can come at any moment of a send
    @Test fun switchingAccountsAllTheTimeMixesNothingUp() = runBlocking<Unit> {
        val account = MutableStateFlow("alice")
        login = object : MusicBrainzLogin by Login("alice") {
            override val name = account
            override suspend fun token() = account.value + "-1"
        }
        listens.value = listener("alice")
        val job = SupervisorJob()
        val ratings = RatingCenter(tmp.root, CoroutineScope(Dispatchers.Default + job), login, listener, lookUp, { _, _ -> null }, { MusicBrainzRatings(http, it) {} }, ListenBrainzClient(http), feelingPauseMs = 0)
        repeat(150) { round ->
            val alice = round % 2 == 0
            val name = if (alice) "alice" else "bob"
            account.value = name; listens.value = listener(name)
            ratings.accounts.first { it.musicBrainz == name && it.listenBrainz == name }
            // each of them only ever gives their own
            repeat(3) { ratings.rate(song.copy(mbid = "s$it"), if (alice) 1 else 5); ratings.feel(song.copy(mbid = "s$it"), if (alice) 1 else -1) }
            if (round % 5 == 0) repeat(3) { ratings.untilSent(song.copy(mbid = "s$it")) }
        }
        repeat(3) { ratings.untilSent(song.copy(mbid = "s$it")) }
        job.cancelAndJoin()
        assertEquals(setOf(1, 5), stars.values.toSet())
        assertEquals(emptyMap<String, Int>(), (stars + feelings.mapKeys { "${it.key} feeling" }).filter { (whose, value) -> (value > 1 || value < 0) != whose.startsWith("bob") })
        assertEquals(emptyList<String>(), sent.filter { it.startsWith("alice") && ("=5" in it || ":-1" in it) || it.startsWith("bob") && ("=1" in it || ":1" in it) })
    }

    // a rating given now would be one of alice's under bob's name
    @Test fun nobodyRatesWhileTheAccountChanges() = runBlocking<Unit> {
        online = false
        val job = SupervisorJob()
        val ratings = RatingCenter(tmp.root, CoroutineScope(Dispatchers.Default + job), login, listener, lookUp, { _, _ -> null }, { MusicBrainzRatings(http, it) {} }, ListenBrainzClient(http))
        ratings.accounts.first { it.musicBrainz == "alice" }
        ratings.rate(other, 3)
        // the disk takes a moment
        synchronized(ratings.saved.part("writer")) {
            fake.signIn("bob")
            Thread.sleep(300)
            ratings.rate(song, 5)
        }
        ratings.accounts.first { it.musicBrainz == "bob" }
        assertEquals(listOf(RatingState(), RatingState()), listOf(ratings.now(), ratings.now(other)))
        job.cancelAndJoin()
    }

    @Test fun aTokenOfSomebodyWhoIsGoneAgainIsNotUsed() = test {
        online = false
        open().run { runCurrent(); rate(song, 5); kill() }
        // bob comes and goes while a token for alice is asked for
        lateinit var late: Run
        val back = CompletableDeferred<Unit>()
        login = object : MusicBrainzLogin by Login("alice") {
            override val name = MutableStateFlow<String?>("alice")
            override suspend fun token(): String {
                if (back.isCompleted) return "alice-1"
                for (who in listOf("bob", "alice")) { name.value = who; late.accounts.first { it.musicBrainz == who } }
                back.complete(Unit)
                return "bob-1"
            }
        }
        late = open()
        online = true
        back.await()
        late.rate(other, 2)
        late.untilSent(other)
        assertEquals(listOf("alice other=2"), sent)
    }

    @Test fun theSamePersonSigningInAgainSendsWhatWaited() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.rate(song, 5); ratings.feel(song, 1)
        assertEquals(RatingAccounts("alice", "alice", true, true), ratings.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused })
        assertEquals(RatingState(5, 1, starsWaiting = true, feelingWaiting = true), ratings.now())
        assertTrue(sent.isEmpty())
        // also when it takes until the next start, and whatever way the name is written
        ratings.kill()
        val again = open()
        again.accounts.first { it.musicBrainzRefused && it.listenBrainzRefused }
        fake.signIn("Alice", "alice-2"); listens.value = listener("Alice", "alice-2")
        assertEquals(RatingState(5, 1), again.untilSent())
        assertEquals(setOf("alice song=5", "alice song:1"), sent.toSet())
        assertEquals(RatingAccounts("Alice", "Alice"), again.accounts.first { !it.musicBrainzRefused && !it.listenBrainzRefused })
    }

    @Test fun aNewTokenForTheSameNameIsTriedAtOnce() = test {
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.rate(song, 5)
        ratings.accounts.first { it.musicBrainzRefused }
        fake.signIn("alice", "alice-2")
        ratings.untilSent()
        assertEquals(listOf("alice song=5"), sent)
        ratings.accounts.first { !it.musicBrainzRefused }
    }

    // metabrainz.org gives out a new token and musicbrainz.org turns that away too
    @Test fun signingInAgainCountsAlsoWhenTheLoginItselfWasNeverRefused() = test {
        login = object : MusicBrainzLogin by Login("alice") {
            override suspend fun token() = "alice-1"
            override suspend fun tokenRefused(token: String) = Unit
        }
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.rate(song, 5)
        ratings.accounts.first { it.musicBrainzRefused }
        assertFalse(login.refused.value)
        // while they are switched off nothing is sent that would tell
        sendStars.value = false
        refusedTokens.clear()
        ratings.center.signedIn()
        ratings.accounts.first { !it.musicBrainzRefused }
        assertTrue(sent.isEmpty())
        sendStars.value = true
        ratings.untilSent()
        assertEquals(listOf("alice song=5"), sent)
    }

    @Test fun openingTheSheetTriesARefusedLoginOnceMore() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        refusedTokens += "alice-1"
        ratings.feel(song, 1)
        ratings.accounts.first { it.listenBrainzRefused }
        refusedTokens.clear()
        ratings.refresh(other)
        ratings.untilSent()
        ratings.accounts.first { !it.listenBrainzRefused }
        assertEquals(listOf("alice song:1"), sent)
    }

    // starting

    private suspend fun TestScope.offlineRatings() {
        online = false
        login = Login("alice"); listener = MutableStateFlow(listener("alice"))
        open().run { runCurrent(); find(subject); rate(song, 4); feel(song, 1); kill() }
    }
    private val waiting = RatingState(4, 1, starsWaiting = true, feelingWaiting = true)

    @Test fun settingsThatAreNotReadYetAreNoSigningOut() = test {
        offlineRatings()
        val names = MutableSharedFlow<String?>(replay = 1)
        val account = MutableSharedFlow<ListenBrainzAccount>(replay = 1)
        login = object : MusicBrainzLogin by Login("alice") { override val name = names }
        listener = account
        online = true
        val ratings = open()
        advanceTimeBy(3_600_000)
        assertEquals(RatingAccounts("alice", "alice"), ratings.accounts.value)
        assertEquals(waiting, ratings.now())
        assertTrue(sent.isEmpty())
        names.emit("alice"); account.emit(listener("alice"))
        ratings.untilSent()
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    @Test fun anEmptyAccountForAMomentAtTheStartDeletesNothing() = test {
        offlineRatings()
        login = Login(null); listener = MutableStateFlow(ListenBrainzAccount())
        val ratings = open()
        advanceTimeBy(5_000)
        assertEquals(RatingAccounts(), ratings.accounts.value)
        assertEquals("nobody is signed in, as far as anybody can tell", RatingState(), ratings.now())
        online = true
        fake.signIn("alice"); listens.value = listener("alice")
        runCurrent()
        assertEquals(RatingState(4, 1), ratings.untilSent())
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    // a keyring that stayed locked, or a settings file windows couldn't open once
    @Test fun signInsThatCantBeReadForOneStartOnlyHideTheRatings() = test {
        offlineRatings()
        login = Login(null); listener = MutableStateFlow(ListenBrainzAccount(username = "alice"))
        val without = open()
        advanceTimeBy(3_600_000)
        assertEquals(RatingAccounts(), without.accounts.value)
        assertEquals(RatingState(), without.now())
        without.rate(other, 1); without.feel(other, 1)
        without.kill()
        online = true
        login = Login("alice"); listener = MutableStateFlow(listener("alice"))
        val again = open()
        assertEquals(waiting, again.now())
        assertEquals(RatingState(4, 1), again.untilSent())
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    @Test fun signingOutAfterSuchAStartStillDeletes() = test {
        offlineRatings()
        login = Login(null); listener = MutableStateFlow(ListenBrainzAccount())
        val ratings = open()
        runCurrent()
        fake.signIn("alice"); listens.value = listener("alice")
        runCurrent()
        assertEquals(waiting, ratings.now())
        fake.signOut(); listens.value = ListenBrainzAccount()
        runCurrent()
        assertEquals(Ratings.Saved(matched = ratings.center.saved.saved.value.matched), ratings.center.saved.saved.value)
        ratings.kill()
        assertEquals(listOf("[]", "[]"), QUEUES.map { File(tmp.root, it).readText() })
    }

    @Test fun somebodyElseSigningInAfterAKilledSignOutGetsNothing() = test {
        for (seenOut in listOf(false, true)) {
            sent.clear()
            offlineRatings()
            login = Login(if (seenOut) null else "bob"); listener = MutableStateFlow(if (seenOut) ListenBrainzAccount() else listener("bob"))
            online = true
            val ratings = open()
            runCurrent()
            if (seenOut) { fake.signIn("bob"); listens.value = listener("bob"); runCurrent() }
            assertEquals(RatingState(), ratings.now())
            assertEquals(song, ratings.known(subject))
            ratings.rate(other, 3); ratings.feel(other, -1)
            ratings.untilSent(other)
            assertEquals(setOf("bob other=3", "bob other:-1"), sent.toSet())
            ratings.kill()
        }
    }

    @Test fun aDiskThatWasFullAtTheSignInCostsNothingLater() = test {
        for (before in listOf(null, "alice")) {
            sent.clear(); stars.clear()
            online = false
            login = Login(before)
            val dir = tmp.newFolder()
            val ratings = open(dir)
            runCurrent()
            ratings.center.flushNow()
            // nothing can be written to a folder that isn't there
            val away = File(tmp.root, "away $before")
            assertTrue(dir.renameTo(away))
            fake.signIn("bob")
            runCurrent()
            ratings.rate(song, 4)
            assertFalse(ratings.center.flushNow())
            assertTrue(away.renameTo(dir))
            ratings.rate(other, 2)
            ratings.kill()
            online = true
            val again = open(dir)
            assertEquals(RatingState(4, starsWaiting = true), again.now())
            again.untilSent(); again.untilSent(other)
            assertEquals(mapOf("bob song" to 4, "bob other" to 2), stars.toMap())
            again.kill()
        }
    }

    // a killed app would show it as given, or give what waits to the next person
    @Test fun nothingIsSavedBeforeTheQueuesAre() = test {
        online = false
        sendStars.value = false
        val ratings = open()
        runCurrent()
        assertTrue(ratings.center.flushNow())
        val file = File(tmp.root, "ratings.json")
        val before = file.readText()
        // a folder with something in it can't be replaced by a file
        val inTheWay = File(tmp.root, QUEUES[0]).apply { delete(); File(this, "in the way").mkdirs() }
        ratings.rate(song, 4)
        assertFalse(ratings.center.saved.flushNow())
        assertEquals(before, file.readText())
        fake.signIn("bob")
        runCurrent()
        assertEquals("bob", ratings.accounts.value.musicBrainz)
        assertEquals(before, file.readText())
        inTheWay.deleteRecursively()
        assertTrue(ratings.center.saved.flushNow())
        assertTrue("bob" in file.readText())
        assertEquals("[]", File(tmp.root, QUEUES[0]).readText())
    }

    // killed between the two files of a rating

    @Test fun whatOnlyTheQueueStillKnowsIsShownAndStays() = test {
        listens.value = listener("alice")
        File(tmp.root, "ratings.json").writeText("""{"stars":{"song":2},"feelings":{"song":1},"musicBrainz":"alice","listenBrainz":"alice"}""")
        File(tmp.root, QUEUES[0]).writeText("""[{"kind":"SONG","mbid":"song","value":4}]""")
        File(tmp.root, QUEUES[1]).writeText("""[{"kind":"SONG","mbid":"song","value":-1}]""")
        val ratings = open()
        assertEquals(RatingState(4, -1, starsWaiting = true, feelingWaiting = true), ratings.now())
        assertEquals(RatingState(4, -1), ratings.untilSent())
        ratings.kill()
        assertEquals(RatingState(4, -1), open().now())
        assertEquals(listOf(4, -1), listOf(stars["alice song"], feelings["alice song"]))
    }

    @Test fun ratingsOfNobodyInParticularAreNotSent() = test {
        offlineRatings()
        File(tmp.root, "ratings.json").writeText("broken")
        online = true
        val ratings = open()
        runCurrent()
        ratings.rate(other, 3); ratings.feel(other, -1)
        ratings.untilSent(other)
        assertEquals(setOf("alice other=3", "alice other:-1"), sent.toSet())
    }

    @Test fun ratingsFromABackupWaitForTheirOwner() = test {
        listens.value = listener("alice")
        val old = open(tmp.newFolder())
        runCurrent()
        old.find(subject); old.rate(song, 4); old.feel(song, 1)
        old.untilSent()
        val backup = old.center.saved.exportBackup(null)!!
        old.kill()
        for (name in listOf("bob", "alice")) {
            sent.clear()
            val dir = tmp.newFolder()
            login = Login(null); listens.value = ListenBrainzAccount()
            open(dir).run { runCurrent(); center.saved.restoreBackup(backup); kill() }
            // still there after a while without an account
            val ratings = open(dir)
            advanceTimeBy(60_000)
            assertEquals(RatingAccounts(), ratings.accounts.value)
            assertEquals(RatingState(), ratings.now())
            fake.signIn(name); listens.value = listener(name)
            runCurrent()
            assertEquals(name, if (name == "alice") RatingState(4, 1) else RatingState(), ratings.now())
            assertEquals(song, ratings.known(subject))
            ratings.kill()
            assertTrue("a backup is not sent", sent.isEmpty())
        }
    }

    // a login whose name couldn't be read yet

    @Test fun aLoginWithoutANameIsNotConnectedAndAsksForItAgain() = test {
        login = Login("")
        val ratings = open()
        advanceTimeBy(300_000)
        assertEquals(RatingAccounts(), ratings.accounts.value)
        ratings.rate(song, 4)
        assertEquals(RatingState(), ratings.now())
        fake.token = "alice-1"; fake.lateName = "alice"
        ratings.accounts.first { it.musicBrainz == "alice" }
        ratings.rate(other, 2)
        ratings.untilSent(other)
        assertEquals(listOf("alice other=2"), sent)
    }

    @Test fun nobodyGetsOrSeesTheStarsOfTheLastPersonWithoutAName() = test {
        for (name in listOf("alice", "bob")) for (refused in listOf(false, true)) {
            sent.clear(); stars.clear()
            val dir = tmp.newFolder()
            login = Login("alice")
            refusedTokens += "alice-1"
            val ratings = open(dir)
            runCurrent()
            ratings.rate(song, 4)
            // her login ended, and somebody connects again
            ratings.accounts.first { it.musicBrainzRefused }
            fake.signIn("", "$name-2")
            advanceTimeBy(3_600_000)
            ratings.refresh(song)
            assertEquals(RatingAccounts(), ratings.accounts.value)
            assertEquals(RatingState(), ratings.now())
            ratings.rate(song, 1); ratings.rate(other, 1)
            if (refused) { fake.refused.value = true; runCurrent() }
            assertTrue(sent.isEmpty())
            fake.signIn(name, "$name-3")
            runCurrent()
            ratings.rate(album, 3)
            ratings.untilSent(album); ratings.untilSent()
            assertEquals(if (name == "alice") mapOf("alice song" to 4, "alice album" to 3) else mapOf("bob album" to 3), stars.toMap())
            ratings.kill()
        }
    }

    @Test fun aBackupSaysWhoseItIsAlsoWithoutAName() = test {
        val old = open(tmp.newFolder())
        runCurrent()
        old.rate(song, 5)
        old.untilSent()
        val backup = old.center.saved.exportBackup(null)!!
        old.kill()
        login = Login("")
        val ratings = open()
        runCurrent()
        ratings.rate(other, 2)
        assertNull(ratings.center.saved.exportBackup(null))
        ratings.center.saved.restoreBackup(backup)
        assertEquals(RatingState(), ratings.now())
        fake.signIn("bob")
        runCurrent()
        assertEquals("bob", ratings.accounts.value.musicBrainz)
        assertEquals(RatingState(), ratings.now())
    }

    // the store takes the name as the backup has it
    @Test fun aBackupThatWritesTheNameInAnotherWayStopsNothing() = test {
        listens.value = listener("alice")
        val ratings = open()
        runCurrent()
        ratings.center.saved.restoreBackup("""{"stars":{"album":3},"musicBrainz":"Alice","listenBrainz":"Alice"}""")
        ratings.rate(song, 4); ratings.feel(song, 1)
        assertEquals(RatingState(4, 1), ratings.untilSent())
        assertEquals(setOf("alice song=4", "alice song:1"), sent.toSet())
    }

    // all of it

    @Test fun fromAnUnknownSongToARatingThatIsSentAndReadBack() = test {
        listens.value = listener("alice")
        average["song"] = CommunityRating(3.5f, 4)
        val first = open()
        runCurrent()
        assertNull(first.known(subject))
        online = false
        lookUp = { if (online) RatingMatch.Unclear(listOf(other, song)) else RatingMatch.Unreachable }
        assertEquals(RatingMatch.Unreachable, first.find(subject))
        online = true
        val options = (first.find(subject) as RatingMatch.Unclear).options
        first.choose(subject, options.last())
        val target = first.known(subject)!!
        first.refresh(target)
        assertEquals(RatingState(community = CommunityRating(3.5f, 4)), first.now(target))

        online = false
        first.rate(target, 3); first.rate(target, 4); first.feel(target, 1)
        first.rate(album, 5)
        assertEquals(RatingState(4, 1, true, true, CommunityRating(3.6f, 5)), first.now(target))
        first.kill()

        val second = open()
        runCurrent()
        assertEquals(target, (second.find(subject) as RatingMatch.Found).target)
        second.refresh(target)
        assertEquals(RatingState(4, 1, true, true, CommunityRating(3.6f, 5)), second.now(target))
        assertTrue(sent.isEmpty())
        online = true
        second.untilSent(target); second.untilSent(album)
        assertEquals(mapOf("alice song" to 4, "alice album" to 5), stars.toMap())
        assertEquals(mapOf("alice song" to 1), feelings.toMap())

        // changed on the website, and somebody else rated it too
        stars["alice song"] = 2; feelings["alice song"] = -1; average["song"] = CommunityRating(3f, 5)
        second.refresh(target)
        assertEquals(RatingState(2, -1, community = CommunityRating(3f, 5)), second.now(target))
        second.rate(target, 0)
        second.untilSent(target)
        second.refresh(target)
        assertEquals(RatingState(0, -1, community = CommunityRating(3f, 5)), second.now(target))
        assertEquals(0, stars["alice song"])
        second.kill()

        val third = open()
        assertEquals(RatingState(0, -1, community = CommunityRating(3f, 5)), third.now(target))
        assertEquals(RatingState(5), third.now(album))
        assertEquals("looked up twice before the pick and never after", 2, lookups.size)
    }

    private companion object {
        val QUEUES = listOf("musicbrainz_stars.json", "listenbrainz_feelings.json")
        val RATED = Regex("""id="([^"]+)"><user-rating>(\d+)""")
    }
}
