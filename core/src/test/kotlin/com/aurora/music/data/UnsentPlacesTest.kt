package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.HttpException
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class UnsentPlacesTest {
    @get:Rule val folder = TemporaryFolder()
    private val told = mutableListOf<PlaybackReport>()
    private var offline = false
    private var failure: Exception? = null

    private fun book(name: String = "book") = Song("$name-2", "Two", "Author", name, "", 60, streamUrl = "https://books.example/$name",
        playbackSource = PlaybackSourceIdentity(providerId = "provider:$name"), spokenPart = SpokenPart(name, 60_000, 60_000, totalDurationMs = 120_000))
    private fun server(song: Song) = PlaybackReportTarget(song) { report -> failure?.let { throw it }; told += report }
    private fun report(song: Song, positionMs: Long, heardAtMs: Long, event: PlaybackReportEvent = PlaybackReportEvent.PROGRESS) =
        PlaybackReport(song, "session", event, PlaybackReportState.PLAYING, positionMs, 60_000, positionMs, 500, heardAtMs = heardAtMs)
    private suspend fun UnsentPlaces.play(song: Song, vararg reports: PlaybackReport) {
        val target = keeping(server(song), song) { offline }
        for (report in reports) try { target.send(report) } catch (_: IOException) {}
    }
    private fun file() = File(folder.root, "unsent_places.json")

    @Test fun whatWasHeardOfflineIsToldOnceTheServerIsBackEvenAfterARestart() = runTest {
        val book = book()
        offline = true
        UnsentPlaces(folder.root).play(book, report(book, 0, 900, PlaybackReportEvent.START), report(book, 10_000, 1_000), report(book, 40_000, 2_000),
            report(book, 60_000, 3_000, PlaybackReportEvent.STOP))
        assertTrue(told.isEmpty())
        assertFalse("no address that could carry a key", "books.example" in file().readText())

        offline = false
        val reopened = UnsentPlaces(folder.root)
        val online = MutableStateFlow(false)
        val delivery = launch { reopened.deliver(online) { reopened.keeping(server(it), it) { offline } } }
        runCurrent()
        assertTrue(told.isEmpty())
        online.value = true
        runCurrent()
        val last = told.single()
        assertEquals(PlaybackReportEvent.STOP, last.event)
        assertEquals(60_000L to 3_000L, last.positionMs to last.heardAtMs)
        assertEquals(book.id to book.spokenPart, last.song.id to last.song.spokenPart)
        assertEquals(book.playbackSource, last.song.playbackSource)
        assertFalse(file().exists())
        advanceTimeBy(3_600_000)
        assertEquals("told once", 1, told.size)
        delivery.cancelAndJoin()
    }

    @Test fun aServerThatIsAwayIsTriedAgainAndTheNewestPlaceWins() = runTest {
        val book = book()
        val places = UnsentPlaces(folder.root)
        failure = IOException("not at home")
        places.play(book, report(book, 10_000, 1_000))
        val delivery = launch { places.deliver(MutableStateFlow(true)) { places.keeping(server(it), it) { offline } } }
        runCurrent()
        places.play(book, report(book, 40_000, 2_000), report(book, 20_000, 1_500), report(book, 0, 3_000, PlaybackReportEvent.STOP))
        failure = null
        advanceTimeBy(11 * 60_000)
        assertEquals(listOf(40_000L), told.map { it.positionMs })
        delivery.cancelAndJoin()
    }

    @Test fun aNewerReportThatGetsThroughEndsTheWait() = runTest {
        val book = book()
        val places = UnsentPlaces(folder.root)
        offline = true
        places.play(book, report(book, 10_000, 1_000))
        offline = false
        places.play(book, report(book, 40_000, 2_000))
        assertFalse(file().exists())
        offline = true
        places.play(book, report(book, 50_000, 3_000))
        offline = false
        // sent before, only slower
        places.play(book, report(book, 45_000, 2_500))
        assertTrue(file().exists())
    }

    @Test fun aReportThatTookTooLongIsKept() = runTest {
        val book = book()
        val places = UnsentPlaces(folder.root)
        val slow = places.keeping(PlaybackReportTarget(book) { awaitCancellation() }, book) { false }
        try { withTimeout(8_000) { slow.send(report(book, 10_000, 1_000)) }; fail() }
        catch (_: kotlinx.coroutines.TimeoutCancellationException) {}
        assertTrue(file().exists())
    }

    @Test fun booksOfOtherAccountsWaitAndDeletedOnesAreForgotten() = runTest {
        val gone = book("gone")
        val elsewhere = book("elsewhere")
        val places = UnsentPlaces(folder.root)
        offline = true
        places.play(gone, report(gone, 10_000, 1_000))
        places.play(elsewhere, report(elsewhere, 10_000, 1_000))
        offline = false
        failure = HttpException(Response.error<Unit>(404, "".toResponseBody(null)))
        val delivery = launch { places.deliver(MutableStateFlow(true)) { song ->
            if (song.spokenPart!!.itemId == "elsewhere") null else places.keeping(server(song), song) { offline } } }
        runCurrent()
        delivery.cancelAndJoin()
        assertEquals(setOf("elsewhere"), JsonParser.parseString(file().readText()).asJsonObject.keySet())
    }

    @Test fun aDamagedFileIsNoReasonToFail() = runTest {
        file().writeText("""{"book":{"positionMs":5},"other":null,"third":{"song":{"id":"x"},"event":"SKIPPED"}}""")
        val places = UnsentPlaces(folder.root)
        val delivery = launch { places.deliver(MutableStateFlow(true)) { server(it) } }
        runCurrent()
        assertTrue(told.isEmpty())
        delivery.cancelAndJoin()
        file().writeText("not json")
        val book = book()
        offline = true
        UnsentPlaces(folder.root).play(book, report(book, 10_000, 1_000))
        assertEquals(setOf("book"), JsonParser.parseString(file().readText()).asJsonObject.keySet())
    }

    @Test fun aDownloadedBookHeardOnAFlightReachesAudiobookshelf() = runBlocking {
        MockWebServer().use { server ->
            val saved = LinkedBlockingQueue<Pair<String, Double>>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "PATCH") {
                        saved += request.path!! to JsonParser.parseString(request.body.readUtf8()).asJsonObject["currentTime"].asDouble
                        return MockResponse()
                    }
                    return MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"mediaProgress":[{"libraryItemId":"book1","currentTime":10,"lastUpdate":1000}]}""")
                }
            }
            server.start()
            val session = Session(server.url("/").toString(), "reader", "", "test-key", ServerType.AUDIOBOOKSHELF)
            val backend = AudiobookshelfBackend(session)
            val account = mergeNamespace(session)
            val part = SpokenPart("abs:$account:book1:", 60_000, 60_000, totalDurationMs = 180_000)
            val song = Song("abs:$account:book1::22", "Two", "Author", "Book", "", 60,
                playbackSource = PlaybackSourceIdentity.fromSession(session, "book1"), spokenPart = part)
            val places = UnsentPlaces(folder.root)
            var flying = true
            val repository = MusicRepository({ backend }, DownloadManager(folder.newFolder(), { it }, { null }),
                offlineProvider = { flying }, unsentPlaces = places)
            assertEquals("only books are worth keeping", null, repository.playbackReportTarget(song.copy(spokenPart = null)))
            val target = repository.playbackReportTarget(song)!!
            target.send(PlaybackReport(target.song, "flight", PlaybackReportEvent.PROGRESS, PlaybackReportState.PLAYING, 30_000, 60_000, 30_000,
                2_000, heardAtMs = 32_000))
            assertTrue(saved.isEmpty())
            assertEquals("nobody to ask up there", null, repository.spokenPlace(song.id, part))
            flying = false
            val delivery = launch(Dispatchers.Default) { places.deliver(MutableStateFlow(true), repository::playbackReportTarget) }
            assertEquals("/api/me/progress/book1" to 90.0, saved.poll(5, TimeUnit.SECONDS))
            assertEquals(10_000L, repository.spokenPlace(song.id, part)?.resumeMs)
            delivery.cancelAndJoin()
        }
    }
}
