package com.aurora.music.desktop.player

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.DesktopPlaybackEngine
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.EventLog
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.TransitionReason
import com.aurora.music.desktop.audio.await
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.preferencesStore
import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DesktopAutoplayPlaybackTest {
    private val root = Files.createTempDirectory("aurora-autoplay-playback").toFile()
    private val container = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val engine = DesktopPlaybackEngine(FakeBackend(speed = 2.0))
    private lateinit var player: DesktopPlayer

    @After fun close() {
        if (::player.isInitialized) runBlocking(dispatcher) { player.close() } else engine.close()
        scope.cancel()
        dispatcher.close()
        container.closeAndJoin()
        root.deleteRecursively()
    }

    private fun play(seed: Song, settings: SettingsStore = container.settingsStore) = runBlocking(dispatcher) {
        player = DesktopPlayer(engine, container.testDependencies().copy(scope = scope, settingsStore = settings))
        player.play(seed)
    }

    private fun wav(seconds: Int = 1) = wavBytes(48_000, 2, 16, seconds * 48_000) { frame, _ -> frame % 1_000 }

    // a player that starts before the sign-in is complete takes it for a change of account and stops
    private suspend fun signIn(session: Session) = withTimeout(10_000) {
        container.sessionReady.first { it != null }
        container.applySession(session)
        container.accountEpoch.first { it > 0 }
    }

    private fun firstLocalTrack() = runBlocking {
        val music = File(root, "Music").apply { mkdir() }
        listOf("First", "Second").forEach { File(music, "$it.wav").writeBytes(wav()) }
        signIn(container.authenticator.local())
        container.desktopSettings.addMusicFolder(music.path)
        // the first scan also loads ffmpeg, which can take a busy computer more than ten seconds
        withTimeout(60_000) { container.folderLibrary.revision.first { container.folderLibrary.songs.size == 2 } }
        container.repository.allLibrarySongs(cap = 10).single { it.title == "First" }
    }

    @Test fun freshLocalLibraryContinuesIntoItsOtherTrack() {
        val seed = firstLocalTrack()
        assertTrue(container.sonicStore.snapshot().isEmpty())
        play(seed)
        val finished = engine.await { it.phase == EnginePhase.ENDED && it.index == 1 }
        assertEquals(listOf("First", "Second"), finished.entries.map { it.song.title })
        assertEquals("Second", finished.current?.song?.title)
    }

    @Test fun playbackAtStartupWaitsForTheStoredAutoplayPreference() {
        val seed = firstLocalTrack()
        val readAllowed = CompletableDeferred<Unit>()
        val disk = preferencesStore(File(root, "startup.preferences_pb"), scope)
        val delayed = object : DataStore<Preferences> by disk {
            override val data = disk.data.onStart { readAllowed.await() }
        }
        val settings = SettingsStore(delayed, root, root)
        runBlocking { settings.setAutoplayRadio(false) }
        play(seed, settings)
        val finished = engine.await { it.phase == EnginePhase.ENDED }
        readAllowed.complete(Unit)
        assertEquals(listOf("First"), finished.entries.map { it.song.title })
    }

    @Test fun theDjsNextSetIsHeardFromItsFirstItemEvenWhenTheLastOneRanOut() {
        runBlocking { container.settingsStore.setAutoplayRadio(false) }
        fun tune(id: String, seconds: Int = 1) =
            song(id).copy(durationSec = seconds, streamUrl = File(root, "$id.wav").apply { writeBytes(wav(seconds)) }.toURI().toString())
        fun ranOut(id: String) = engine.await { it.phase == EnginePhase.ENDED && it.current?.song?.id == id }
        fun dj(block: com.aurora.music.ai.DjMode.Queue.() -> Unit) = runBlocking(dispatcher) { player.djQueue.block() }
        EventLog(engine).use { log ->
            fun heard() = log.transitions().map { it.to?.song?.id to it.reason }
            play(tune("a"))
            ranOut("a")
            dj { append(listOf(tune("line"), tune("b"))) }
            ranOut("b")
            assertEquals(listOf("line" to TransitionReason.AUTO, "b" to TransitionReason.AUTO), heard().drop(1))
            dj { playInstead(listOf(tune("line2"), tune("c"))); play() }
            ranOut("c")
            assertEquals(listOf("line2" to TransitionReason.AUTO, "c" to TransitionReason.AUTO), heard().drop(3))
            // and while something plays, straight away; that is long enough not to end first on a busy computer
            dj { append(listOf(tune("d", seconds = 30), tune("e"))) }
            engine.await { it.isPlaying && it.current?.song?.id == "d" }
            dj { playInstead(listOf(tune("line3"), tune("f"))); play() }
            ranOut("f")
            assertEquals(listOf("line3" to TransitionReason.SEEK, "f" to TransitionReason.AUTO), heard().drop(6))
            assertEquals(listOf("a", "line", "b", "line2", "c", "d", "line3", "f"), engine.state.value.entries.map { it.song.id })
        }
    }

    @Test fun lateSubsonicFallbackPlaysItsFirstPick() = checkLateSubsonicFallback(pause = false)

    @Test fun lateSubsonicFallbackRespectsAPause() = checkLateSubsonicFallback(pause = true)

    private fun playFromServer(server: MockWebServer) {
        runBlocking { signIn(Session(server.url("/").toString().trimEnd('/'), "fixture", "salt", "token")) }
        play(song("seed").copy(durationSec = 1, streamUrl = server.url("/rest/stream.view?id=seed").toString()))
    }

    @Test fun subsonicStationContainingOnlyTheSeedContinuesWithAnotherLibraryTrack() {
        val wave = wav()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/rest/stream.view" -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wave))
                    "/rest/getSimilarSongs2.view" -> json(""""similarSongs2":{"song":[{"id":"seed","title":"Seed","artist":"One"}]}""")
                    "/rest/search3.view" -> json(""""searchResult3":{"song":[{"id":"next","title":"Next","artist":"Two","duration":1}]}""")
                    else -> json(""""version":"1.16.1"""")
                }
            }
            server.start()
            playFromServer(server)
            val next = engine.await { it.isPlaying && it.current?.song?.id == "next" }
            assertEquals(listOf("seed", "next"), next.entries.map { it.song.id })
        }
    }

    private fun checkLateSubsonicFallback(pause: Boolean) {
        val responseAllowed = CountDownLatch(1)
        val wave = wav()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/rest/stream.view" -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wave))
                    "/rest/getSimilarSongs2.view" -> json(""""similarSongs2":{"song":[]}""")
                    "/rest/getRandomSongs.view" -> {
                        check(responseAllowed.await(10, TimeUnit.SECONDS))
                        json(""""randomSongs":{"song":[{"id":"first","title":"First","artist":"One","duration":1},{"id":"second","title":"Second","artist":"Two","duration":1}]}""")
                    }
                    else -> json(""""version":"1.16.1"""")
                }
            }
            server.start()
            try {
                playFromServer(server)
                engine.await { it.phase == EnginePhase.ENDED }
                if (pause) {
                    engine.pause()
                    engine.await { !it.playWhenReady }
                }
                responseAllowed.countDown()
                val ready = engine.await { it.index > 0 && it.phase == EnginePhase.READY }
                assertEquals(listOf("seed", "first", "second"), ready.entries.map { it.song.id })
                assertEquals("first", ready.current?.song?.id)
                if (pause) assertFalse(ready.playWhenReady) else assertTrue(ready.isPlaying)
            } finally {
                responseAllowed.countDown()
            }
        }
    }

    private fun json(member: String) = MockResponse().setHeader("Content-Type", "application/json")
        .setBody("""{"subsonic-response":{"status":"ok",$member}}""")
}
