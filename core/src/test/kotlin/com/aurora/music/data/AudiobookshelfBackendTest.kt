package com.aurora.music.data

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AudiobookshelfBackendTest {
    private val book = """{"id":"book1","mediaType":"book","media":{"metadata":{"title":"River","authorName":"A. Writer"},"numTracks":2,"duration":180.5}}"""
    private val bookDetail = """{"id":"book1","mediaType":"book","userMediaProgress":{"libraryItemId":"book1","currentTime":100,"lastUpdate":1000},"media":{
        "metadata":{"title":"River","authors":[{"name":"A. Writer"}]},"duration":180.5,
        "tracks":[{"index":2,"startOffset":60.5,"duration":120,"title":"Two.mp3","contentUrl":"/api/items/book1/file/22"},{"index":1,"startOffset":0,"duration":60.5,"title":"One.mp3","contentUrl":"/api/items/book1/file/11"}],
        "chapters":[{"start":0,"title":"Opening"},{"start":75.25,"title":"Crossing"}]}}"""
    private val show = """{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Backstage","author":"Host"},"numEpisodes":1}}"""
    private val episodeDetail = """{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Backstage","author":"Host"},"episodes":[
        {"id":"episode1","title":"Act One","audioFile":{"ino":"33","duration":65.5,"metadata":{"ext":".m4a"}},"chapters":[{"title":"Guest","start":10}]}
    ]}}"""

    private fun withServer(slow: (RecordedRequest) -> Boolean = { false }, block: suspend (AudiobookshelfBackend, MockWebServer, MutableList<RecordedRequest>) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            val requests = java.util.Collections.synchronizedList(mutableListOf<RecordedRequest>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.add(request)
                    if (request.getHeader("Authorization") != "Bearer test-key") return MockResponse().setResponseCode(401)
                    val response = when (request.requestUrl!!.encodedPath) {
                        "/shelf/api/libraries" -> """{"libraries":[{"id":"books","mediaType":"book"},{"id":"shows","mediaType":"podcast"}]}"""
                        "/shelf/api/libraries/books/items" -> """{"total":1,"results":[$book]}"""
                        "/shelf/api/libraries/shows/items" -> """{"total":1,"results":[$show]}"""
                        "/shelf/api/libraries/books/search" -> """{"book":[{"libraryItem":$book}]}"""
                        "/shelf/api/libraries/shows/search" -> """{"podcast":[],"episodes":[{"libraryItem":{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Backstage","author":"Host"}},"recentEpisode":{"id":"episode1","title":"Act One","audioFile":{"ino":"33","duration":65.5}}}}]}"""
                        "/shelf/api/items/book1" -> bookDetail
                        "/shelf/api/items/show1" -> episodeDetail
                        "/shelf/api/me" -> """{"mediaProgress":[{"libraryItemId":"show1","episodeId":"episode1","currentTime":24,"lastUpdate":2000}]}"""
                        "/shelf/api/items/batch/get" -> """{"libraryItems":[$bookDetail,$episodeDetail]}"""
                        "/shelf/api/me/progress/book1", "/shelf/api/me/progress/show1/episode1" -> return MockResponse()
                        else -> return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setHeader("Content-Type","application/json").setBody(response).apply { if (slow(request)) setHeadersDelay(1_500, TimeUnit.MILLISECONDS) }
                }
            }
            server.start()
            val session = Session(server.url("/shelf").toString(), "reader", "", "test-key", ServerType.AUDIOBOOKSHELF)
            block(AudiobookshelfBackend(session), server, requests)
        }
    }

    @Test fun oneWalkThroughTheSongsListsTheLibraryOnce() = withServer { source, _, requests ->
        fun asked(path: String) = requests.count { it.requestUrl!!.encodedPath == "/shelf/api/$path" }
        val lists = listOf("libraries", "me", "libraries/books/items", "libraries/shows/items")
        val first = source.songsPage(0, 2)
        val second = source.songsPage(2, 2)
        assertEquals(3, (first + second).map { it.id }.distinct().size)
        assertEquals(listOf(1, 1, 1, 1), lists.map(::asked))
        // from the top again, and a book added meanwhile has to show up
        assertEquals(first.map { it.id }, source.songsPage(0, 2).map { it.id })
        assertEquals(listOf(2, 2, 2, 1), lists.map(::asked))
        // a place that was just saved counts for the rest of the walk
        source.setSpokenFinished(first.first().id, true)
        source.songsPage(2, 2)
        assertEquals(listOf(2, 3, 2, 2), lists.map(::asked))
    }

    @Test fun aMergedLibraryGetsWhatASlowServerHasListedByThen() {
        val held = CountDownLatch(1)
        fun wait(request: RecordedRequest) = request.requestUrl!!.encodedPath.endsWith("/shows/items") && !held.await(30, TimeUnit.SECONDS)
        withServer(slow = ::wait) { source, _, _ ->
            assertEquals(listOf("River"), listedByDeadline { source.allAlbums() }.map { it.title })
            coroutineScope {
                launch { delay(800); held.countDown() }
                assertEquals("on its own it takes the time it needs", listOf("River", "Backstage"), source.allAlbums().map { it.title })
            }
        }
    }

    @Test fun showsBooksAndPodcastsAndFindsBooksBySearch() = withServer { source, _, _ ->
        assertEquals(listOf("Audiobooks","Podcasts"), source.home().sections.map { it.title })
        assertEquals(setOf("River","Backstage"), source.allAlbums().map { it.title }.toSet())
        val results = source.search("fixture")
        assertEquals("River", results.albums.single().title)
        assertEquals("Act One",results.songs.single().title)
        assertEquals(3, source.librarySongs(5).size)
        assertEquals(source.librarySongs(5).drop(1).take(1), source.songsPage(1,1))
    }

    @Test fun bookPartsHaveOrderedChaptersAccountScopedUrlsAndAbsoluteProgress() = withServer { source, _, requests ->
        val tracks = source.detail("album","book1")!!.tracks
        assertEquals(2, tracks.size)
        val second = tracks[1]
        assertTrue(tracks.first().streamUrl.contains("/shelf/api/items/book1/file/11?"))
        assertEquals(second.streamUrl, source.streamUrl(second.id, 0, true))
        assertEquals(second.id, source.songFor(second.id)?.id)
        assertFalse((second.streamUrl + second.artworkUrl).contains("test-key"))
        assertEquals("Crossing", second.spokenPart!!.chapters.single().title)
        assertEquals(75_250L, second.spokenPart!!.chapters.single().startMs)
        assertEquals(60_500L, second.spokenPart!!.startMs)
        assertEquals(100_000L, second.spokenPart!!.resumeMs)
        assertEquals(180_500L, second.spokenPart!!.totalDurationMs)
        source.reportPlayback(PlaybackReport(second,"fixture",PlaybackReportEvent.STOP,PlaybackReportState.STOPPED,40_000,120_000,3000,0))
        val patch = requests.last()
        assertEquals("PATCH", patch.method)
        assertEquals("/shelf/api/me/progress/book1",patch.requestUrl!!.encodedPath)
        val body = JsonParser.parseString(patch.body.readUtf8()).asJsonObject
        assertEquals(100.5,body["currentTime"].asDouble,0.001)
        assertFalse(body.has("isFinished"))
        assertEquals(0, body["markAsFinishedTimeRemaining"].asInt)
    }

    @Test fun podcastUsesEpisodeProgressAndItsOwnAudioFile() = withServer { source, _, requests ->
        val episode = source.detail("album","show1")!!.tracks.single()
        assertEquals("Act One",episode.title)
        assertTrue(episode.spokenPart!!.isPodcast)
        assertEquals(24_000L,episode.spokenPart!!.resumeMs)
        assertTrue(episode.streamUrl.contains("/shelf/api/items/show1/file/33?"))
        source.reportPlayback(PlaybackReport(episode,"fixture",PlaybackReportEvent.STOP,PlaybackReportState.STOPPED,65_500,65_500,65_500,0))
        val patch = requests.last()
        assertEquals("/shelf/api/me/progress/show1/episode1",patch.requestUrl!!.encodedPath)
        val body = JsonParser.parseString(patch.body.readUtf8()).asJsonObject
        assertTrue(body["isFinished"].asBoolean)
        assertFalse(body.has("markAsFinishedTimeRemaining"))
    }

    @Test fun aPlaceToldLateNeverReplacesANewerOneFromAnotherDevice() = withServer { source, _, requests ->
        // the server has 0:24 from second 2
        val episode = source.detail("album", "show1")!!.tracks.single()
        suspend fun told(heardAtMs: Long?, event: PlaybackReportEvent = PlaybackReportEvent.STOP): List<String?> {
            requests.clear()
            source.reportPlayback(PlaybackReport(episode, "fixture", event, PlaybackReportState.PAUSED, 10_000, 65_500, 5_000, 1_000, heardAtMs = heardAtMs))
            return requests.map { it.method }
        }
        assertEquals("heard before", listOf("GET"), told(1_500))
        assertEquals("the very report it has", listOf("GET"), told(2_000, PlaybackReportEvent.PROGRESS))
        assertEquals("heard since, on a flight", listOf("GET", "PATCH"), told(2_500))
        assertEquals("just now needs no question", listOf("PATCH"), told(System.currentTimeMillis()))
        assertEquals(listOf("PATCH"), told(null))
        assertEquals(emptyList<String>(), told(null, PlaybackReportEvent.START))
    }

    @Test fun aLatePlaceIsNotSentUnseenWhenTheServerCannotSayWhatItHas() = withServer { source, server, requests ->
        val song = source.detail("album", "book1")!!.tracks.first()
        val working = server.dispatcher
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path!!.endsWith("/me")) MockResponse().setResponseCode(502) else working.dispatch(request)
        }
        try {
            source.reportPlayback(PlaybackReport(song, "fixture", PlaybackReportEvent.STOP, PlaybackReportState.STOPPED, 10_000, 60_500, 5_000, 1_000, heardAtMs = 2_500))
            fail("it has to be tried again")
        } catch (e: retrofit2.HttpException) { assertEquals(502, e.code()) }
        assertTrue(requests.none { it.method == "PATCH" })
    }

    @Test fun knowsTheNewestPlaceOfABookOrEpisode() = withServer { source, _, _ ->
        val episode = source.detail("album", "show1")!!.tracks.single()
        val stale = episode.spokenPart!!.copy(resumeMs = 3_000, resumeUpdatedAtMs = 500, finished = true)
        assertEquals(episode.spokenPart, source.spokenPlace(episode.id, stale))
        val book = source.detail("album", "book1")!!.tracks.first()
        assertNull("the account has none for it", source.spokenPlace(book.id, book.spokenPart!!))
        assertNull(source.spokenPlace("something-else", stale))
    }

    @Test fun aFinishedMarkHoldsAgainstWhatWasAlreadyPlaying() = withServer { source, _, requests ->
        val song = source.detail("album", "book1")!!.tracks.first()
        fun report(startedAt: Long, event: PlaybackReportEvent = PlaybackReportEvent.PROGRESS) =
            PlaybackReport(song, "fixture", event, PlaybackReportState.PLAYING, 40_000, 60_500, 3_000, startedAt)
        fun saves() = requests.count { it.method == "PATCH" }
        val started = System.currentTimeMillis() - 1_000
        source.reportPlayback(report(started))
        assertTrue(source.setSpokenFinished(song.id, true))
        assertEquals(2, saves())
        // still queued from before the mark, then the stop that leaving the book sends
        source.reportPlayback(report(started))
        source.reportPlayback(report(started, PlaybackReportEvent.STOP))
        assertEquals(2, saves())
        source.reportPlayback(report(System.currentTimeMillis() + 1))
        assertEquals("playing it again counts", 3, saves())
        assertTrue(source.setSpokenFinished(song.id, false))
        source.reportPlayback(report(started))
        assertEquals("so does going on after the mark is taken back", 5, saves())
    }

    @Test fun aPositionOnItsWayLandsBeforeTheFinishedMark() = runBlocking {
        MockWebServer().use { server ->
            val order = java.util.Collections.synchronizedList(mutableListOf<String>())
            val arrived = java.util.concurrent.CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method != "PATCH") return MockResponse().setHeader("Content-Type", "application/json").setBody(bookDetail)
                    val name = if (JsonParser.parseString(request.body.readUtf8()).asJsonObject.has("isFinished")) "mark" else "position"
                    order += name
                    if (name == "position") { arrived.countDown(); Thread.sleep(300) }
                    order += "$name saved"
                    return MockResponse()
                }
            }
            server.start()
            val source = AudiobookshelfBackend(Session(server.url("/").toString(), "reader", "", "test-key", ServerType.AUDIOBOOKSHELF))
            val song = source.detail("album", "book1")!!.tracks.first()
            val position = launch(Dispatchers.IO) {
                source.reportPlayback(PlaybackReport(song, "fixture", PlaybackReportEvent.PROGRESS, PlaybackReportState.PLAYING, 40_000, 60_500, 3_000, 1))
            }
            withContext(Dispatchers.IO) { assertTrue(arrived.await(5, java.util.concurrent.TimeUnit.SECONDS)) }
            assertTrue(source.setSpokenFinished(song.id, true))
            position.join()
            assertEquals(listOf("position", "position saved", "mark", "mark saved"), order.toList())
        }
    }

    @Test fun allSongsWalksEveryPageAndKeepsTheRequestedOrderAcrossBatches() = runBlocking {
        MockWebServer().use { server ->
            fun item(index: Int, expanded: Boolean): String {
                val id = "b$index"
                val tracks = if (expanded) ""","tracks":[{"index":1,"duration":180,"contentUrl":"/api/items/$id/file/1"}]""" else ""
                return """{"id":"$id","mediaType":"book","media":{"metadata":{"title":"Book $index"},"numTracks":1$tracks}}"""
            }
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    val json = when (url.encodedPath) {
                        "/api/me" -> """{"mediaProgress":[]}"""
                        "/api/libraries" -> """{"libraries":[{"id":"lib","mediaType":"book"}]}"""
                        "/api/libraries/lib/items" -> {
                            val limit = url.queryParameter("limit")!!.toInt()
                            val start = url.queryParameter("page")!!.toInt() * limit
                            val items = (start until minOf(201, start + limit)).joinToString { item(it, false) }
                            """{"results":[$items],"total":201}"""
                        }
                        "/api/items/batch/get" -> {
                            val ids = JsonParser.parseString(request.body.readUtf8()).asJsonObject["libraryItemIds"].asJsonArray
                            val items = ids.reversed().joinToString { item(it.asString.removePrefix("b").toInt(), true) }
                            """{"libraryItems":[$items]}"""
                        }
                        else -> return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setHeader("Content-Type", "application/json").setBody(json)
                }
            }
            server.start()
            val source = AudiobookshelfBackend(Session(server.url("/").toString(), "reader", "", "test-key", ServerType.AUDIOBOOKSHELF))
            assertEquals((0..200).map { "Book $it" }, source.allSongs().map { it.title })
            assertEquals(listOf("Book 199", "Book 200"), source.songsPage(199, 10).map { it.title })
        }
    }
}
