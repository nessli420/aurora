package com.aurora.music.desktop.audio

import com.aurora.music.data.DspMode
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.desktop.platform.preferencesStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.pow

class EngineSettingsBinderTest {
    @Test fun storedPlaybackAndDspSettingsReachTheEngine() {
        val directory = Files.createTempDirectory("aurora-settings").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val backend = FakeBackend()
        val engine = DesktopPlaybackEngine(backend)
        try {
            val store = SettingsStore(preferencesStore(File(directory, "aurora_settings.preferences_pb"), scope),
                directory, directory)
            store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, "android:0:" + "a".repeat(64), "DAC"))
            runBlocking { store.setHeadphoneCorrection(HeadphoneCorrection("HD 600", ParsedEq(-2f, emptyList()))).getOrThrow() }
            val applied = CompletableDeferred<Unit>()
            val observingEngine = object : PlaybackEngine by engine {
                override fun configure(config: EngineConfig) {
                    engine.configure(config)
                    if (config.replayGain.mode == 2) applied.complete(Unit)
                }
            }
            observingEngine.bindSettings(store, scope)
            // two songs that have nothing in common keep their loudness unless somebody chose another curve
            assertEquals("POWER", runBlocking { store.playbackPrefs.first() }.crossfadeCurve)
            runBlocking {
                store.setDspMode(DspMode.CUSTOM)
                store.setDspPreamp(-6f)
                store.setCrossfade(4)
                store.setCrossfadeCurve("SMOOTH")
                store.setReplayGain(2)
                withTimeout(15_000) { applied.await() }
            }
            assertEquals(4_000, engine.config.crossfadeMs)
            assertEquals("SMOOTH", engine.config.crossfadeCurve)
            assertEquals(2, engine.config.replayGain.mode)
            Tracks().use { tracks ->
                val file = tracks.wav("level", 48_000, 16, 9_600) { _, _ -> 16_384 }
                EventLog(engine).use { log ->
                    engine.setQueue(listOf(tracks.song(file)))
                    log.await { EngineEvent.Ended in it }
                }
            }
            val heard = backend.last.heardFloats()
            assertEquals(0.5 * 10.0.pow((-6.0 - 2.0) / 20.0), heard[heard.size - 2].toDouble(), 1e-6)
            assertTrue(engine.state.value.processing.dspActive)
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            engine.close()
            directory.deleteRecursively()
        }
    }
}
