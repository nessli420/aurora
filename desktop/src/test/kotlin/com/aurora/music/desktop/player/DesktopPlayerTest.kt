package com.aurora.music.desktop.player

import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.ListenBrainzScrobbler
import com.aurora.music.data.LoudnessSince
import com.aurora.music.data.LoudnessState
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.QueueStore
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.loudnessState
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SonicEngine
import com.aurora.music.data.SonicFeatures
import com.aurora.music.data.SonicStore
import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.toSavedTrack
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.audio.DesktopPlaybackEngine
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.audio.QueueEntry
import com.aurora.music.desktop.audio.ShuffleTarget
import com.aurora.music.desktop.audio.Tracks
import com.aurora.music.desktop.audio.TransitionReason
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.DesktopSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import com.aurora.music.desktop.audio.RepeatMode as EngineRepeat
import com.aurora.music.mix.MixAnalyzer
import com.aurora.music.playback.PcmConstants
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofState

class DesktopPlayerTest {
    private val root: File = Files.createTempDirectory("aurora-player").toFile()
    private val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val ready = MutableStateFlow<Boolean?>(null)
    private val epoch = MutableStateFlow(0)
    @Volatile private var account = "subsonic|alice"
    private val players = mutableListOf<DesktopPlayer>()

    @After fun tearDown() {
        players.forEach { player -> on { player.close() } }
        scope.cancel()
        container.closeAndJoin()
        executor.shutdownNow()
        root.deleteRecursively()
    }

    private fun deps(queueStore: QueueStore = container.queueStore) = container.testDependencies()
        .copy(scope = scope, queueStore = queueStore, sessionReady = ready, accountEpoch = epoch, accountKey = { account })

    private fun player(engine: PlaybackEngine = FakeEngine(), deps: PlayerDependencies = deps()): DesktopPlayer =
        on { DesktopPlayer(engine, deps) }.also { players += it; settle() }

    private fun <T> on(block: () -> T): T = runBlocking(dispatcher) { block() }

    private fun settle() = repeat(3) { on { } }

    private fun waitFor(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!on(condition)) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            Thread.sleep(10)
        }
    }

    private fun FakeEngine.ids() = state.value.entries.map { it.song.id }

    @Test fun speedAndPitchGoToTheEngineInOneCall() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.setSpeed(1.27f); player.setPitch(3); player.setPitch(3); player.setPitch(-9) }
        assertEquals(listOf(1.25f to 0, 1.25f to 3, 1.25f to -6), engine.paces.toList())
        waitFor { player.state.value.keepPitch }
        assertEquals(-6, on { player.state.value.heardPitch })
        on { player.playAll(listOf(song("a")), 0) }
        assertEquals("a new queue keeps both", 1.25f to -6, engine.paces.last())
        engine.paces.clear()
        on { player.resetSpeedPitch() }
        assertEquals(listOf(1f to 0), engine.paces.toList())
        assertEquals(0, on { player.state.value.pitch })
    }

    @Test fun aPitchThatFollowsTheSpeedIsNotCalledSet() {
        assertEquals(0, PlayerUiState(pitch = 3, keepPitch = false).heardPitch)
        assertEquals(3, PlayerUiState(pitch = 3).heardPitch)
    }

    private fun DesktopPlayer.queueIds() = on { state.value.queue.map { it.id } }

    @Test fun movingOnToAHalfHeardBookGoesOnInTheFileItWasLeftIn() {
        fun part(id: String, item: String, startMs: Long, resumeMs: Long?) = song(id).copy(spokenPart =
            com.aurora.music.model.SpokenPart(item, startMs, 60_000, resumeMs = resumeMs, totalDurationMs = 120_000))
        val engine = FakeEngine()
        val player = player(engine)
        val queue = listOf(part("episode", "show", 0, null), part("one", "book", 0, 72_500), part("two", "book", 60_000, 72_500))
        on { player.playAll(queue, 0) }
        settle()
        on { engine.next() }
        waitFor { engine.state.value.let { it.current?.song?.id == "two" && it.positionMs == 12_500L } }
        // a queue started on a picked file plays that file
        on { player.playAll(queue, 1) }
        settle()
        assertEquals("one", engine.state.value.current?.song?.id)
        assertEquals(0L, engine.state.value.positionMs)
    }

    @Test fun aQueueStartedAgainOnTheSameEpisodeStillGoesOnInTheNextOne() {
        fun episode(id: String, resumeMs: Long?) = song(id).copy(spokenPart =
            com.aurora.music.model.SpokenPart(id, 0, 60_000, resumeMs = resumeMs, isPodcast = true, totalDurationMs = 60_000))
        val engine = FakeEngine()
        val player = player(engine)
        val queue = listOf(episode("one", null), episode("two", 20_000))
        repeat(2) { on { player.playAll(queue, 0) }; settle() }
        on { engine.next() }
        waitFor { engine.state.value.let { it.current?.song?.id == "two" && it.positionMs == 20_000L } }
    }

    @Test fun anEpisodeLeftBeforeItsPlaceWasReachedKeepsThatPlace() {
        fun episode(id: String) = song(id).copy(spokenPart =
            com.aurora.music.model.SpokenPart(id, 0, 60_000, isPodcast = true, totalDurationMs = 60_000))
        fun followed(id: String) = song("podcast:$id").copy(durationSec = 1_800)
        val points = container.resumePoints
        points.recordSpoken(episode("two").spokenPart!!, 20_000)
        points.record("podcast:two", 900, 1_800)
        for (queue in listOf(listOf(episode("one"), episode("two"), episode("three")), listOf(followed("one"), followed("two"), followed("three")))) {
            val engine = FakeEngine()
            // a seek takes a moment to arrive
            val player = player(object : PlaybackEngine by engine {
                override fun seekTo(index: Int, positionMs: Long) = Unit
                override fun seekTo(positionMs: Long) = Unit
            })
            on { player.playAll(queue, 0) }
            on { engine.at(50_000) }
            settle()
            on { engine.next() }
            settle()
            on { engine.at(400) }
            settle()
            on { engine.next() }
            settle()
            assertEquals(queue[2].id, engine.state.value.current?.song?.id)
        }
        assertEquals(20_000L, points.spokenPositionMs(episode("two").spokenPart!!))
        assertEquals(900, points.positionSec("podcast:two"))
    }

    @Test fun anEpisodeOrLongMixThatIsStillLoadedGoesOnWhereItWasWhenPickedAgain() {
        for (long in listOf(song("podcast:loaded"), song("loadedMix")).map { it.copy(durationSec = 1_800) }) {
            val engine = FakeEngine()
            val player = player(engine)
            on { player.playAll(listOf(long), 0) }
            settle()
            on { engine.at(900_000) }
            settle()
            on { player.playAll(listOf(long, song("next")), 0) }
            settle()
            assertEquals(long.id, 900_000L, engine.state.value.positionMs)
            assertEquals(long.id, 900, container.resumePoints.positionSec(long.id))
        }
    }

    @Test fun anEpisodeThatPlayedToItsEndStartsOver() {
        fun episode(id: String) = song(id).copy(spokenPart = com.aurora.music.model.SpokenPart(id, 0, 60_000, isPodcast = true, totalDurationMs = 60_000))
        for (eventFirst in listOf(true, false)) {
            val engine = FakeEngine()
            val player = player(engine)
            val queue = listOf(episode("one$eventFirst"), episode("two"))
            on { player.playAll(queue, 0) }
            on { engine.at(59_800) }
            settle()
            val (from, to) = engine.state.value.entries
            val moved = EngineEvent.Transition(from, to, TransitionReason.AUTO, null)
            if (eventFirst) { engine.events.tryEmit(moved); settle() }
            on { engine.next() }
            settle()
            if (!eventFirst) { engine.events.tryEmit(moved); settle() }
            on { player.playAll(queue, 0) }
            settle()
            assertEquals("event first: $eventFirst", 0L, engine.state.value.positionMs)
        }
    }

    @Test fun undoReplacementRestoresThePausedOccurrencePositionAndCollection() {
        val engine = FakeEngine()
        val player = player(engine)
        val previous = listOf(song("a"), song("b"), song("a"))
        on {
            player.playCollection("playlist", "p", previous, 2, previous.size)
            engine.pause()
            engine.at(14_729)
            engine.setRepeat(EngineRepeat.ONE)
        }
        val before = engine.state.value
        val origin = on { player.state.value.origin }
        on {
            player.shufflePlay(songs(5))
            player.undoQueueReplacement(requireNotNull(player.queueUndo.value))
        }
        assertEquals(before.entries.map { it.song }, engine.state.value.entries.map { it.song })
        assertEquals(2, engine.state.value.index)
        assertEquals(14_729L, engine.state.value.positionMs)
        assertFalse(engine.state.value.playWhenReady)
        assertFalse(engine.state.value.shuffle)
        assertEquals(EngineRepeat.ONE, engine.state.value.repeat)
        assertEquals(origin, on { player.state.value.origin })
        assertNull(player.queueUndo.value)
    }

    @Test fun onlyTheLatestReplacementCanUndoAndItsShuffleOrderSurvives() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.play(song("first")); player.shufflePlay(songs(6)) }
        val stale = requireNotNull(player.queueUndo.value)
        val shuffled = engine.ids()
        on { player.play(song("last")); player.undoQueueReplacement(stale) }
        assertEquals(listOf("last"), engine.ids())
        on { player.undoQueueReplacement(requireNotNull(player.queueUndo.value)) }
        assertEquals(shuffled, engine.ids())
        assertEquals(songs(6).map { it.id }, engine.state.value.shuffleRestoreIds)
        assertTrue(engine.state.value.playWhenReady)
        on { player.play(song("local")); player.playFromConnect(songs(3), 1) }
        assertNull(player.queueUndo.value)
        on { player.play(song("new")); player.stopPlayback() }
        assertNull(player.queueUndo.value)
    }

    @Test fun aQueueFromAnotherDeviceStartsAtItsPlaceWhateverPlayedBefore() {
        val engine = FakeEngine()
        val player = player(engine)
        val handed = listOf(song("intro"), song("long").copy(durationSec = 400))
        on { player.play(song("old")) }
        settle()
        assertEquals(200, on { player.state.value.durationSec })
        on { player.playFromConnect(handed, 1, 100_000) }
        assertEquals("long", engine.state.value.current?.song?.id)
        assertEquals(100_000L, engine.state.value.positionMs)
        assertTrue(engine.state.value.playWhenReady)
        // what was paused over there stays paused, and a radio station has no place to go on from
        on { player.playFromConnect(handed, 1, 250_000, play = false) }
        assertFalse(on { player.state.value.isPlaying })
        settle()
        assertEquals(250_000L, engine.state.value.positionMs)
        assertFalse(engine.state.value.playWhenReady)
        on { player.playFromConnect(listOf(song("radio:one").copy(durationSec = 0)), 0, 900_000) }
        assertEquals(0L, engine.state.value.positionMs)
    }

    @Test fun seekingRightAfterPickingASongUsesItsOwnLength() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.play(song("old")) }
        settle()
        on { player.play(song("long").copy(durationSec = 400)); player.seekTo(0.5f) }
        assertEquals(200_000L, engine.state.value.positionMs)
        settle()
        on { player.shufflePlay(listOf(song("longer").copy(durationSec = 600))); player.seekTo(0.5f) }
        assertEquals(300_000L, engine.state.value.positionMs)
    }

    @Test fun explicitCollectionModesKeepThePickedRowAndResetThePreviousMode() {
        val engine = FakeEngine()
        val player = player(engine)
        val songs = songs(8)
        on { player.playCollection("liked", "all", songs, 5, songs.size, CollectionShuffle.SMART) }
        settle()
        assertEquals("s5", engine.ids().first())
        assertEquals("liked:all", on { player.state.value.origin })
        assertTrue(on { player.state.value.smartShuffle })
        assertEquals(songs.map { it.id }, engine.state.value.shuffleRestoreIds)
        on { player.playCollection("playlist", "p", songs, null, songs.size, CollectionShuffle.SHUFFLE) }
        settle()
        assertEquals("playlist:p", on { player.state.value.origin })
        assertTrue(engine.state.value.shuffle)
        assertFalse(on { player.state.value.smartShuffle })
        val token = requireNotNull(player.queueUndo.value)
        on { player.undoQueueReplacement(token) }
        settle()
        assertEquals("s5", on { player.state.value.current.id })
        assertTrue(on { player.state.value.smartShuffle })
        on { player.playCollection("playlist", "p", songs, null, songs.size, CollectionShuffle.OFF) }
        settle()
        assertEquals(songs.map { it.id }, engine.ids())
        assertEquals("s0", on { player.state.value.current.id })
        assertFalse(on { player.state.value.shuffle || player.state.value.smartShuffle })
    }

    @Test fun shufflePlayRemembersTheOriginalOrderForRestore() {
        val engine = FakeEngine()
        val player = player(engine)
        val songs = songs(8)
        on { player.shufflePlay(songs) }
        settle()
        val shuffled = engine.state.value
        assertTrue(shuffled.shuffle)
        assertEquals(songs.map { it.id }.sorted(), engine.ids().sorted())
        assertEquals(songs.map { it.id }, shuffled.shuffleRestoreIds)
        assertEquals(engine.ids(), player.queueIds())
        val current = shuffled.current!!.song.id
        // shuffle with autoplay comes between shuffle and off
        on { player.toggleShuffle(); player.toggleShuffle() }
        settle()
        assertFalse(engine.state.value.shuffle)
        assertEquals(songs.map { it.id }, engine.ids())
        assertEquals(current, engine.state.value.current!!.song.id)
        assertEquals(songs.map { it.id }, player.queueIds())
        assertFalse(on { player.state.value.shuffle })
    }

    @Test fun quickLiveShuffleTapsCycleInOrderAndKeepThePlayingOccurrence() {
        val engine = FakeEngine()
        val commands = ArrayDeque<() -> Unit>()
        val delayed = object : PlaybackEngine by engine {
            override fun setShuffle(target: ShuffleTarget, originalOrder: List<String>?) {
                commands.addLast { engine.setShuffle(target, originalOrder) }
            }
        }
        fun flushCommands() {
            while (commands.isNotEmpty()) commands.removeFirst()()
        }
        val player = player(delayed)
        val tracks = songs(8)
        on {
            player.playAll(listOf(song("previous")))
            player.playCollection("playlist", "live", tracks, 3, tracks.size)
            flushCommands()
            engine.at(83_000)
        }
        settle()
        val playing = requireNotNull(engine.state.value.current)
        val undo = requireNotNull(player.queueUndo.value)
        on {
            player.toggleShuffle()
            player.toggleShuffle()
            flushCommands()
        }
        settle()
        assertTrue(on { player.state.value.smartShuffle })
        assertTrue(engine.state.value.shuffle)
        assertEquals(playing, engine.state.value.entries.first())
        on { player.toggleShuffle(); flushCommands() }
        settle()
        assertFalse(on { player.state.value.shuffle || player.state.value.smartShuffle })
        assertEquals(tracks.map { it.id }, engine.ids())
        assertEquals(playing, engine.state.value.current)
        assertEquals(83_000L, engine.state.value.positionMs)
        assertTrue(engine.state.value.effectivelyPlaying)
        assertEquals("playlist:live", on { player.state.value.origin })
        assertEquals(undo, player.queueUndo.value)

        on {
            player.toggleShuffle()
            player.toggleShuffle()
            player.playCollection("playlist", "replacement", tracks, null, tracks.size, CollectionShuffle.SHUFFLE)
            flushCommands()
        }
        settle()
        assertEquals("playlist:replacement", on { player.state.value.origin })
        assertTrue(engine.state.value.shuffle)
        assertFalse(on { player.state.value.smartShuffle })

        on {
            player.playCollection("playlist", "ordered", tracks, null, tracks.size, CollectionShuffle.OFF)
            player.toggleShuffle()
            flushCommands()
        }
        settle()
        on { flushCommands() }
        settle()
        assertTrue(engine.state.value.shuffle)
        assertFalse(on { player.state.value.smartShuffle })
    }

    @Test fun togglingShuffleMovesTheCurrentTrackFirstAndRestoresAroundIt() {
        val engine = FakeEngine()
        val player = player(engine)
        val songs = songs(6)
        on { player.playAll(songs, 3) }
        on { player.toggleShuffle() }
        settle()
        assertEquals("s3", engine.ids().first())
        assertEquals(0, on { player.state.value.currentIndex })
        // shuffle with autoplay comes between shuffle and off
        on { player.toggleShuffle(); player.toggleShuffle() }
        settle()
        assertEquals(songs.map { it.id }, engine.ids())
        assertEquals(3, engine.state.value.index)
        assertEquals("s3", on { player.state.value.current.id })
    }

    @Test fun shuffleAskedForOnOrOffFromOutsideNeverStopsAtSmartShuffle() {
        val engine = FakeEngine()
        val player = player(engine)
        val songs = songs(8)
        on { player.shufflePlay(songs) }
        settle()
        on { player.setShuffle(true) }
        settle()
        assertTrue(engine.state.value.shuffle)
        assertFalse(on { player.state.value.smartShuffle })
        on { player.setShuffle(false) }
        settle()
        assertFalse(on { player.state.value.let { it.shuffle || it.smartShuffle } })
        assertEquals(songs.map { it.id }, engine.ids())
        on { player.setShuffle(true) }
        settle()
        val order = engine.ids()
        assertTrue(on { player.state.value.shuffle })
        // smart shuffle counts as on, and goes with its picks
        on { player.toggleShuffle() }
        settle()
        assertTrue(on { player.state.value.smartShuffle })
        on { player.setShuffle(true) }
        settle()
        assertTrue(on { player.state.value.smartShuffle })
        assertEquals(order, engine.ids())
        on { player.setShuffle(false) }
        settle()
        assertFalse(on { player.state.value.let { it.shuffle || it.smartShuffle } })
        assertEquals(songs.map { it.id }, engine.ids())
    }

    @Test fun shuffleTurnedOffRightAfterAShuffledQueueStartedIsShown() {
        val engine = FakeEngine()
        val commands = ArrayDeque<() -> Unit>()
        val delayed = object : PlaybackEngine by engine {
            override fun setQueue(songs: List<com.aurora.music.model.Song>, startIndex: Int, startPositionMs: Long, play: Boolean) {
                commands.addLast { engine.setQueue(songs, startIndex, startPositionMs, play) }
            }
            override fun setShuffle(target: ShuffleTarget, originalOrder: List<String>?) {
                commands.addLast { engine.setShuffle(target, originalOrder) }
            }
        }
        val player = player(delayed)
        val songs = songs(8)
        on {
            player.shufflePlay(songs)
            player.setShuffle(false)
            while (commands.isNotEmpty()) commands.removeFirst()()
            engine.at(5_000)
        }
        settle()
        assertEquals(songs.map { it.id }, player.queueIds())
        on { assertFalse(player.state.value.shuffle); assertEquals(5f, player.state.value.positionSec, 0f) }
    }

    @Test fun whatTheListenerStartsIsToldApartFromTheNextSong() {
        val player = player()
        val songs = List(4) { song("s$it") }
        fun counts(what: () -> Unit): Boolean {
            val before = on { player.starts.next() }
            on(what)
            settle()
            return !on { player.starts.isLast(before) }
        }
        assertTrue(counts { player.playAll(songs) })
        assertTrue(counts { player.playCollection("playlist", "p", songs, 1, songs.size) })
        assertTrue(counts { player.shuffleCollection("playlist", "p", songs, songs.size) })
        assertTrue(counts { player.jumpTo(2) })
        assertFalse(counts { player.previous() })
        assertFalse(counts { player.next() })
        assertFalse(counts { player.togglePlay() })
        assertFalse(counts { player.addToQueue(song("more")) })
    }

    @Test fun aRadioThatStillLooksForSongsGivesWayToWhatIsStartedMeanwhile() {
        val library = List(3) { song("r$it").copy(streamUrl = "https://example.invalid/$it") }
        val store = SonicStore(root).apply { selectAccount("a") }
        library.forEachIndexed { i, song -> store.put(song.id, FloatArray(SonicFeatures.DIMS) { d -> ((i + 2) * (d + 3) % 7).toFloat() }, "a") }
        var read = CompletableDeferred<Unit>()
        val sonic = SonicEngine(store, { read.await(); library }, { "a" }, MixAnalyzer(root, { error("everything is analysed") }))
        val player = player(deps = deps().copy(sonic = sonic))
        for (radio in listOf<(com.aurora.music.model.Song, (String) -> Unit) -> Unit>(player::startSonicRadio, player::startAutoDj)) {
            read = CompletableDeferred()
            val said = CopyOnWriteArrayList<String>()
            on { radio(library[0]) { said += "first: $it" } }
            on { player.play(song("picked")) }
            // it doesn't hold up another one either
            on { radio(library[1]) { said += "second: $it" } }
            read.complete(Unit)
            waitFor { player.state.value.current.id == "r1" }
            settle()
            assertEquals("$said", 1, said.size)
            assertTrue("$said", said.single().startsWith("second"))
        }
    }

    @Test fun playAllTurnsShuffleOffWithoutReorderingTheNewQueue() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.shufflePlay(songs(5)) }
        val fresh = List(4) { song("n$it") }
        on { player.playAll(fresh, 2) }
        settle()
        assertFalse(engine.state.value.shuffle)
        assertEquals(fresh.map { it.id }, engine.ids())
        assertEquals("n2", on { player.state.value.current.id })
    }

    @Test fun previousRestartsPastFourSecondsAndOtherwiseStepsBack() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(songs(4), 2) }
        on { engine.at(4_500) }
        on { player.previous() }
        assertEquals(2, engine.state.value.index)
        assertEquals(0L, engine.state.value.positionMs)
        on { engine.at(3_000) }
        on { player.previous() }
        assertEquals(1, engine.state.value.index)
        on { player.jumpTo(0) }
        on { engine.at(1_000) }
        on { player.previous() }
        assertEquals(0, engine.state.value.index)
    }

    @Test fun clearQueueKeepsHistoryAndTheCurrentTrack() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(songs(6), 2) }
        settle()
        on { player.clearQueue() }
        settle()
        assertEquals(listOf("s0", "s1", "s2"), engine.ids())
        assertEquals(2, engine.state.value.index)
        assertEquals(listOf("s0", "s1", "s2"), player.queueIds())
    }

    @Test fun queueEditsFollowPlayOrder() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.addToQueue(song("first")) }
        settle()
        assertEquals(listOf("first"), engine.ids())
        assertTrue(engine.state.value.playWhenReady)
        on { player.addToQueue(song("last")) }
        on { player.playNext(song("next")) }
        on { player.moveQueueItem(2, 0) }
        on { player.removeFromQueue(2) }
        settle()
        assertEquals(listOf("last", "first"), engine.ids())
        assertEquals(listOf("last", "first"), player.queueIds())
        assertEquals("first", on { player.state.value.current.id })
    }

    @Test fun undoingAHiddenSongPutsItsCopiesBackAroundTheSongThatPlays() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(listOf(song("a"), song("b"), song("a"), song("c")), 1) }
        on { engine.at(31_000) }
        settle()
        val undo = on { player.dropFromQueue { it.id == "a" } }
        settle()
        assertEquals(listOf("b", "c"), engine.ids())
        on { player.addToQueue(song("late")) }
        on { undo() }
        settle()
        assertEquals(listOf("a", "b", "a", "c", "late"), engine.ids())
        assertEquals("b", on { player.state.value.current.id })
        assertEquals(31_000L, engine.state.value.positionMs)
        on { undo() }
        assertEquals("a second undo changes nothing", 5, engine.ids().size)
    }

    @Test fun undoingABlockedArtistGoesOnWhereTheEmptiedQueueStopped() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(songs(3), 1) }
        on { engine.at(42_000) }
        settle()
        val undo = on { player.dropFromQueue { true } }
        settle()
        assertTrue(engine.ids().isEmpty())
        on { undo() }
        settle()
        assertEquals(songs(3).map { it.id }, engine.ids())
        assertEquals(1, engine.state.value.index)
        assertEquals(42_000L, engine.state.value.positionMs)
        assertTrue(engine.state.value.playWhenReady)
    }

    @Test fun undoingAHiddenSongLeavesAnotherQueueAlone() {
        val engine = FakeEngine()
        val player = player(engine)
        for (blocked in listOf("s1", null)) {
            on { player.playAll(songs(3), 0) }
            settle()
            val undo = on { player.dropFromQueue { blocked == null || it.id == blocked } }
            settle()
            on { player.playAll(listOf(song("s0"), song("x"), song("s2")), 0) }
            on { undo() }
            settle()
            on { undo() }
            assertEquals(listOf("s0", "x", "s2"), engine.ids())
        }
    }

    @Test fun aSongPutBackKeepsItsPlaceInTheOrderBeforeShuffle() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(songs(6), 0) }
        on { player.toggleShuffle() }
        settle()
        val shuffled = engine.ids()
        val undo = on { player.dropFromQueue { it.id == "s3" } }
        settle()
        on { undo() }
        settle()
        assertEquals(shuffled, engine.ids())
        assertEquals(songs(6).map { it.id }, engine.state.value.shuffleRestoreIds)
    }

    @Test fun aMatchPickedAfterItsSongEndedLeavesTheNextSongAlone() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(listOf(song("a"), song("b")), 0) }
        on { engine.next() }
        settle()
        on { player.swapCurrent(song("copy"), replacing = "a") }
        settle()
        assertEquals(listOf("a", "b"), engine.ids())
        on { player.swapCurrent(song("copy"), replacing = "b") }
        settle()
        assertEquals(listOf("a", "copy"), engine.ids())
    }

    @Test fun severalSongsJoinTheQueueInTheOrderGiven() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playNext(songs(3)) }
        settle()
        assertEquals("an empty queue starts with them", listOf("s0", "s1", "s2"), engine.ids())
        assertEquals(0, engine.state.value.index)
        on { player.addToQueue(listOf(song("a"), song("b"))) }
        on { player.playNext(listOf(song("x"), song("y"))) }
        settle()
        assertEquals(listOf("s0", "x", "y", "s1", "s2", "a", "b"), engine.ids())
        assertEquals("s0", on { player.state.value.current.id })
    }

    @Test fun everySeekTakesTheMusicVideoAlong() {
        val seeks = CopyOnWriteArrayList<Long>()
        val video = object : com.aurora.music.desktop.video.CompanionVideo({ error("resolver") }, { null }, { error("source") }, { error("http") }, root) {
            override fun sync(audioMs: Long, playing: Boolean, speed: Float, forceSeek: Boolean) { if (forceSeek) seeks += audioMs }
        }
        val engine = FakeEngine()
        val player = player(engine, deps().copy(companion = video))
        on { player.play(song("a")) }
        settle()
        val entry = requireNotNull(engine.state.value.current)
        engine.events.tryEmit(EngineEvent.Discontinuity(entry, 1_000, 60_000))
        engine.events.tryEmit(EngineEvent.Discontinuity(entry, 60_000, 60_900))
        settle()
        assertEquals(listOf(60_000L, 60_900L), seeks.toList())
    }

    @Test fun aPreviewPausesThePlayerAndBorrowsAnExclusiveDevice() {
        runBlocking { container.desktopSettings.setExclusiveMode(true) }
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { player.exclusiveOutput.value }
        on { player.playAll(songs(2), 0) }
        settle()
        val waiting = PausedForPreview(player)
        engine.calls.clear()
        on { waiting.hold() }
        settle()
        assertEquals(listOf("pause", "setOutput(null, false, briefly)"), engine.calls.toList())
        assertFalse(on { player.state.value.isPlaying })
        on { waiting.release(resume = true) }
        settle()
        assertEquals("setOutput(null, true)", engine.calls.last())
        assertTrue(on { player.state.value.isPlaying })
    }

    @Test fun anExclusiveDeviceStaysSharedUntilNobodyElseNeedsIt() {
        runBlocking { container.desktopSettings.setExclusiveMode(true) }
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { "setOutput(null, true)" in engine.calls }
        engine.calls.clear()
        on { player.shareOutput(true) }
        // a preview comes and goes while a mix plays, and the listener picks another device
        on { player.shareOutput(true); player.shareOutput(false) }
        on { player.setPreferredDevice("dac") }
        waitFor { "setOutput(dac, false, briefly)" in engine.calls }
        assertEquals(listOf("setOutput(null, false, briefly)", "setOutput(dac, false, briefly)"), engine.calls.toList())
        on { player.shareOutput(false) }
        assertEquals("setOutput(dac, true)", engine.calls.last())
    }

    @Test fun queuePersistsAndRestoresWithTheShuffleOrder() {
        ready.value = true
        val engine = FakeEngine()
        val first = player(engine)
        val songs = songs(7)
        on { first.playAll(songs, 2) }
        on { first.toggleShuffle() }
        on { first.cycleRepeat() }
        on { engine.at(42_000) }
        on { first.togglePlay() }
        settle()
        val physical = engine.ids()
        assertEquals("s2", physical.first())
        container.queueStore.flushNow()
        assertFalse("#shuffle-order" in File(root, "Local/queue_state.json").readText())

        val store = QueueStore(File(root, "Local"))
        assertEquals(songs.map { it.id }, store.get("subsonic|alice")?.shuffleOrder)
        val restoredEngine = FakeEngine(kotlin.random.Random(99))
        val second = player(restoredEngine, deps(store))
        waitFor { restoredEngine.state.value.entries.isNotEmpty() }
        settle()
        val restored = restoredEngine.state.value
        assertEquals(physical, restoredEngine.ids())
        assertEquals(0, restored.index)
        assertEquals(42_000L, restored.positionMs)
        assertFalse(restored.playWhenReady)
        assertEquals(EngineRepeat.ALL, restored.repeat)
        assertTrue(restored.shuffle)
        assertEquals(songs.map { it.id }, restored.shuffleRestoreIds)
        val ui = on { second.state.value }
        assertEquals(physical, ui.queue.map { it.id })
        assertEquals(RepeatMode.ALL, ui.repeat)
        assertTrue(ui.shuffle)
        assertFalse(ui.isPlaying)
        assertEquals(42f, ui.positionSec)
        // shuffle with autoplay comes between shuffle and off
        on { second.toggleShuffle(); second.toggleShuffle() }
        settle()
        assertEquals(songs.map { it.id }, restoredEngine.ids())
        assertEquals("s2", restoredEngine.state.value.current!!.song.id)
        assertNull(store.get("subsonic|alice")?.shuffleOrder)
    }

    @Test fun aSeekWhilePausedIsSavedRightAway() {
        val engine = FakeEngine()
        val player = player(engine)
        on { player.playAll(songs(3), 0) }
        on { engine.at(60_000) }
        on { player.togglePlay() }
        settle()
        on { engine.at(180_000) }
        settle()
        assertEquals(180, container.queueStore.get(account)?.positionSec)
    }

    @Test fun legacyShuffleOrderEntriesMigrateIntoTheSavedQueue() {
        val songs = songs(5)
        val physical = listOf(3, 0, 4, 1, 2).map { songs[it].id }
        val store = container.queueStore
        store.save("subsonic|alice", SavedQueue(physical.map { song(it).toSavedTrack() }, currentIndex = 1, positionSec = 9, shuffle = true))
        store.save("subsonic|alice#shuffle-order", SavedQueue(songs.map { SavedTrack(id = it.id) }))
        store.save("subsonic|bob#shuffle-order", SavedQueue(listOf(SavedTrack(id = "x"))))
        ready.value = true
        val engine = FakeEngine()
        player(engine)
        waitFor { engine.state.value.entries.isNotEmpty() }
        settle()
        assertEquals(physical, engine.ids())
        assertEquals(1, engine.state.value.index)
        assertTrue(engine.state.value.shuffle)
        assertEquals(songs.map { it.id }, engine.state.value.shuffleRestoreIds)
        assertNull(store.get("subsonic|alice#shuffle-order"))
        assertEquals(songs.map { it.id }, store.get("subsonic|alice")?.shuffleOrder)
        store.flushNow()
        val reloaded = QueueStore(File(root, "Local"))
        assertNull(reloaded.get("subsonic|alice#shuffle-order"))
        assertEquals(songs.map { it.id }, reloaded.get("subsonic|alice")?.shuffleOrder)
        account = "subsonic|bob"
        epoch.value = 1
        waitFor { store.get("subsonic|bob#shuffle-order") == null }
        assertNull(store.get("subsonic|bob"))
    }

    @Test fun accountSwitchSavesTheOutgoingQueueAndRestoresTheIncomingOne() {
        ready.value = true
        val engine = FakeEngine()
        val player = player(engine)
        val alice = songs(4)
        val bob = List(3) { song("b$it") }
        on { player.playAll(alice, 1) }
        settle()
        container.queueStore.save("subsonic|bob", SavedQueue(bob.map { it.toSavedTrack() }, currentIndex = 2, positionSec = 12, repeat = 2))
        account = "subsonic|bob"
        epoch.value = 1
        waitFor { engine.ids() == bob.map { it.id } }
        settle()
        assertEquals(alice.map { it.id }, container.queueStore.get("subsonic|alice")?.tracks?.map { it.id })
        assertEquals(1, container.queueStore.get("subsonic|alice")?.currentIndex)
        assertEquals(bob.map { it.id }, container.queueStore.get("subsonic|bob")?.tracks?.map { it.id })
        val restored = engine.state.value
        assertEquals(2, restored.index)
        assertEquals(12_000L, restored.positionMs)
        assertFalse(restored.playWhenReady)
        assertEquals(EngineRepeat.ONE, restored.repeat)
        val calls = engine.calls.toList()
        assertTrue(calls.lastIndexOf("clear") in calls.indexOf("stop") until calls.lastIndexOf("setQueue"))
        val ui = on { player.state.value }
        assertEquals(bob.map { it.id }, ui.queue.map { it.id })
        assertEquals("b2", ui.current.id)
        assertFalse(ui.isPlaying)
    }

    @Test fun everyPlayIsScrobbledOnceHalfAMinuteOfItWasHeardAndPrivateSessionsAreNot() {
        val bodies = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            bodies += Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"status":"ok"}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        runBlocking { container.settingsStore.saveListenBrainz("token", "alice") }
        val listenBrainz = ListenBrainzScrobbler(container.settingsStore, scope, ListenBrainzClient(http))
        waitFor { listenBrainz.isConnected }
        val engine = FakeEngine()
        var now = 0L
        val player = player(engine, deps().copy(listenBrainz = listenBrainz, uptimeMs = { now }))
        fun count(type: String, title: String) = bodies.count { "\"$type\"" in it && title in it }
        fun listen(seconds: Int, fromMs: Long = engine.positionMs) = repeat(seconds) {
            on { now += 1_000; engine.at(fromMs + (it + 1) * 1_000) }
            settle()
        }

        on { player.playAll(listOf(song("a", "Alpha"), song("b", "Beta"))) }
        settle()
        waitFor { count("playing_now", "Alpha") == 1 }
        listen(31)
        waitFor { count("single", "Alpha") == 1 }
        listen(45, fromMs = 0)
        // the same song over again is another play
        val alpha = engine.state.value.entries[0]
        on { engine.events.tryEmit(EngineEvent.Transition(alpha, alpha, TransitionReason.REPEAT, 200_000)) }
        settle()
        waitFor { count("playing_now", "Alpha") == 2 }
        assertEquals(1, count("single", "Alpha"))
        listen(31, fromMs = 0)
        waitFor { count("single", "Alpha") == 2 }
        // a place further on, picked or restored, says nothing about what was heard
        on { player.next() }
        settle()
        waitFor { count("playing_now", "Beta") == 1 }
        listen(20, fromMs = 120_000)
        // waiting for a lost connection isn't listening either
        on { engine.phase = EnginePhase.BUFFERING; engine.publish() }
        settle()
        repeat(20) { on { now += 1_000; engine.at(engine.positionMs + 1) }; settle() }
        on { engine.phase = EnginePhase.READY; engine.publish() }
        settle()
        runBlocking {
            container.settingsStore.setPrivateSession(true)
            container.settingsStore.privateSession.first { it }
        }
        Thread.sleep(200)
        settle()
        listen(40)
        on { player.jumpTo(0) }
        settle()
        listen(40)
        Thread.sleep(500)
        assertEquals(2, count("single", "Alpha"))
        assertEquals(2, count("playing_now", "Alpha"))
        assertEquals(1, count("playing_now", "Beta"))
        assertEquals(0, count("single", "Beta"))
    }

    @Test fun endOfTrackSleepPausesOnTheNextAutomaticTransition() {
        val engine = FakeEngine()
        val mixFades = CopyOnWriteArrayList<Int>()
        val player = player(engine, deps().copy(mixSleepFade = { mixFades += it }))
        on { player.playAll(songs(3)) }
        on { player.setSleepEndOfTrack() }
        settle()
        assertTrue(on { player.state.value.sleepEndOfTrack })
        assertTrue("no fade into the next song", engine.whole)
        val entries = engine.state.value.entries
        on { engine.events.tryEmit(EngineEvent.Transition(entries[0], entries[1], TransitionReason.SEEK, 5_000)) }
        settle()
        assertTrue(engine.state.value.playWhenReady)
        on { engine.events.tryEmit(EngineEvent.Transition(entries[1], entries[2], TransitionReason.AUTO, 200_000)) }
        settle()
        assertFalse(engine.state.value.playWhenReady)
        assertFalse(on { player.state.value.sleepEndOfTrack })
        assertFalse(engine.whole)
        on { player.setSleepTimer(30) }
        on { player.setSleepTimer(0) }
        assertEquals(listOf("sleepFade(0)", "sleepFade(0)", "sleepFade(0)"), engine.calls.filter { it.startsWith("sleepFade") })
        assertEquals(listOf(0, 0, 0), mixFades.toList())
    }

    @Test fun outputAndVolumeGoToTheEngineAndPersist() {
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { "setOutput(null, false)" in engine.calls }
        on { player.setPreferredDevice("dac") }
        on { player.setExclusiveOutput(true) }
        waitFor { "setOutput(dac, true)" in engine.calls }
        assertEquals("dac", on { player.preferredOutput.value })
        assertTrue(on { player.exclusiveOutput.value })
        on { player.setVolume(0.3f) }
        assertEquals(0.3f, on { player.volume.value })
        assertEquals(0.027f, engine.level, 1e-6f)
        waitFor { runBlocking { container.desktopSettings.volume.first() } == 0.3f }
        assertEquals(400, engine.config.bufferMs)
    }

    @Test fun aVolumeKeyMovesTheVolumeByATenthAndStopsAtBothEnds() {
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { "setOutput(null, false)" in engine.calls }
        fun after(steps: Int): Float = on {
            repeat(kotlin.math.abs(steps)) { player.stepVolume(if (steps > 0) 1 else -1) }
            player.volume.value
        }
        on { player.setVolume(0.5f) }
        assertEquals(0.6f, after(1), 1e-6f)
        assertEquals(0.4f, after(-2), 1e-6f)
        assertEquals(0f, after(-6))
        assertEquals(0.1f, after(1), 1e-6f)
        assertEquals(1f, after(12))
    }

    @Test fun exclusiveModeStaysOffWhenTheEngineCannotUseIt() {
        runBlocking { container.desktopSettings.setExclusiveMode(true) }
        val engine = FakeEngine(exclusiveAvailable = false)
        val player = player(engine)
        waitFor { "setOutput(null, false)" in engine.calls }
        assertFalse(on { player.exclusiveAvailable })
        assertFalse(on { player.exclusiveOutput.value })
        on { player.setExclusiveOutput(true) }
        assertFalse(on { player.exclusiveOutput.value })
        assertTrue(runBlocking { container.desktopSettings.exclusiveMode.first() })
    }

    @Test fun unmuteRestoresTheLastAudibleVolumeAfterARestart() {
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { "setOutput(null, false)" in engine.calls }
        on { player.setVolume(0f) }
        on { player.toggleMute() }
        assertEquals(DesktopSettings.DEFAULT_UNMUTE_VOLUME, on { player.volume.value })
        assertEquals(0.125f, engine.level, 1e-6f)
        on { player.setVolume(0.2f) }
        on { player.toggleMute() }
        assertEquals(0f, engine.level)
        // the engine is told about the one unmute, since a dac may have been quieter than the volume from before
        assertEquals(1, engine.calls.count { it == "unmute" })
        waitFor { runBlocking { container.desktopSettings.volume.first() == 0f && container.desktopSettings.unmuteVolume.first() == 0.2f } }
        val restarted = FakeEngine()
        val again = player(restarted)
        waitFor { again.volume.value == 0f }
        // so does a dac that is unmuted by hand
        waitFor { restarted.volumes.size == 2 }
        assertEquals(0.008f, restarted.volumes[0], 1e-6f)
        assertEquals(0f, restarted.volumes[1])
        on { again.toggleMute() }
        assertEquals(0.008f, restarted.level, 1e-6f)
        assertEquals(0.2f, on { again.volume.value })
    }

    @Test fun theSliderFollowsTheDacUnlessItWasMovedSinceThen() {
        val engine = FakeEngine()
        val player = player(engine)
        waitFor { engine.volumes.size == 2 }
        engine.level = 0.125f
        engine.publish()
        engine.events.tryEmit(EngineEvent.HardwareVolumeChanged(0.125f))
        waitFor { player.volume.value == 0.5f }
        on {
            engine.events.tryEmit(EngineEvent.HardwareVolumeChanged(0.001f))
            player.setVolume(0.3f)
            engine.publish()
        }
        settle()
        assertEquals(0.3f, on { player.volume.value }, 1e-6f)
    }

    @Test fun engineFailuresBecomeMessages() {
        val engine = FakeEngine()
        val player = player(engine)
        val messages = CopyOnWriteArrayList<String>()
        val job = scope.launch { player.messages.collect { messages += it } }
        settle()
        on { engine.events.tryEmit(EngineEvent.OutputFallback("Exclusive mode is unavailable")) }
        waitFor { messages.isNotEmpty() }
        val song = song("a").copy(album = "", playbackSource = PlaybackSourceIdentity(providerLabel = "Jellyfin · home"))
        on { engine.events.tryEmit(EngineEvent.ConnectionLost(QueueEntry(1, song))) }
        waitFor { messages.size == 2 }
        job.cancel()
        assertEquals(listOf("Exclusive mode is unavailable", "Lost the connection to Jellyfin · home."), messages)
    }

    @Test fun realEngineCarriesTheUiThroughTransitionsAndAnAccountSwitch() = Tracks().use { tracks ->
        fun track(id: String) = tracks.song(tracks.wav(id, 48_000, 16, 24_000) { frame, _ -> (frame % 200) * 40 - 4_000 })
        ready.value = true
        val engine = DesktopPlaybackEngine(FakeBackend(speed = 4.0))
        val player = player(engine)
        on { player.playAll(listOf(track("a"), track("b"))) }
        waitFor { player.state.value.current.id == "b" }
        waitFor { engine.state.value.phase == EnginePhase.ENDED }
        settle()
        val ended = on { player.state.value }
        assertEquals(listOf("a", "b"), ended.queue.map { it.id })
        assertEquals(1, ended.currentIndex)
        assertFalse(ended.isPlaying)
        assertEquals(1, container.queueStore.get("subsonic|alice")?.currentIndex)

        val bob = listOf(track("c"), track("d"), track("e"))
        container.queueStore.save("subsonic|bob", SavedQueue(bob.map { it.toSavedTrack() }, currentIndex = 1, shuffle = true))
        account = "subsonic|bob"
        epoch.value = 1
        waitFor { engine.state.value.entries.map { it.song.id } == listOf("c", "d", "e") && engine.state.value.phase == EnginePhase.READY }
        settle()
        val switched = on { player.state.value }
        assertEquals(listOf("c", "d", "e"), switched.queue.map { it.id })
        assertEquals("d", switched.current.id)
        assertTrue(switched.shuffle)
        assertFalse(switched.isPlaying)
        assertEquals(listOf("a", "b"), container.queueStore.get("subsonic|alice")?.tracks?.map { it.id })
        assertEquals(listOf("c", "d", "e"), container.queueStore.get("subsonic|bob")?.tracks?.map { it.id })
        on { player.jumpTo(2) }
        waitFor { engine.state.value.phase == EnginePhase.ENDED }
        settle()
        assertEquals("e", on { player.state.value.current.id })
    }

    // windows will not replace a file the decoder holds, so a tag write on the playing file pauses and resumes around it
    @Test fun rewritingThePlayingFileLetsGoOfItAndResumesInPlace() {
        val engine = FakeEngine()
        val player = player(engine)
        val file = java.io.File(System.getProperty("java.io.tmpdir"), "aurora-release-${System.nanoTime()}.m4a").apply { writeBytes(ByteArray(4)); deleteOnExit() }
        val local = song("local").copy(streamUrl = file.toPath().toUri().toString())
        on { player.playAll(listOf(song("a"), local, song("b")), 1) }
        settle()
        engine.at(42_000)
        var phaseDuringWrite: EnginePhase? = null
        val result = runBlocking { player.releasingFile(file.path) { phaseDuringWrite = engine.state.value.phase; "written" } }
        assertEquals("written", result)
        assertEquals(EnginePhase.IDLE, phaseDuringWrite)
        assertTrue(engine.calls.contains("stop"))
        assertEquals("local", engine.state.value.current!!.song.id)
        assertEquals(42_000, engine.state.value.positionMs)
        assertTrue(engine.state.value.playWhenReady)
        engine.calls.clear()
        runBlocking { player.releasingFile(java.io.File(file.parentFile, "other.m4a").path) { } }
        assertFalse(engine.calls.contains("stop"))
    }

    @Test fun theSpectrumIsTakenOnlyWhileItsPathIsWatched() {
        val engine = FakeEngine()
        val player = player(engine)
        fun taken() = listOf(engine.beforeMeter, engine.afterMeter).map { it.spectrumEnabled }
        listOf(engine.beforeMeter, engine.afterMeter).forEach { it.spectrumEnabled = false }
        val plain = scope.launch { player.signalPath.collect {} }
        val watched = scope.launch { player.measuredPath.collect {} }
        waitFor { taken() == listOf(true, true) }
        watched.cancel()
        waitFor { taken() == listOf(false, false) }
        assertTrue(plain.isActive)
        plain.cancel()
    }

    @Test fun aMixIsNotTakenForTheSongThatWaitsBehindIt() {
        var mixing = true
        val engine = FakeEngine()
        val player = player(engine, deps().copy(mixHeard = { mixing }))
        val watched = listOf(player.signalPath, player.measuredPath)
        val looks = watched.map { path -> scope.launch { path.collect {} } }
        // with nothing in the queue as well as with a song in it
        waitFor { watched.all { it.value.loudnessState == LoudnessState.UNAVAILABLE } }
        on { player.play(song("a")) }
        settle()
        Thread.sleep(1_200)
        assertEquals(listOf(LoudnessState.UNAVAILABLE, LoudnessState.UNAVAILABLE), watched.map { it.value.loudnessState })
        assertTrue(watched.all { it.value.songId == null && it.value.measurements == null })
        mixing = false
        waitFor { watched.none { it.value.loudnessState == LoudnessState.UNAVAILABLE } }
        looks.forEach { it.cancel() }
    }

    @Test fun theBitPerfectCheckIsPartOfTheMeasuredPathWhileItIsLookedAt() {
        var mixing = false
        val player = player(FakeEngine(), deps().copy(mixHeard = { mixing }))
        val paths = scope.launch { launch { player.signalPath.collect {} }; player.measuredPath.collect {} }
        fun told(path: StateFlow<SignalPath>) = path.value.proof?.let { it.state to it.reason }
        Thread.sleep(700)
        assertNull(told(player.measuredPath))
        val look = scope.launch { player.proofWatch.look() }
        waitFor { told(player.measuredPath) == ProofState.UNAVAILABLE to ProofReason.NOTHING_PLAYING }
        mixing = true
        waitFor { told(player.measuredPath) == ProofState.UNAVAILABLE to ProofReason.MIX }
        assertNull(told(player.signalPath))
        look.cancel()
        waitFor { told(player.measuredPath) == null }
        paths.cancel()
    }

    @Test fun loudnessIsMeasuredWhileItIsLookedAt() {
        val engine = FakeEngine()
        val player = player(engine)
        val meters = listOf(engine.beforeMeter, engine.afterMeter)
        fun play() = meters.forEach { it.configure(PcmConstants.ENCODING_PCM_FLOAT, 2, 48_000); it.observe(ByteBuffer.allocate(48_000 * 8).order(ByteOrder.nativeOrder()), 0, 48_000 * 8, 0) }
        fun measured() = play().let { meters.map { it.loudnessSnapshot() != null } }
        assertEquals(listOf(false, false), measured())
        val look = scope.launch { player.loudnessWatch.look() }
        waitFor { measured() == listOf(true, true) }
        player.loudnessWatch.startOver()
        waitFor { measured(); meters.all { it.loudnessSnapshot()?.since == LoudnessSince.HAND } }
        look.cancel()
        waitFor { measured() == listOf(false, false) }
    }
}
