package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticLevel
import com.aurora.music.diagnostics.DiagnosticPhase
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.DiagnosticLogScreen
import com.aurora.music.ui.screens.settings.DiagnosticLogsScreen
import com.aurora.music.ui.screens.settings.DiagnosticRunScreen
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.util.AppLog
import com.aurora.music.util.FileLog
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DiagnosticScreensTest {
    private val padding = PaddingValues(bottom = 24.dp)

    private fun ComposeUiTest.shows(text: String) = waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeUiTest.press(text: Int) = onNode(hasText(appString(text)) and hasClickAction()).performScrollTo().performClick()
    private fun SkikoComposeUiTest.shot(name: String) = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, name)

    @Test fun aRecordingIsRunStoppedSavedOpenedAndDeleted() = AccountEnvironment().use { environment ->
        val desk = environment.container.diagnostics
        val said = mutableListOf<String>()
        FileLog(environment.container.paths.logs, echo = false).write(AppLog.Level.WARN, "Scan", "Skipping one file", null)
        runSkikoComposeUiTest(size = Size(840f, 1100f)) {
            // null is the page that records, empty the list, anything else the log with that name
            var page by mutableStateOf<String?>(null)
            setContent {
                environment.Content {
                    when (val shown = page) {
                        null -> DiagnosticRunScreen(padding, onBack = {}, confirm = { said += it })
                        "" -> DiagnosticLogsScreen(padding, onBack = {}, onOpen = { page = it }, confirm = { said += it })
                        else -> DiagnosticLogScreen(padding, shown, onBack = { page = "" }, confirm = { said += it })
                    }
                }
            }
            shows(appString(R.string.diag_intro))
            shot("diagnostic-setup")
            // one part left out
            press(R.string.diag_library)
            press(R.string.diag_start)
            shows(appString(R.string.diag_running_note))
            assertTrue(Diagnostics.records(DiagnosticArea.PLAYBACK))
            assertFalse(Diagnostics.records(DiagnosticArea.LIBRARY))
            Diagnostics.note(DiagnosticArea.PLAYBACK) { "current: ${Diagnostics.song("a", "A Title", "Somebody")}, 1 of 12" }
            Diagnostics.note(DiagnosticArea.AUDIO, DiagnosticLevel.WARN) { "the output ran dry 2 times" }
            Diagnostics.write(DiagnosticArea.PLAYBACK, DiagnosticLevel.ERROR, "song 1 failed", IllegalStateException("broken"))
            press(R.string.diag_mark)
            shows("song 1 failed")
            shows("the problem is here")
            shot("diagnostic-running")
            press(R.string.diag_stop)
            shows(appString(R.string.diag_stopped))
            assertEquals(DiagnosticPhase.STOPPED, desk.recorder.state.value.phase)
            shot("diagnostic-stopped")
            press(R.string.diag_save)
            shows(appString(R.string.diag_intro))
            assertEquals(listOf(appString(R.string.diag_saved)), said)

            page = ""
            shows(appString(R.string.diag_app_log_name))
            waitUntil(timeoutMillis = 10_000) { onAllNodes(hasContentDescription(appString(R.string.diag_save_file))).fetchSemanticsNodes().size == 2 }
            shot("diagnostic-logs")
            val log = runBlocking { desk.logs.list().single { it.recorded } }
            assertEquals("the warning, the error and the mark", 3, log.problems)

            page = log.name
            shows("# records: playback, audio, action, network, app")
            assertTrue(onAllNodes(hasText("A Title", substring = true)).fetchSemanticsNodes().isEmpty())
            shot("diagnostic-log")
            press(R.string.diag_problems)
            shows("java.lang.IllegalStateException: broken")
            assertTrue(onAllNodes(hasText("1 of 12", substring = true)).fetchSemanticsNodes().isEmpty())
            shot("diagnostic-log-problems")
            press(R.string.diag_delete)
            shows(appString(R.string.diag_delete_ask))
            onAllNodes(hasText(appString(R.string.diag_delete)) and hasClickAction())[1].performClick()
            waitUntil(timeoutMillis = 10_000) { page == "" }
            shows(appString(R.string.diag_none))
        }
    }

    @Test fun nothingToRecordCannotBeStartedAndDiscardingStartsOver() = AccountEnvironment().use { environment ->
        val recorder = environment.container.diagnostics.recorder
        runSkikoComposeUiTest(size = Size(380f, 1400f)) {
            setContent { environment.Content { DiagnosticRunScreen(padding, onBack = {}, confirm = {}) } }
            shows(appString(R.string.diag_intro))
            val areas = listOf(R.string.diag_playback, R.string.diag_audio, R.string.diag_actions, R.string.diag_network, R.string.diag_library, R.string.diag_app)
            areas.forEach { press(it) }
            press(R.string.diag_start)
            waitForIdle()
            assertEquals(DiagnosticPhase.IDLE, recorder.state.value.phase)
            press(R.string.diag_app)
            press(R.string.diag_start)
            shows(appString(R.string.diag_running_note))
            shot("diagnostic-running-narrow")
            press(R.string.diag_stop)
            shows(appString(R.string.diag_stopped))
            press(R.string.diag_discard)
            shows(appString(R.string.diag_intro))
            assertTrue(runBlocking { environment.container.diagnostics.logs.list() }.none { it.recorded })
        }
    }
}
