package com.aurora.music.desktop.player

import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayEnding
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlaybackReportTarget
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.Session
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.model.Song
import com.aurora.music.viewmodel.SongQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.coroutines.EmptyCoroutineContext

private fun radioBase(): MediaBackend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
    throw UnsupportedOperationException(method.name)
} as MediaBackend

class DesktopPlayerAutoplayTest {
    private class RadioBackend : MediaBackend by radioBase() {
        override val session = Session("http://127.0.0.1:9", "alice", "salt", "token")
        override fun playbackSourceIdentity(song: Song): PlaybackSourceIdentity? = null
        override fun playbackReportTarget(song: Song): PlaybackReportTarget? = null
        val requestedSeeds = CopyOnWriteArrayList<String>()
        // a different artist each, so the per-artist cap doesn't trim the batch
        var station: suspend (String) -> List<Song> = { seedId ->
            List(12) {
                Song("r$seedId-$it", "Radio $it", "Artist $it", "", "", 200, streamUrl = "https://music.example/r$it.flac")
            }
        }
        override suspend fun radio(seedId: String): List<Song> = station(seedId).also { requestedSeeds.add(seedId) }
        var library = emptyList<Song>()
        override suspend fun autoplayAlternatives(seedIds: List<String>, accepts: (Song) -> Boolean) = library.filter(accepts)
    }

    private val root: File = Files.createTempDirectory("aurora-autoplay").toFile()
    private val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val engine = FakeEngine()
    private val backend = RadioBackend()
    private var skipReads = 0
    @Volatile private var now = 0L
    private val player = on {
        DesktopPlayer(engine, container.testDependencies().copy(
            scope = scope, sessionReady = MutableStateFlow(null), uptimeMs = { now },
            repository = MusicRepository(backendProvider = { backend }, downloadManager = container.downloadManager, mapping = EmptyCoroutineContext),
            recentLocalSkips = {
                skipReads++
                listOf(PlayEvent("source-id", "Radio 0", "Artist 0", "", "", "", "", 200,
                    System.currentTimeMillis(), listenedMs = 4000, ending = PlayEnding.SKIPPED))
            },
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

    private fun await(what: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!on { check() }) {
            check(System.currentTimeMillis() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    // a plain read, so it also works inside await's check, which already runs on the player's thread
    private fun ids() = engine.state.value.entries.map { it.song.id }

    @Test fun enablingAutoplayAgainRefillsTheSameLastSongWhilePaused() {
        on { player.play(song("seed")) }
        await("initial picks") { ids().size > 1 }
        on { player.togglePlay() }
        runBlocking { container.settingsStore.setAutoplayRadio(false) }
        await("picks removed") { ids() == listOf("seed") }
        runBlocking { container.settingsStore.setAutoplayRadio(true) }
        await("new picks for the same seed") { ids().size > 1 }
        assertEquals("seed", engine.state.value.current?.song?.id)
        assertEquals(false, engine.state.value.playWhenReady)
    }

    @Test fun theLastSongStartingQueuesMoreAheadOfTimeAndYourOwnPlayFirst() {
        on { player.playAll(listOf(song("s0"), song("s1"), song("s2")), 0) }
        Thread.sleep(300)
        // songs are still to come, so autoplay waits
        assertEquals(0, backend.requestedSeeds.size)

        on { player.jumpTo(2) }
        await("autoplay's picks") { engine.state.value.entries.size == 3 + com.aurora.music.data.Autoplay.BATCH }
        assertEquals(listOf("s0", "s1", "s2"), ids().take(3))
        await("the heading index") { player.state.value.autoplayFrom == 3 }

        on { player.addToQueue(song("mine")) }
        await("your song before the picks") { ids().getOrNull(3) == "mine" }
        await("the heading after it") { player.state.value.autoplayFrom == 4 }

        runBlocking { container.settingsStore.setAutoplayRadio(false) }
        await("the picks to leave") { engine.state.value.entries.size == 4 }
        assertEquals(listOf("s0", "s1", "s2", "mine"), ids())
        await("the heading to go") { player.state.value.autoplayFrom == -1 }
    }

    // everything is out of reach until the next answer
    private fun answerNothingAtFirst() {
        val station = backend.station
        backend.station = { emptyList<Song>().also { backend.station = station } }
    }

    @Test fun autoplayAsksAgainLaterWhenNothingCameBack() {
        answerNothingAtFirst()
        on { player.play(song("seed")) }
        await("the first request") { backend.requestedSeeds.size == 1 }
        for (second in 1..29) on { now = second * 1_000L; engine.at(now) }
        Thread.sleep(300)
        assertEquals(listOf("seed"), ids())
        assertEquals(1, backend.requestedSeeds.size)
        await("picks once the connection is back") { now += 1_000; engine.at(now); ids().size > 1 }
        assertEquals(2, backend.requestedSeeds.size)
    }

    @Test fun autoplayAsksOnceMoreWhenTheLastSongEnds() {
        answerNothingAtFirst()
        on { player.play(song("seed")) }
        await("the first request") { backend.requestedSeeds.size == 1 }
        Thread.sleep(300)
        endTheSong()
        await("picks at the end") { ids().size > 1 }
        assertEquals(2, backend.requestedSeeds.size)
    }

    @Test fun autoplayAsksOnceMoreWhenTheLastSongEndedWhileItWasStillAsking() {
        val answer = CompletableDeferred<List<Song>>()
        val asked = CompletableDeferred<Unit>()
        val station = backend.station
        backend.station = { backend.station = station; asked.complete(Unit); answer.await() }
        on { player.play(song("seed")) }
        await("the first request") { asked.isCompleted }
        endTheSong()
        answer.complete(emptyList())
        await("picks after the end") { ids().size > 1 }
        assertEquals(2, backend.requestedSeeds.size)
    }

    // a server that has been asked and answers only once the test lets it
    private fun slowServer(vararg before: Song): CompletableDeferred<List<Song>> {
        val answer = CompletableDeferred<List<Song>>()
        val asked = CompletableDeferred<Unit>()
        val station = backend.station
        backend.station = { backend.station = station; asked.complete(Unit); answer.await() }
        on { player.playAll(before.toList() + song("seed"), before.size) }
        await("the request") { asked.isCompleted }
        return answer
    }

    @Test fun nextOnTheLastSongGoesOnOnceItsFollowersAreThere() {
        val answer = slowServer()
        on { player.next() }
        assertEquals("seed", engine.state.value.current?.song?.id)
        answer.complete(listOf(song("one"), song("two")))
        await("the first pick") { engine.state.value.current?.song?.id == "one" }
        assertEquals(listOf("seed", "one", "two"), ids())
        assertTrue(engine.state.value.playWhenReady)
    }

    @Test fun nextIsForgottenOnceTheListenerStaysWithTheSong() {
        for ((stay, playing) in listOf({ player.previous() } to "first", { player.seekTo(0.5f) } to "seed", { player.jumpTo(0) } to "first")) {
            val answer = slowServer(song("first"))
            on { player.next(); stay() }
            answer.complete(listOf(song("one")))
            await("the pick") { ids() == listOf("first", "seed", "one") }
            assertEquals(playing, engine.state.value.current?.song?.id)
        }
    }

    @Test fun nextWaitsOnlyBrieflyForASlowServer() {
        backend.library = listOf(song("other"))
        slowServer()
        on { player.next() }
        await("a song of the library") { engine.state.value.current?.song?.id == "other" }
    }

    @Test fun nextKeepsWaitingWhereTheLibraryHasNothing() {
        val answer = slowServer()
        on { player.next() }
        Thread.sleep(3_500)
        answer.complete(listOf(song("one")))
        await("the late pick") { engine.state.value.current?.song?.id == "one" }
    }

    @Test fun nextThatWasTakenBackLeavesTheServerItsTime() {
        backend.library = listOf(song("other"))
        val answer = slowServer()
        on { player.next() }
        Thread.sleep(300)
        on { player.seekTo(0.5f) }
        Thread.sleep(3_500)
        answer.complete(listOf(song("one")))
        await("the pick") { ids().size > 1 }
        assertEquals(listOf("seed", "one"), ids())
        assertEquals("seed", engine.state.value.current?.song?.id)
    }

    @Test fun nextCountsOnlyOnce() {
        val answer = slowServer()
        on { player.next() }
        answer.complete(listOf(song("one")))
        await("the pick") { engine.state.value.current?.song?.id == "one" }
        on { player.jumpTo(0) }
        runBlocking { container.settingsStore.setAutoplayRadio(false) }
        await("the picks to leave") { ids() == listOf("seed") }
        runBlocking { container.settingsStore.setAutoplayRadio(true) }
        await("new picks") { ids().size > 1 }
        Thread.sleep(300)
        assertEquals("seed", engine.state.value.current?.song?.id)
    }

    @Test fun nextIsForgottenWhenTheSongIsToRepeat() {
        val answer = slowServer()
        on { player.next(); player.cycleRepeat(); player.cycleRepeat() }
        answer.complete(listOf(song("one")))
        await("the pick") { ids().size > 1 }
        Thread.sleep(300)
        assertEquals("seed", engine.state.value.current?.song?.id)
    }

    @Test fun nextGoesOnToASongAddedMeanwhileAndFromThereToo() {
        val answer = slowServer()
        on { player.next(); player.addToQueue(song("mine")) }
        await("the added song") { engine.state.value.current?.song?.id == "mine" }
        on { player.next() }
        // the first question may still be open, the one for the added song is answered
        await("a pick after it") { engine.state.value.index == 2 }
        assertEquals("rmine-0", engine.state.value.current?.song?.id)
        answer.complete(emptyList())
    }

    @Test fun nextGoesOnOnceTheRestOfTheLibraryIsThere() {
        val rest = CompletableDeferred<List<Song>>()
        on { player.playSongs(SongQueue(listOf(song("seed"))) { rest.await() }, null, false) }
        await("the first song") { engine.state.value.current?.song?.id == "seed" }
        on { player.next() }
        assertEquals("seed", engine.state.value.current?.song?.id)
        rest.complete(listOf(song("seed"), song("second"), song("third")))
        await("the second song") { engine.state.value.current?.song?.id == "second" }
    }

    @Test fun nextAsksAgainAtOnceWhenNothingCameBack() {
        answerNothingAtFirst()
        on { player.play(song("seed")) }
        await("the first request") { backend.requestedSeeds.size == 1 }
        // pressed again while the first round may still end, which asks for nothing new
        await("the first pick") { if (engine.state.value.index == 0) player.next(); engine.state.value.index == 1 }
        assertEquals(2, backend.requestedSeeds.size)
    }

    @Test fun nextStaysOnTheLastSongWithoutAutoplay() {
        runBlocking { container.settingsStore.setAutoplayRadio(false) }
        on { player.play(song("seed")) }
        Thread.sleep(300)
        on { player.next() }
        Thread.sleep(300)
        assertEquals(listOf("seed"), ids())
        assertEquals(0, backend.requestedSeeds.size)
    }

    private fun endTheSong() = on {
        engine.phase = EnginePhase.ENDED
        engine.at(10_000)
        engine.events.tryEmit(EngineEvent.Ended)
    }

    @Test fun laterRefillsStillUseAnExplicitlyQueuedSong() {
        on { player.play(song("seed")) }
        await("initial autoplay batch") { ids().size == 1 + com.aurora.music.data.Autoplay.BATCH }
        backend.requestedSeeds.clear()

        on { player.jumpTo(ids().lastIndex) }
        await("second autoplay batch") { ids().size > 1 + com.aurora.music.data.Autoplay.BATCH }
        assertTrue("Original seed missing from ${backend.requestedSeeds}", "seed" in backend.requestedSeeds)
    }

    @Test fun privatePlaybackIgnoresTheRecentlyPlayedRecordingWhenRanking() {
        val recent = song("source-id").copy(title = "Radio 0", artist = "Artist 0")
        container.playHistory.recordListening(recent, 90_000)
        on { player.play(song("normal")) }
        await("personalized autoplay batch") { ids().size > 1 }
        assertTrue(ids()[1] != "rnormal-0")

        runBlocking { container.settingsStore.setPrivateSession(true) }
        on { player.play(song("private")) }
        await("private autoplay batch") { ids().firstOrNull() == "private" && ids().size > 1 }
        assertEquals("rprivate-0", ids()[1])
    }

    @Test fun localSkipsAffectPlaybackOnlyWithInsightsEnabledOutsidePrivateSession() {
        fun firstPick(seed: String): String {
            on { player.play(song(seed)) }
            await("autoplay after $seed") { ids().firstOrNull() == seed && ids().size > 1 }
            return ids()[1]
        }

        assertEquals("rdisabled-0", firstPick("disabled"))
        assertEquals(0, on { skipReads })
        runBlocking { container.settingsStore.setInsightsEnabled(true) }
        assertTrue(firstPick("enabled") != "renabled-0")
        assertEquals(1, on { skipReads })
        runBlocking { container.settingsStore.setPrivateSession(true) }
        assertEquals("rprivate-0", firstPick("private"))
        assertEquals(1, on { skipReads })
    }

    @Test fun startingWithSmartShuffleIncludesAutoplayPicksBehindTheTappedRow() {
        val songs = (0..6).map { song("s$it") }
        on { player.playCollection("playlist", "p", songs, 3, songs.size, CollectionShuffle.SMART) }
        await("smart picks from the new collection") { player.state.value.smartPicks.isNotEmpty() }
        val queue = on { ids() }
        assertEquals("s3", queue.first())
        assertEquals(listOf(3, 6, 9), queue.indices.filter { queue[it] in player.state.value.smartPicks })
        on { player.playCollection("playlist", "p", songs, 1, songs.size, CollectionShuffle.SHUFFLE) }
        await("plain shuffle clears the picks") { ids().first() == "s1" && !player.state.value.smartShuffle }
        assertEquals(songs.map { it.id }.toSet(), on { ids().toSet() })
    }

    @Test fun aSecondShuffleTapMixesPicksInAndAThirdTakesThemOut() {
        val mine = (0..6).map { "s$it" }
        on { player.playAll(mine.map { song(it) }, 0) }
        on { player.toggleShuffle() }
        await("shuffle") { player.state.value.shuffle }
        assertEquals(false, player.state.value.smartShuffle)

        on { player.toggleShuffle() }
        val picks = com.aurora.music.data.Autoplay.smartCount(6)
        await("the picks mixed in") { engine.state.value.entries.size == 7 + picks }
        await("the marks") { player.state.value.smartShuffle && player.state.value.smartPicks.size == picks }
        val queue = ids()
        assertEquals(listOf(3, 6, 9), queue.indices.filter { queue[it] !in mine })

        on { player.toggleShuffle() }
        await("shuffle off and the picks gone") { !engine.state.value.shuffle && engine.state.value.entries.size == 7 }
        assertEquals(mine, ids())
        await("the marks gone") { !player.state.value.smartShuffle && player.state.value.smartPicks.isEmpty() }
    }

    @Test fun smartShuffleRefillsOnceWhenPlaybackReachesTheLastAvailablePick() {
        backend.station = { seed -> listOf(song("new-$seed")) }
        val songs = (0 until 18).map { song("s$it") }
        on { player.playCollection("playlist", "p", songs, 0, songs.size, CollectionShuffle.SMART) }
        await("the partial station batch") { player.state.value.smartPicks.size == 1 }
        val originalQueue = on { ids() }
        val firstPick = originalQueue.indexOfFirst { it in player.state.value.smartPicks }
        val requests = backend.requestedSeeds.size
        on { player.jumpTo(firstPick) }
        await("another pick after playing the last one") { player.state.value.smartPicks.size == 2 }
        val queue = on { ids() }
        assertEquals(listOf(3, 6), queue.indices.filter { queue[it] in player.state.value.smartPicks })
        assertEquals(originalQueue.take(firstPick + 1), queue.take(firstPick + 1))
        assertEquals(originalQueue[firstPick], engine.state.value.current?.song?.id)
        assertEquals(originalQueue.filter { it !in player.state.value.smartPicks }, queue.filter { it !in player.state.value.smartPicks })
        repeat(3) { tick -> on { engine.at((tick + 1) * 1000L) } }
        assertEquals(requests + 1, backend.requestedSeeds.size)
    }

    @Test fun smartShuffleRechecksAShortenedQueueBeforeInserting() {
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        backend.station = {
            if (waiting.complete(Unit)) {
                release.await()
                (1..3).map { song("stale-$it") }
            } else listOf(song("fresh"))
        }
        val songs = (0..6).map { song("s$it") }
        on { player.playCollection("playlist", "p", songs, 0, songs.size, CollectionShuffle.SMART) }
        await("delayed station request") { waiting.isCompleted }
        on { repeat(4) { player.removeFromQueue(1) } }
        val remaining = on { ids() }
        release.complete(Unit)

        await("one pick for the remaining pair") { player.state.value.smartPicks == setOf("fresh") }
        assertEquals(remaining + "fresh", on { ids() })
        assertEquals(songs.first().id, engine.state.value.current?.song?.id)
    }

    @Test fun removingTheOnlySmartPickFillsItsSlotWithADifferentSong() {
        val alternatives = listOf(song("pick-a"), song("pick-b"))
        backend.station = { alternatives }
        val songs = (0..2).map { song("s$it") }
        on { player.playCollection("playlist", "p", songs, 0, songs.size, CollectionShuffle.SMART) }
        await("one smart pick after the pair") { ids().size == 4 && ids().last() in player.state.value.smartPicks }
        val queue = on { ids() }
        val replacement = alternatives.single { it.id != queue.last() }.id
        val requests = backend.requestedSeeds.size
        on { player.removeFromQueue(3) }
        await("refilled smart slot") { backend.requestedSeeds.size > requests && ids().size == 4 }
        assertEquals(queue.take(3) + replacement, on { ids() })
    }

    @Test fun shuffleLeavesAutoplaysPicksAfterYourSongs() {
        on { player.playAll(listOf(song("s0"), song("s1"), song("s2")), 0) }
        on { player.jumpTo(2) }
        await("autoplay's picks") { engine.state.value.entries.size == 3 + com.aurora.music.data.Autoplay.BATCH }
        on { player.jumpTo(0) }
        await("on the first song") { engine.state.value.index == 0 }
        val picks = ids().drop(3)

        on { player.toggleShuffle() }
        // the playing song, your other two in some order, then the picks as they came
        await("the picks back after yours") { engine.state.value.shuffle && ids().drop(3) == picks }
        assertEquals(setOf("s1", "s2"), ids().subList(1, 3).toSet())
        await("the heading after yours") { player.state.value.autoplayFrom == 3 }
    }

    @Test fun repeatKeepsAutoplayOutUntilItIsTurnedOff() {
        on {
            player.playAll(listOf(song("s0"), song("s1"), song("s2")), 0)
            player.cycleRepeat() // all
            player.jumpTo(2)
        }
        Thread.sleep(500)
        assertEquals(0, backend.requestedSeeds.size)
        assertEquals(3, ids().size)

        on { player.cycleRepeat(); player.cycleRepeat() } // one, then off
        await("autoplay once repeat is off") { engine.state.value.entries.size > 3 }
    }
}
