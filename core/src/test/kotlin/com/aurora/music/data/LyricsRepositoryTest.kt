package com.aurora.music.data

import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LyricsRepositoryTest {
    private val song = Song("song", "FRIDAY", "First, Second & Third", "Album", "", 180)
    private fun result(artist: String, title: String = "friday", synced: Boolean = true, seconds: Int = 180, timed: String = "[00:01.00]Found lyrics") = Gson().toJson(mapOf(
        "trackName" to title, "artistName" to artist, "duration" to seconds,
        "syncedLyrics" to if (synced) timed else null,
        "plainLyrics" to "Plain lyrics",
    ))

    private fun repository(
        calls: MutableList<HttpUrl>, separators: ArtistSeparators = ArtistSeparators(),
        backend: MediaBackend? = null, enabled: Boolean = true,
        clock: () -> Long = System::currentTimeMillis, onFound: (Song, Lyrics) -> Unit = { _, _ -> },
        respond: (HttpUrl) -> String? = { null },
    ): LyricsRepository {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request.url
            val body = respond(request.url)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (body != null || request.url.encodedPath.endsWith("search")) 200 else 404).message("Fixture")
                .body((body ?: if (request.url.encodedPath.endsWith("search")) "[]" else "{}").toResponseBody()).build()
        }.build()
        return LyricsRepository({ backend }, { enabled }, { separators }, http, clock = clock, onFound = onFound)
    }
    private fun List<HttpUrl>.getArtists() = filter { it.encodedPath.endsWith("get") }.map { it.queryParameter("artist_name") }

    @Test fun fullCreditMatchAvoidsAllFallbackRequests() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { result(song.artist) }.lyricsFor(song)
        assertTrue(lyrics!!.synced)
        assertEquals(1, calls.size)
        assertEquals(listOf(song.artist), calls.getArtists())
    }

    @Test fun lyricsAreThereBeforeTheyAreSaved() = runBlocking {
        val go = CountDownLatch(1)
        val saved = CompletableDeferred<Song>()
        val repository = repository(mutableListOf(), onFound = { found, _ -> go.await(20, TimeUnit.SECONDS); saved.complete(found) }) { result(song.artist) }
        try { assertNotNull(withTimeoutOrNull(15_000) { repository.lyricsFor(song) }) } finally { go.countDown() }
        assertEquals(song, withTimeout(20_000) { saved.await() })
    }

    @Test fun failedFullCreditSearchTriesPrimaryThenEveryCollaboratorAndStopsOnMatch() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            if (url.queryParameter("artist_name") == "Second" && url.encodedPath.endsWith("search"))
                "[${result("sEcOnD")}]" else null
        }.lyricsFor(song)
        assertEquals("Found lyrics", lyrics!!.lines.single().text)
        assertEquals(listOf(song.artist, "First", "Second"), calls.getArtists())
        assertEquals(listOf(song.artist, "First", "Second"), calls.filter { it.queryParameter("track_name") != null }
            .map { it.queryParameter("artist_name") }.distinct())
        assertTrue(calls.filter { it.queryParameter("track_name") != null }.all { it.queryParameter("track_name") == song.title })
        assertTrue(calls.none { it.queryParameter("artist_name") == "Third" })
    }

    @Test fun lastArtistIsTriedWhenOthersHaveNoLyrics() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            if (url.queryParameter("artist_name") == "Third") result("Third") else null
        }.lyricsFor(song)
        assertNotNull(lyrics)
        assertEquals(listOf(song.artist, "First", "Second", "Third"), calls.getArtists())
    }

    @Test fun mixedSeparatorsAndDuplicateCreditsPreserveOrder() = runBlocking {
        val credit = "Lead, Guest; Other / Singer & Rapper feat. Feature ft Friend featuring Last + Extra | Final x Duo × End, LEAD"
        val calls = mutableListOf<HttpUrl>()
        assertNull(repository(calls).lyricsFor(song.copy(artist = credit)))
        assertEquals(listOf(credit, "Lead", "Guest", "Other", "Singer", "Rapper", "Feature", "Friend", "Last", "Extra", "Final", "Duo", "End"), calls.getArtists())
    }

    @Test fun bandNamePunctuationAndDisabledSeparatorsArePreserved() = runBlocking {
        for (credit in listOf("AC/DC", "R&B", "Within Temptation")) {
            val calls = mutableListOf<HttpUrl>()
            repository(calls).lyricsFor(song.copy(artist = credit))
            assertEquals(listOf(credit), calls.getArtists())
        }
        val rules = ArtistSeparators(ArtistSeparators.defaults().map {
            if (it.text in listOf(",", "&")) it.copy(match = SeparatorMatch.OFF) else it
        } + ArtistSeparator("vs.", SeparatorMatch.WORD))
        val calls = mutableListOf<HttpUrl>()
        repository(calls, rules).lyricsFor(song.copy(artist = "Earth, Wind & Fire vs. Guest"))
        assertEquals(listOf("Earth, Wind & Fire vs. Guest", "Earth, Wind & Fire", "Guest"), calls.getArtists())
    }

    @Test fun wrongTitlesAndSubstringArtistsAreRejectedBeforeTryingNextArtist() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            when {
                url.encodedPath.endsWith("search") -> "[${result("First", "Wrong song")},${result("First Aid Kit")}]"
                url.queryParameter("artist_name") == "Second" -> result("Second")
                else -> null
            }
        }.lyricsFor(song)
        assertNotNull(lyrics)
        assertEquals(listOf(song.artist, "First", "Second"), calls.getArtists())
    }

    @Test fun unicodeTitlesAndArtistsDoNotCollapseToEmptyMatches() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            when {
                url.encodedPath.endsWith("search") -> "[${result("Другой", "НОЧЬ")},${result("Первый", "ДЕНЬ")}]"
                url.queryParameter("artist_name") == "Второй" -> result("вТоРоЙ", "Ночь")
                else -> null
            }
        }.lyricsFor(song.copy(title = "НОЧЬ", artist = "Первый, Второй"))
        assertNotNull(lyrics)
        assertEquals(listOf("Первый, Второй", "Первый", "Второй"), calls.getArtists())
    }

    @Test fun plainLyricsRemainAvailableButSyncedCollaboratorLyricsWin() = runBlocking {
        for (withSynced in listOf(false, true)) {
            val calls = mutableListOf<HttpUrl>()
            val lyrics = repository(calls) { url ->
                when {
                    !url.encodedPath.endsWith("get") -> null
                    url.queryParameter("artist_name") == song.artist -> result(song.artist, synced = false)
                    withSynced && url.queryParameter("artist_name") == "Second" -> result("Second")
                    else -> null
                }
            }.lyricsFor(song)
            assertEquals(withSynced, lyrics!!.synced)
        }
    }

    @Test fun theTimesOfAnotherTakeAreNotUsed() = runBlocking {
        val live = result(song.artist, seconds = 260)
        fun lyrics(vararg entries: String, of: Song = song) = runBlocking {
            repository(mutableListOf()) { url -> if (url.encodedPath.endsWith("search")) entries.joinToString(",", "[", "]") else null }.lyricsFor(of)!!
        }
        val words = lyrics(live)
        assertFalse(words.synced)
        assertEquals("Plain lyrics", words.lines.single().text)
        val onlyTimed = Gson().toJson(mapOf("trackName" to song.title, "artistName" to song.artist, "duration" to 260, "syncedLyrics" to "[00:02.00]Two\n[00:01.00]One"))
        assertEquals(listOf("One", "Two") to false, lyrics(onlyTimed).let { it.lines.map { line -> line.text } to it.synced })
        assertTrue("the take that fits wins", lyrics(live, result(song.artist, seconds = 185)).synced)
        assertTrue("nothing to compare with", lyrics(live, of = song.copy(durationSec = 0)).synced)
    }

    @Test fun anEntryThatCannotBeReadDoesNotHideTheNextOne() = runBlocking {
        val lyrics = repository(mutableListOf()) { url ->
            if (url.encodedPath.endsWith("search")) "[${result(song.artist, timed = "[00:01.00]".repeat(5_000))},${result(song.artist, seconds = 182)}]" else null
        }.lyricsFor(song)
        assertEquals("Found lyrics", lyrics!!.lines.single().text)
    }

    @Test fun anUploadIsFoundByTheArtistAndTitleItsNameCarries() = runBlocking {
        val upload = song.copy(title = "KAYTRANADA - GLOWED UP (feat. Anderson .Paak)", artist = "SomeChannel")
        val calls = mutableListOf<HttpUrl>()
        val found = repository(calls) { url ->
            if (url.encodedPath.endsWith("get") && url.queryParameter("artist_name") == "KAYTRANADA" && url.queryParameter("track_name") == "GLOWED UP") result("KAYTRANADA", "GLOWED UP") else null
        }.lyricsFor(upload)
        assertTrue(found!!.synced)
        assertEquals("the plain reading comes first", "SomeChannel", calls.getArtists().first())

        calls.clear()
        assertNotNull(repository(calls) { result("SomeChannel", upload.title) }.lyricsFor(upload))
        assertEquals("and is enough when it finds something", listOf("SomeChannel"), calls.getArtists())

        calls.clear()
        repository(calls) { throw UnknownHostException("lrclib.net") }.lyricsFor(upload)
        assertEquals("a dead host is asked once", 1, calls.size)
    }

    @Test fun wordsVideoSitesPutInBracketsAreNoPartOfTheTitle() = runBlocking {
        for (noise in listOf("(Official Video)", "[Official Audio]", "(Lyrics)", "[Lyric Video]", "(Music Video)", "(Visualizer)")) {
            val lyrics = repository(mutableListOf()) { url -> if (url.queryParameter("track_name") == "FRIDAY") result("First") else null }.lyricsFor(song.copy(title = "FRIDAY $noise"))
            assertNotNull(noise, lyrics)
        }
        val calls = mutableListOf<HttpUrl>()
        repository(calls).lyricsFor(song.copy(title = "Video Killed the Radio Star", artist = "First"))
        assertEquals(setOf("Video Killed the Radio Star"), calls.mapNotNull { it.queryParameter("track_name") }.toSet())
    }

    @Test fun cleanedTitleIsRetriedForSecondaryArtist() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            if (url.queryParameter("artist_name") == "Second" && url.queryParameter("track_name") == "FRIDAY") result("Second") else null
        }.lyricsFor(song.copy(title = "FRIDAY (Remastered)"))
        assertNotNull(lyrics)
        assertTrue(calls.any { it.queryParameter("artist_name") == "Second" && it.queryParameter("track_name") == "FRIDAY (Remastered)" })
    }

    @Test fun diacriticsDoNotRejectTheSameArtistAndTrack() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val lyrics = repository(calls) { url ->
            if (url.queryParameter("artist_name") == "Beyoncé") result("BEYONCE", "Deja Vu") else null
        }.lyricsFor(song.copy(title = "DÉJÀ VU", artist = "Beyoncé, Guest"))
        assertNotNull(lyrics)
        assertEquals(listOf("Beyoncé, Guest", "Beyoncé"), calls.getArtists())
    }

    @Test fun disablingFeatureSeparatorDoesNotReintroduceItsUndottedAlias() = runBlocking {
        val rules = ArtistSeparators(ArtistSeparators.defaults().map {
            if (it.text == "feat.") it.copy(match = SeparatorMatch.OFF) else it
        })
        val calls = mutableListOf<HttpUrl>()
        repository(calls, rules).lyricsFor(song.copy(artist = "Lead feat. Guest"))
        assertEquals(listOf("Lead feat. Guest"), calls.getArtists())
    }

    @Test fun disabledLookupAndSyncedServerLyricsSkipLrcLib() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        assertNull(repository(calls, enabled = false).lyricsFor(song))
        val server = Lyrics(listOf(LyricLine(0, "Server lyrics")), true, "Server")
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            if (method.name == "sourceType") ServerType.SUBSONIC else { check(method.name == "serverLyrics"); server }
        } as MediaBackend
        assertEquals(server, repository(calls, backend = backend).lyricsFor(song))
        assertTrue(calls.isEmpty())
    }

    @Test fun cancellationDoesNotContinueThroughArtistFallbacks() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        try {
            repository(calls) { throw CancellationException("Track changed") }.lyricsFor(song)
            fail("Cancellation swallowed")
        } catch (_: CancellationException) { }
        assertEquals(1, calls.size)
    }

    private val serverLyrics = Lyrics(listOf(LyricLine(0, "Server lyrics")), true, "Server")
    private fun serverBackend(answer: () -> Lyrics?) =
        Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            if (method.name == "sourceType") ServerType.SUBSONIC else answer()
        } as MediaBackend
    private fun serverOnly(backend: () -> MediaBackend) =
        LyricsRepository(backend, { false }, orderProvider = { listOf("server") })

    @Test fun hitsAreRememberedPerProviderUntilTheBackendChanges() = runBlocking {
        var asks = 0
        var backend = serverBackend { asks++; serverLyrics }
        val repo = serverOnly { backend }
        assertEquals(serverLyrics, repo.lyricsFor(song))
        assertEquals(serverLyrics, repo.lyricsFor(song))
        assertEquals(1, asks)
        repo.lyricsFor(song.copy(playbackSource = PlaybackSourceIdentity(providerId = "other")))
        assertEquals(2, asks)
        backend = serverBackend { asks++; serverLyrics }
        repo.lyricsFor(song)
        assertEquals(3, asks)
    }

    @Test fun theOffsetAServerSendsMovesItsLines() = runBlocking {
        MockWebServer().use { server ->
            fun lyrics(offset: String) = runBlocking {
                server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":true,$offset"line":[{"start":10000,"value":"Hi"}]}]}}}"""))
                val session = Session(server.url("/").toString().trimEnd('/'), "listener", "salt", "token", ServerType.SUBSONIC, "user-id")
                SubsonicBackend(SubsonicClient(session), { 0 }, { it }).serverLyrics(song)!!.lines.single().startMs
            }
            assertEquals(10_000L, lyrics(""))
            assertEquals(9_500L, lyrics("\"offset\":500,"))
            assertEquals(10_250L, lyrics("\"offset\":-250,"))
        }
    }

    @Test fun missesAreRememberedForTenMinutes() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        var now = 0L
        val repo = repository(calls, clock = { now })
        assertNull(repo.lyricsFor(song))
        val lookup = calls.size
        now = 10 * 60_000L - 1
        assertNull(repo.lyricsFor(song))
        assertEquals(lookup, calls.size)
        now = 10 * 60_000L
        assertNull(repo.lyricsFor(song))
        assertEquals(lookup * 2, calls.size)
    }

    @Test fun aFailedSourceIsNotRememberedAsAMiss() = runBlocking {
        var down = true
        val backend = serverBackend { if (down) error("Server down"); serverLyrics }
        val repo = serverOnly { backend }
        assertNull(repo.lyricsFor(song))
        down = false
        assertEquals(serverLyrics, repo.lyricsFor(song))
    }

    @Test fun ioFailureStopsLrcLibAndIsNotRemembered() = runBlocking {
        val calls = mutableListOf<HttpUrl>()
        val repo = repository(calls) { throw UnknownHostException("lrclib.net") }
        assertNull(repo.lyricsFor(song))
        assertEquals(1, calls.size)
        assertNull(repo.lyricsFor(song))
        assertEquals(2, calls.size)
    }

    @Test fun aCancelledLookupIsNotRememberedAsAMiss() = runBlocking {
        var asks = 0
        lateinit var job: Job
        val backend = serverBackend { if (++asks == 1) job.cancel(); null }
        val repo = serverOnly { backend }
        job = launch(start = CoroutineStart.LAZY) { repo.lyricsFor(song) }
        job.join()
        assertNull(repo.lyricsFor(song))
        assertEquals(2, asks)
    }

    @Test fun aResultAfterAnEmptySourceExpiresLikeAMiss() = runBlocking {
        var now = 0L
        var serverUp = false
        var asks = 0
        val plain = Lyrics(listOf(LyricLine(-1, "Plain")), false, "Spotify")
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when (method.name) {
                "sourceType" -> ServerType.SUBSONIC
                "serverLyrics" -> { asks++; if (serverUp) serverLyrics else null }
                "catalogueLyrics" -> plain
                else -> null
            }
        } as MediaBackend
        val repo = LyricsRepository({ backend }, { false }, orderProvider = { listOf("server", "spotify") }, clock = { now })
        assertEquals(plain, repo.lyricsFor(song))
        assertEquals(plain, repo.lyricsFor(song))
        assertEquals(1, asks)
        serverUp = true
        now = 10 * 60_000L
        assertEquals(serverLyrics, repo.lyricsFor(song))
        assertEquals(2, asks)
    }
}
