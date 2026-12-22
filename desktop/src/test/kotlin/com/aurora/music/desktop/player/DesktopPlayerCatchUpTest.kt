package com.aurora.music.desktop.player

import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackReport
import com.aurora.music.data.PlaybackReportDispatcher
import com.aurora.music.data.PlaybackReportTarget
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.toSavedTrack
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext

private fun noServer(): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
    throw UnsupportedOperationException(method.name)
} as MediaBackend

/** A book in two files comes back with the saved queue, five seconds into the first, and was heard further on another device since. */
class DesktopPlayerCatchUpTest {
    private class Shelf : MediaBackend by noServer() {
        override val session = Session("http://127.0.0.1:9", "alice", "", "token", ServerType.AUDIOBOOKSHELF)
        override val signedIn = true
        override fun signedIn(id: String) = true
        val asked = CopyOnWriteArrayList<String>()
        val reports = CopyOnWriteArrayList<PlaybackReport>()
        @Volatile var answer = CompletableDeferred<SpokenPart?>()
        override suspend fun starredIds(): Set<String> = emptySet()
        override fun playbackReportTarget(song: Song) = PlaybackReportTarget(song) { reports += it }
        override suspend fun spokenPlace(songId: String, part: SpokenPart): SpokenPart? { asked += songId; return answer.await() }
    }

    private val root: File = Files.createTempDirectory("aurora-catch-up").toFile()
    private val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val shelf = Shelf()
    private val engine = FakeEngine()
    // the audio thread gets to the player's commands a moment later, so with a list here they wait in it
    private var waiting: MutableList<Pair<String, () -> Any?>>? = null
    private val commands = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PlaybackEngine::class.java)) { _, method, args ->
        val call = { method.invoke(engine, *args.orEmpty()) }
        val list = waiting?.takeIf { method.returnType == Void.TYPE }
        if (list == null) call() else { list += method.name to call; null }
    } as PlaybackEngine
    private val book = listOf(part("one", 0), part("two", 60_000))
    private lateinit var player: DesktopPlayer

    private fun part(id: String, startMs: Long) = song(id).copy(spokenPart = SpokenPart("book", startMs, 60_000, totalDurationMs = 120_000))

    @After fun tearDown() {
        on { player.close() }
        scope.cancel()
        container.closeAndJoin()
        executor.shutdownNow()
        root.deleteRecursively()
    }

    private fun <T> on(block: () -> T): T = runBlocking(dispatcher) { block() }

    private fun settle() = repeat(3) { on { } }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!on(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out: $what" }
            Thread.sleep(10)
        }
    }

    private fun open(saved: List<Song> = book) {
        if (saved.isNotEmpty()) container.queueStore.save("abs|alice", SavedQueue(saved.map { it.toSavedTrack() }, currentIndex = 0, positionSec = 5))
        player = on {
            DesktopPlayer(commands, container.playerDependencies().copy(
                scope = scope, sessionReady = MutableStateFlow(true), accountKey = { "abs|alice" }, reportingAllowed = { true },
                playbackReports = PlaybackReportDispatcher(scope),
                repository = MusicRepository(backendProvider = { shelf }, downloadManager = container.downloadManager, mapping = EmptyCoroutineContext),
            ))
        }
        if (saved.isNotEmpty()) waitFor("the server is asked") { shelf.asked.size == 1 }
    }

    private fun answer(placeMs: Long?, updatedAtMs: Long = Long.MAX_VALUE) {
        shelf.answer.complete(placeMs?.let { SpokenPart("book", resumeMs = it, resumeUpdatedAtMs = updatedAtMs) })
        settle()
    }

    private fun workOff() {
        val calls = waiting.orEmpty()
        waiting = null
        calls.forEach { (_, call) -> call() }
    }

    private fun assertAt(id: String, positionMs: Long) {
        assertEquals(id, engine.state.value.current?.song?.id)
        assertEquals(positionMs, engine.state.value.positionMs)
    }

    private fun savedPlace() = container.resumePoints.spokenPositionMs(book[0].spokenPart!!)

    @Test fun aPausedBookMovesToItsNewestPlaceAndStaysPaused() {
        open()
        assertAt("one", 5_000)
        answer(72_500)
        assertAt("two", 12_500)
        assertFalse(engine.state.value.playWhenReady)
        assertEquals(72_500L, savedPlace())
    }

    @Test fun theOldPlaceIsNeitherReportedNorSavedWhilePlayingOnFromIt() {
        open()
        on { engine.play() }
        on { engine.at(8_000) }
        settle()
        assertTrue(shelf.reports.isEmpty())
        answer(72_500)
        assertAt("two", 12_500)
        assertTrue(engine.state.value.playWhenReady)
        assertEquals(72_500L, savedPlace())
        waitFor("the new place is reported") { shelf.reports.isNotEmpty() }
        assertEquals(listOf("two"), shelf.reports.map { it.song.id }.distinct())
    }

    @Test fun aPlaceFromBeforeItWasLastHeardHereChangesNothing() {
        container.resumePoints.recordSpoken(book[0].spokenPart!!, 5_000, now = 2_000)
        open()
        answer(72_500, updatedAtMs = 1_000)
        assertAt("one", 5_000)
        on { engine.play() }
        waitFor("reports go on") { shelf.reports.isNotEmpty() }
        assertEquals(1, shelf.asked.size)
    }

    @Test fun withoutAnAnswerTheNextPlayAsksAgain() {
        open()
        answer(null)
        assertAt("one", 5_000)
        shelf.answer = CompletableDeferred()
        on { engine.play() }
        waitFor("it is asked again") { shelf.asked.size == 2 }
        answer(72_500)
        assertAt("two", 12_500)
    }

    @Test fun aBookHeardInAnotherQueueSinceComesBackAtThatPlace() {
        container.resumePoints.recordSpoken(book[1].spokenPart!!, 12_500, now = System.currentTimeMillis() + 60_000)
        open()
        assertAt("two", 12_000)
    }

    @Test fun aPlacePickedMeanwhileCounts() {
        open()
        on { engine.at(30_000) }
        engine.events.tryEmit(EngineEvent.Discontinuity(engine.state.value.current!!, 5_000, 30_000))
        settle()
        answer(72_500)
        assertAt("one", 30_000)
    }

    @Test fun leavingItBeforeTheAnswerDoesNotMakeTheOldPlaceTheNewest() {
        open(book + song("other"))
        on { engine.play() }
        on { engine.at(8_000) }
        settle()
        on { engine.seekTo(2, 0) }
        settle()
        assertAt("other", 0)
        assertEquals(0L, container.resumePoints.spokenSavedAtMs(book[0].spokenPart!!))
        assertTrue(shelf.reports.none { it.song.spokenPart != null })
    }

    @Test fun theAnswerLeavesAQueuePickedMeanwhileAlone() {
        open()
        waiting = mutableListOf()
        on { player.playAll(listOf(song("a"), song("b")), 0) }
        answer(72_500)
        on { workOff() }
        settle()
        assertAt("a", 0)
    }

    @Test fun skippingPastAHalfHeardBookKeepsItsPlace() {
        container.resumePoints.recordSpoken(book[0].spokenPart!!, 40_000)
        open(saved = emptyList())
        on { player.playAll(listOf(song("a"), book[0], song("b")), 0) }
        on { engine.at(9_000) }
        settle()
        waiting = mutableListOf()
        on { engine.seekTo(1, 0) }
        settle()
        assertEquals("it goes on where it was left", 1, on { waiting?.count { (name) -> name == "seekTo" } })
        // and the next one is pressed before that shows
        on { workOff(); engine.seekTo(2, 0) }
        settle()
        assertAt("b", 0)
        assertEquals(40_000L, savedPlace())
    }

    @Test fun closingBeforeAHalfHeardBookIsThereKeepsItsPlace() {
        container.resumePoints.recordSpoken(book[0].spokenPart!!, 40_000)
        open(saved = emptyList())
        on { player.playAll(listOf(song("a"), book[0]), 0) }
        on { engine.at(9_000) }
        settle()
        waiting = mutableListOf()
        on { engine.seekTo(1, 0) }
        settle()
        on { player.close() }
        assertEquals(40_000L, savedPlace())
    }

    @Test fun aQueueStartedByHandOrBroughtBackByUndoAsksNothing() {
        open(saved = emptyList())
        on { player.playAll(book, 0) }
        settle()
        on { player.play(song("other")) }
        settle()
        on { player.undoQueueReplacement(requireNotNull(player.queueUndo.value)) }
        settle()
        assertEquals("one", engine.state.value.current?.song?.id)
        assertTrue(shelf.asked.isEmpty())
    }
}
