package com.aurora.music.desktop.audio

import com.aurora.music.desktop.player.engineProbes
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticLogs
import com.aurora.music.diagnostics.DiagnosticRecorder
import com.aurora.music.util.FileLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** The real engine with real files, and what a recording has to tell about it afterwards. */
class EngineDiagnosticsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aRecordingTellsWhatTheEngineDid() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tracks = Tracks()
        val first = tracks.wav("Secret Title", 44_100, 16, 44_100 * 3) { frame, _ -> frame % 4_000 }
        val second = tracks.wav("second", 48_000, 24, 48_000 * 3) { frame, _ -> frame % 4_000 }
        val broken = File(temp.root, "broken.flac").apply { writeText("no music") }
        val engine = DesktopPlaybackEngine(FakeBackend(speed = 4.0), random = Random(11))
        val recorder = DiagnosticRecorder(File(temp.root, "d"), scope, probes = { engineProbes(engine) })
        try {
            recorder.start(DiagnosticArea.entries.toSet(), names = false)
            eventually { recorder.state.value.counts.recent.any { "signal path" in it } }
            engine.setQueue(listOf(tracks.song(first), tracks.song(second), tracks.song(broken)))
            engine.await { it.index == 1 }
            engine.pause()
            engine.await { !it.playWhenReady }
            engine.play()
            eventually { recorder.state.value.counts.errors > 0 }
            recorder.stop()
        } finally {
            engine.close()
            tracks.close()
            scope.cancel()
        }
        recorder.save()
        val logs = DiagnosticLogs(File(temp.root, "d"), FileLog(File(temp.root, "logs"), echo = false))
        val text = logs.read(logs.list().single()).joinToString("\n")
        for (wanted in listOf("playback: current: song 1 from file, 1 of 3", "playback: song 1 from file to song 2 from file (auto)", "playback: pause", "playback: play", "Hz", "audio: decoder",
            "song 3 from file failed")) assertTrue("$wanted in\n$text", wanted in text)
        for (left in listOf("Secret", "aurora-engine")) assertFalse("$left in\n$text", left in text)
    }
}
