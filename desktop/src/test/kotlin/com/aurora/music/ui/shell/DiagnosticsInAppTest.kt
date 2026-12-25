package com.aurora.music.ui.shell

import com.aurora.music.R
import com.aurora.music.diagnostics.DiagnosticPhase
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The pages where people find them, with a recording that goes on while they are somewhere else. */
class DiagnosticsInAppTest {
    private fun ShellScene.awaits(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!done()) {
            if (System.currentTimeMillis() > until) fail("never $what: ${labels().map { it.first }}")
            settle(100)
        }
    }

    private fun ShellScene.awaits(text: String) = awaits(text) { labels().any { text in it.first } }

    private fun record(width: Int) = ShellScene("diagnostics-$width", ShellPlayer(ShellFixtures.playing), width, 3000, seed = { applySession(authenticator.local()) }).use { scene ->
        val desk = scene.container.diagnostics
        val run = appString(R.string.diag_run_title)
        scene.awaitRoute(Routes.HOME)
        scene.navigate(Routes.SETTINGS)
        scene.shot("settings")
        scene.click(run)
        scene.click(appString(R.string.diag_start))
        scene.awaits("recording") { desk.recorder.state.value.phase == DiagnosticPhase.RECORDING }
        scene.navigate(Routes.LIBRARY)
        scene.navigate(Routes.SETTINGS)
        scene.awaits(appString(R.string.diag_running))
        assertEquals(DiagnosticPhase.RECORDING, desk.recorder.state.value.phase)
        scene.click(run)
        scene.click(appString(R.string.diag_stop))
        scene.click(appString(R.string.diag_save))
        scene.awaits("saved") { runBlocking { desk.logs.list() }.any { it.recorded } }
        scene.navigate(Routes.SETTINGS)
        scene.click(appString(R.string.diag_logs_title))
        scene.awaits(appString(R.string.diag_recorded))
        val row = scene.labels().last { it.first.startsWith("Events: ") }.second
        scene.click(row.x, row.y)
        scene.awaits("# Aurora diagnostic")
        scene.awaits("page ${Routes.LIBRARY}")
        scene.shot("log")
        scene.click(appString(R.string.diag_delete))
        scene.awaits(appString(R.string.diag_delete_ask))
        val confirm = scene.labels().last { it.first == appString(R.string.diag_delete) }.second
        scene.click(confirm.x, confirm.y)
        scene.awaits(appString(R.string.diag_none))
        assertTrue(runBlocking { desk.logs.list() }.none { it.recorded })
    }

    @Test fun besideTheSettings() = record(1440)

    @Test fun asPagesOfTheirOwn() = record(900)
}
