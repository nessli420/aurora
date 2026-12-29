package com.aurora.music.diagnostics

import com.aurora.music.util.AppLog
import com.aurora.music.util.FileLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class DiagnosticRecorderTest {
    @get:Rule val temp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir by lazy { File(temp.root, "diagnostics") }
    private val everything = DiagnosticArea.entries.toSet()

    @After fun leaveNothingRunning() { Diagnostics.recording = null; scope.cancel() }

    private fun recorder(maxBytes: Long = 1_000_000, probes: List<DiagnosticProbe> = emptyList()) =
        DiagnosticRecorder(dir, scope, { listOf("system: a test") }, { listOf("somebody") }, { probes }, maxBytes)

    private suspend fun DiagnosticRecorder.untilStopped() = withTimeout(10_000) { state.first { it.phase == DiagnosticPhase.STOPPED } }

    private fun saved(name: String?) = File(dir, name!!).readLines()

    @Test fun recordsFromStartToStopAndSaves() = runBlocking {
        val recorder = recorder()
        Diagnostics.action { "before" }
        assertTrue(recorder.start(everything, names = false))
        assertFalse("one at a time", recorder.start(everything, names = false))
        Diagnostics.action { "pressed play as Somebody" }
        Diagnostics.write(DiagnosticArea.PLAYBACK, DiagnosticLevel.ERROR, "stopped", IllegalStateException("token=abc123"))
        AppLog.w("AuroraPlayback", "from the log, ‹A Title›")
        recorder.mark()
        assertNull("it still runs", recorder.save())
        recorder.stop()
        Diagnostics.action { "after" }
        val state = recorder.state.value
        assertEquals(DiagnosticPhase.STOPPED, state.phase)
        assertEquals(4, state.counts.events)
        assertEquals(2, state.counts.warnings)
        assertEquals(1, state.counts.errors)
        val lines = saved(recorder.save())
        assertEquals(DiagnosticPhase.IDLE, recorder.state.value.phase)
        assertEquals("# Aurora diagnostic", lines.first())
        assertTrue("# system: a test" in lines)
        val text = lines.joinToString("\n")
        assertTrue(text, "action: pressed play as [hidden]" in text)
        assertTrue(text, "E playback: stopped\n    java.lang.IllegalStateException: token=[secret]\n    at " in text)
        assertTrue(text, "W playback: AuroraPlayback: from the log, [name]" in text)
        assertTrue(text, DiagnosticRecorder.MARK in text)
        assertTrue(text, lines.last().endsWith("(stopped)"))
        for (left in listOf("before", "after", "abc123", "Title")) assertFalse(left, left in text)
    }

    @Test fun recordsOnlyWhatWasChosen() = runBlocking {
        val recorder = recorder()
        assertFalse("nothing to record", recorder.start(emptySet(), false))
        recorder.start(setOf(DiagnosticArea.AUDIO), false)
        assertFalse(Diagnostics.records(DiagnosticArea.PLAYBACK))
        Diagnostics.note(DiagnosticArea.PLAYBACK) { "not this" }
        AppLog.d("AuroraPlayback", "nor this")
        Diagnostics.note(DiagnosticArea.AUDIO) { "this" }
        recorder.stop()
        assertEquals(1, recorder.state.value.counts.events)
    }

    @Test fun namesASongOnlyWhereAskedAndNumbersItOtherwise() = runBlocking {
        val recorder = recorder()
        assertEquals("a song", Diagnostics.song("a", "Title", "Artist"))
        recorder.start(everything, names = false)
        assertEquals(listOf("song 1", "song 2", "song 1"), listOf("a", "b", "a").map { Diagnostics.song(it, "Title", "Artist") })
        recorder.stop()
        recorder.discard()
        recorder.start(everything, names = true)
        Diagnostics.action { Diagnostics.song("a", "Title", "Artist") }
        recorder.stop()
        assertTrue(recorder.state.value.counts.recent.single().endsWith("action: song 1 “Title – Artist”"))
    }

    @Test fun stopsByItselfWhenItIsFull() = runBlocking {
        val recorder = recorder(maxBytes = 2_000)
        recorder.start(everything, false)
        repeat(200) { Diagnostics.action { "something that happened $it" } }
        assertEquals(DiagnosticEnd.FULL, recorder.untilStopped().end)
        assertTrue(saved(recorder.save()).last().contains("largest size"))
    }

    @Test fun discardingLeavesNothingBehind() = runBlocking {
        val recorder = recorder()
        recorder.start(everything, false)
        recorder.stop()
        recorder.discard()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertEquals(DiagnosticState(), recorder.state.value)
        assertTrue(recorder.start(everything, false))
    }

    @Test fun keepsWhatACrashLeftBehind() = runBlocking {
        recorder().start(everything, false)
        Diagnostics.action { "the last thing" }
        Diagnostics.crashed("main", IllegalStateException("broken"))
        // the app is gone without a stop; this is the next time it opens
        Diagnostics.recording!!.close()
        Diagnostics.recording = null
        val logs = DiagnosticLogs(dir, FileLog(File(temp.root, "logs"), echo = false))
        assertEquals("a draft is no saved recording", emptyList<DiagnosticLog>(), logs.list())
        recorder().recover()
        val log = logs.list().single()
        assertTrue(log.interrupted)
        assertEquals(2, log.events)
        assertEquals(1, log.problems)
        val text = logs.read(log).joinToString("\n")
        assertTrue(text, "the last thing" in text && "crashed on main" in text && "IllegalStateException: broken" in text)
    }

    @Test fun aRunningRecordingIsLeftAlone() = runBlocking {
        val recorder = recorder()
        recorder.start(everything, false)
        recorder.recover()
        assertEquals(DiagnosticPhase.RECORDING, recorder.state.value.phase)
        recorder.stop()
        assertTrue(recorder.save() != null)
    }

    @Test fun saysSoWhenItCannotBeWritten() = runBlocking {
        temp.newFile("diagnostics")
        val recorder = recorder()
        assertFalse(recorder.start(everything, false))
        assertTrue(recorder.state.value.failed)
        assertFalse(Diagnostics.records(DiagnosticArea.APP))
    }

    // a packaged app comes without some classes of java
    @Test fun startsAlsoWhenTheDeviceCannotBeDescribed() = runBlocking {
        val recorder = DiagnosticRecorder(dir, scope, { throw NoClassDefFoundError("com/sun/management/OperatingSystemMXBean") })
        assertTrue(recorder.start(everything, names = false))
        recorder.stop()
        assertTrue("# the device could not be described" in saved(recorder.save()))
    }

    @Test fun watchersRunOnlyWhileRecordingAndMayBreak() = runBlocking {
        var watching = 0
        val recorder = recorder(probes = listOf(
            DiagnosticProbe(DiagnosticArea.APP) { watching++; try { awaitCancellation() } finally { watching-- } },
            DiagnosticProbe(DiagnosticArea.AUDIO) { error("broken") }))
        assertEquals(0, watching)
        recorder.start(setOf(DiagnosticArea.APP, DiagnosticArea.AUDIO), false)
        withTimeout(10_000) { recorder.state.first { it.counts.warnings == 1 } }
        assertEquals(1, watching)
        recorder.stop()
        withTimeout(10_000) { while (watching != 0) kotlinx.coroutines.delay(10) }
    }

    @Test fun theAppsOwnLogIsCleanedOnItsWayOut() = runBlocking {
        val appLog = FileLog(File(temp.root, "logs"), echo = false)
        val logs = DiagnosticLogs(dir, appLog) { listOf("somebody") }
        appLog.write(AppLog.Level.DEBUG, "Resolver", "Matched ‹A Title› for somebody", null)
        appLog.write(AppLog.Level.WARN, "Scan", "failed", IllegalStateException("/home/somebody/Song.mp3"))
        val log = logs.list().single()
        assertFalse(log.recorded)
        assertEquals(2, log.events)
        assertEquals(1, log.problems)
        val text = ByteArrayOutputStream().also { logs.export(log, it) }.toString()
        assertTrue(text, "Matched [name] for [hidden]" in text && "IllegalStateException: [file].mp3" in text)
        assertTrue(DiagnosticLogs.problems(text.lines()).first().contains("W/Scan: failed"))
        logs.delete(log)
        assertEquals(emptyList<DiagnosticLog>(), logs.list())
    }

    @Test fun problemsKeepTheLinesThatBelongToThem() {
        val lines = listOf("# started: now", "10:00:00.000 I action: play", "    more", "10:00:01.000 E playback: stopped", "    java.lang.Error", "    at a.b", "10:00:02.000 I app: on", "# ended: now")
        assertEquals(lines.subList(3, 6), DiagnosticLogs.problems(lines))
    }

    @Test fun noticesMusicThatStandsStill() = runBlocking {
        val recorder = recorder()
        recorder.start(everything, false)
        val stuck = StuckPlayback(afterMs = 3_000)
        for (second in 0..5) stuck.sample(true, 500, second * 1_000L)
        stuck.sample(true, 900, 6_000)
        for (second in 7..20) stuck.sample(false, 900, second * 1_000L)
        recorder.stop()
        val counts = recorder.state.value.counts
        assertEquals(counts.recent.toString(), 1, counts.warnings)
        assertEquals(2, counts.events)
    }
}
