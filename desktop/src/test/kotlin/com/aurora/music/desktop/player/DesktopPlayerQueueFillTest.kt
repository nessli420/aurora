package com.aurora.music.desktop.player

import com.aurora.music.data.Autoplay
import com.aurora.music.data.DetailData
import com.aurora.music.data.HiddenSongs
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackReportTarget
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.Session
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.foryou.MixKind
import com.aurora.music.foryou.queueMix
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import com.aurora.music.viewmodel.SongQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext

private fun pagedBase(): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
    throw UnsupportedOperationException(method.name)
} as MediaBackend

class DesktopPlayerQueueFillTest {
    private class PagedBackend : MediaBackend by pagedBase() {
        override val session = Session("http://127.0.0.1:9", "alice", "salt", "token")
        override fun playbackSourceIdentity(song: Song): PlaybackSourceIdentity? = null
        override fun playbackReportTarget(song: Song): PlaybackReportTarget? = null
        @Volatile var pages = 0
        @Volatile var failsOnceAt = -1
        // a page that takes until then and has nothing
        @Volatile var emptyAfter: CompletableDeferred<Unit>? = null
        override suspend fun radio(seedId: String) = List(12) {
            Song("r$seedId-$it", "Radio $it", "Artist $it", "", "", 200, streamUrl = "https://music.example/r$it.flac")
        }
        override suspend fun detailPage(kind: String, id: String, offset: Int): List<Song> {
            emptyAfter?.let { it.await(); return emptyList() }
            if (offset == failsOnceAt) { failsOnceAt = -1; throw IOException("timeout") }
            return List((TOTAL - offset).coerceIn(0, PAGE)) { song("s${offset + it}") }.also { pages++ }
        }
    }

    private val root: File = Files.createTempDirectory("aurora-fill").toFile()
    private val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val fake = FakeEngine()
    private val filled = CopyOnWriteArrayList<Int>()
    private val engine = object : PlaybackEngine by fake {
        override fun fill(songs: List<Song>) {
            filled += songs.size
            fake.fill(songs)
        }
    }
    private val backend = PagedBackend()
    private val evening = GeneratedMix("time-evening", MixKind.TIME, 2)
    private val turned = MutableStateFlow(false)
    @Volatile private var hidden = HiddenSongs.NONE
    private val player = on {
        DesktopPlayer(engine, container.playerDependencies().copy(
            scope = scope, sessionReady = MutableStateFlow(null),
            repository = MusicRepository(backendProvider = { backend }, downloadManager = container.downloadManager, mapping = EmptyCoroutineContext, hiddenSongs = { hidden },
                mixes = { DetailData(DetailInfo("Evening", "", "", 0, false, 4, "Made for you"), listOf("s1", "e1", "mine", "e2").map { song(it) }) }),
            followingMix = { playing -> playing.combine(turned) { id, on -> evening.takeIf { on && id == "time-afternoon@2" } }.filterNotNull() },
        ))
    }

    @After fun tearDown() {
        on { player.close() }
        scope.cancel()
        container.closeAndJoin()
        executor.shutdownNow()
        root.deleteRecursively()
    }

    private fun <T> on(block: () -> T): T = runBlocking(dispatcher) { block() }

    @Test fun pagesLandInBatchesButAQueueAboutToRunOutIsToppedUpAtOnce() {
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 95, TOTAL) }
        val deadline = System.currentTimeMillis() + 10_000
        while (on { fake.state.value.entries.size } < TOTAL) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            Thread.sleep(20)
        }
        assertEquals(listOf(PAGE, 500, 450), filled.toList())
        assertEquals(List(TOTAL) { "s$it" }, ids())
    }

    @Test fun aPageThatFailsOnceDoesNotEndTheQueueThere() {
        backend.failsOnceAt = 100 + 2 * PAGE
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 0, TOTAL) }
        await("the rest") { fake.state.value.entries.size == TOTAL }
        assertEquals(List(TOTAL) { "s$it" }, ids())
    }

    @Test fun autoplayTakesOverWhenTheMusicEndsBeforeAPageThatNeverComes() {
        on { player.play(song("first")) }
        await("autoplay to be on") { fake.state.value.entries.size > 1 }
        val page = CompletableDeferred<Unit>().also { backend.emptyAfter = it }
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 99, TOTAL) }
        on { fake.phase = EnginePhase.ENDED; fake.publish(); fake.events.tryEmit(EngineEvent.Ended) }
        Thread.sleep(200)
        assertEquals("the rest of the album may still come", 100, on { fake.state.value.entries.size })
        page.complete(Unit)
        await("autoplay's picks") { fake.state.value.entries.size == 100 + Autoplay.BATCH }
    }

    private fun ids() = on { fake.state.value.entries.map { it.song.id } }

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!on(check)) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    @Test fun theRestOfTheListArrivesWhateverIsEditedMeanwhile() {
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 0, TOTAL) }
        await("the first page") { backend.pages >= 1 }
        on {
            player.addToQueue(song("last"))
            player.playNext(song("next"))
            player.removeFromQueue(51)
        }
        await("the rest") { fake.state.value.entries.size == TOTAL + 1 }
        assertEquals(listOf("s0", "next") + (1 until TOTAL).filter { it != 50 }.map { "s$it" } + "last", ids())
    }

    @Test fun clearingTheQueueAlsoClearsWhatWasStillComing() {
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 0, TOTAL) }
        await("the first page") { backend.pages >= 1 }
        on { player.clearQueue() }
        Thread.sleep(100)
        val pages = backend.pages
        Thread.sleep(400)
        // autoplay may already have found something for after the song
        assertEquals(listOf("s0"), ids().filter { it.startsWith("s") })
        assertEquals("nothing more is asked for", pages, backend.pages)
    }

    @Test fun shufflingALongListMixesAllOfItAndUnshufflingPutsItBackInOrder() {
        on { player.shuffleCollection("album", "a1", List(100) { song("s$it") }, TOTAL) }
        val started = on { player.state.value.queue.take(2).map { it.id } }
        await("the rest") { fake.state.value.entries.size == TOTAL }
        val shuffled = ids()
        assertEquals(List(TOTAL) { "s$it" }.toSet(), shuffled.toSet())
        assertEquals("the playing song and the one it is about to go on with stay", started, shuffled.take(2))
        val early = shuffled.take(100).map { it.drop(1).toInt() }
        assertTrue("songs beyond the first page come up among the first: $early", early.count { it >= 100 } > 50)
        assertTrue("from every page: $early", (0 until TOTAL / PAGE).all { page -> early.any { it in 100 + page * PAGE until 100 + (page + 1) * PAGE } })
        on { player.toggleShuffle(); player.toggleShuffle() }
        await("the list in order") { !fake.state.value.shuffle }
        assertEquals(List(TOTAL) { "s$it" }, ids())
    }

    @Test fun shuffleTurnedOnWhileTheListLoadsMixesTheRestToo() {
        on { player.playCollection("album", "a1", List(100) { song("s$it") }, 0, TOTAL) }
        await("the first page") { backend.pages >= 1 }
        on { player.toggleShuffle() }
        await("the rest") { fake.state.value.entries.size == TOTAL }
        assertTrue(ids().take(100).count { it.drop(1).toInt() >= 100 } > 50)
        on { player.toggleShuffle(); player.toggleShuffle() }
        await("the list in order") { !fake.state.value.shuffle }
        assertEquals(List(TOTAL) { "s$it" }, ids())
    }

    @Test fun aMixThatMovedOnTakesOverBehindThePlayingSongAndWhatWasQueuedByHand() {
        on { player.playCollection(MIX_KIND, "time-afternoon@2", List(4) { song("s$it") }, 1, 4) }
        on { player.addToQueue(song("mine")) }
        Thread.sleep(100)
        assertEquals("the queue stays while its edition stands", listOf("s0", "s1", "s2", "s3", "mine"), on { fake.state.value.entries.map { it.song.id } })
        on { turned.value = true }
        val deadline = System.currentTimeMillis() + 10_000
        while (on { fake.state.value.entries.lastOrNull()?.song?.id } != "e2") {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            Thread.sleep(20)
        }
        assertEquals(listOf("s0", "s1", "mine", "e1", "e2"), on { fake.state.value.entries.map { it.song.id } })
        assertEquals(1, on { fake.state.value.index })
        assertEquals("the queue is on the new edition now", "time-evening@2", on { queueMix(fake.state.value.entries.map { it.song }, 1) })
    }

    private fun queued() = on { fake.state.value.entries.map { it.song.id } }

    private fun awaitQueue(size: Int): List<String> {
        val deadline = System.currentTimeMillis() + 10_000
        while (queued().size < size) {
            check(System.currentTimeMillis() < deadline) { "Timed out at ${queued().size}" }
            Thread.sleep(5)
        }
        return queued()
    }

    @Test fun aSongOfALibraryThatIsStillBeingReadPlaysAtOnceAndTheRestFollows() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(4) { song("s$it") }) { rest.await() }, picked = song("s2")) }
        assertEquals(List(4) { "s$it" }, queued())
        assertEquals("s2", on { fake.state.value.current?.song?.id })
        rest.complete(List(10) { song("s$it") })
        assertEquals(List(10) { "s$it" }, awaitQueue(10))
        assertEquals("s2", on { fake.state.value.current?.song?.id })
    }

    @Test fun aShuffleOfSuchALibraryMixesAllOfItAndCanGoBackToItsOrder() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }, shuffle = true) }
        val first = queued()
        assertTrue("the songs in front must not all come from the part that was there", first.size in 1..20)
        rest.complete(List(400) { song("s$it") })
        val all = awaitQueue(400)
        assertEquals(first, all.take(first.size))
        assertEquals(List(400) { "s$it" }.toSet(), all.toSet())
        assertTrue("the late songs are shuffled too", all.takeLast(100) != List(100) { "s${300 + it}" })
        assertEquals(List(400) { "s$it" }, on { fake.state.value.shuffleRestoreIds })
    }

    // as a merged library names them; the downloads are from before
    private fun library(size: Int) = List(size) { song("s$it").copy(id = "s${"ab".repeat(32)}\u0001s$it") }

    @Test fun downloadsThatPlayedFirstAreNotQueuedOnceMore() {
        for (shuffle in listOf(false, true)) {
            val rest = CompletableDeferred<List<Song>>()
            on { player.playSongs(SongQueue(List(4) { song("s$it") }) { rest.await() }, shuffle = shuffle) }
            rest.complete(library(10))
            val expected = List(4) { "s$it" } + library(10).drop(4).map { it.id }
            val all = awaitQueue(10)
            assertEquals(expected, if (shuffle) on { fake.state.value.shuffleRestoreIds } else all)
            assertEquals(expected.toSet(), all.toSet())
        }
    }

    @Test fun shuffleTurnedOnWhileTheLibraryIsReadMixesTheOthersToo() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }) }
        on { player.toggleShuffle() }
        rest.complete(List(400) { song("s$it") })
        assertTrue(awaitQueue(400).take(100).count { it.drop(1).toInt() >= 100 } > 40)
        on { player.toggleShuffle(); player.toggleShuffle() }
        await("the library in order") { !fake.state.value.shuffle }
        assertEquals(List(400) { "s$it" }, queued())
    }

    @Test fun shuffleTurnedOffWhileTheLibraryIsReadPutsAllOfItInOrder() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }, shuffle = true) }
        val playing = on { fake.state.value.current?.song?.id }
        on { player.toggleShuffle(); player.toggleShuffle() }
        await("shuffle to be off") { !fake.state.value.shuffle }
        rest.complete(List(400) { song("s$it") })
        await("the library in order") { fake.state.value.entries.map { it.song.id } == List(400) { "s$it" } }
        assertEquals(playing, on { fake.state.value.current?.song?.id })
    }

    @Test fun aSongPickedToPlayNextStaysNextWhenTheLibraryArrives() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }, shuffle = true) }
        val playing = on { fake.state.value.current!!.song.id.drop(1).toInt() }
        on { player.toggleShuffle(); player.toggleShuffle() }
        await("shuffle to be off") { !fake.state.value.shuffle }
        on { player.playNext(song("next")) }
        rest.complete(List(400) { song("s$it") })
        val expected = List(playing + 1) { "s$it" } + "next" + (playing + 1 until 400).map { "s$it" }
        await("the library in order") { fake.state.value.entries.map { it.song.id } == expected }
    }

    @Test fun anUndoStillPutsTheSongBackOnceTheLibraryIsMixedIn() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }) }
        on { player.toggleShuffle() }
        val (before, hidden) = queued().slice(50..51)
        val undo = on { player.dropFromQueue { it.id == hidden } }
        rest.complete(List(400) { song("s$it") })
        assertFalse(hidden in awaitQueue(399))
        on { undo() }
        val all = awaitQueue(400)
        assertEquals(List(400) { "s$it" }.toSet(), all.toSet())
        assertEquals(hidden, all[all.indexOf(before) + 1])
    }

    @Test fun anUndoAfterTheLibraryArrivedKeepsItsOrder() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(100) { song("s$it") }) { rest.await() }, shuffle = true) }
        val hidden = queued().last()
        val undo = on { player.dropFromQueue { it.id == hidden } }
        rest.complete(List(400) { song("s$it") })
        awaitQueue(399)
        on { undo() }
        assertEquals(400, awaitQueue(400).size)
        assertEquals(List(400) { "s$it" }, on { fake.state.value.shuffleRestoreIds })
    }

    @Test fun aQueueEditedMeanwhileStillGetsTheOthers() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(List(4) { song("s$it") }) { rest.await() }) }
        on { player.addToQueue(song("mine")) }
        on { player.removeFromQueue(1) }
        rest.complete(List(10) { song("s$it") })
        assertEquals(listOf("s0", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "mine"), awaitQueue(10))
    }

    @Test fun aQueueReplacedOrEmptiedMeanwhileGetsNone() {
        for (emptied in listOf(false, true)) {
            val rest = CompletableDeferred<List<Song>>()
            on { player.playSongs(SongQueue(List(1) { song("s$it") }) { rest.await() }) }
            on { if (emptied) player.removeFromQueue(0) else player.playAll(listOf(song("other"))) }
            rest.complete(List(10) { song("s$it") })
            Thread.sleep(100)
            assertTrue(queued().toString(), queued().none { it.startsWith("s") })
        }
    }

    private val blocked = List(99) { song("b$it").copy(artist = "Blocked") }

    @Test fun aShuffleOfTheLibraryStartsWithSongsThatMayPlay() {
        hidden = HiddenSongs(emptyList(), listOf("Blocked"))
        val songs = blocked + song("good")
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(songs) { rest.await() }, shuffle = true) }
        assertEquals(listOf("good"), queued())
        rest.complete(songs + song("late"))
        assertEquals(listOf("good", "late"), awaitQueue(2))
    }

    @Test fun aLibraryWithNothingToStartWithLeavesTheQueueAlone() {
        hidden = HiddenSongs(emptyList(), listOf("Blocked"))
        on { player.play(song("one")) }
        on { player.playSongs(SongQueue(blocked) { blocked + song("late") }) }
        Thread.sleep(100)
        assertEquals("one", queued().first())
        assertFalse("late" in queued())
    }

    private companion object {
        const val PAGE = 250
        const val TOTAL = 1_300
    }
}
