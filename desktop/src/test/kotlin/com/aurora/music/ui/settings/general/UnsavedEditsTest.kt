package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runInternalSkikoComposeUiTest
import androidx.compose.ui.test.waitUntilExactlyOneExists
import com.aurora.music.R
import com.aurora.music.data.tuning.TuningProject
import com.aurora.music.data.tuning.TuningProjectCodec
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.TuningProjectsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

@OptIn(ExperimentalTestApi::class, InternalTestApi::class, InternalComposeUiApi::class)
class UnsavedEditsTest {
    private val padding = PaddingValues()
    private var shown by mutableStateOf(true)

    // the default dispatcher lets loaded data change the page from other threads while it is being drawn, the app never does
    private fun AccountEnvironment.show(page: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) =
        runInternalSkikoComposeUiTest(width = 840, height = 2400, coroutineDispatcher = StandardTestDispatcher()) {
            setContent { Content { page() } }
            test()
        }

    // a click on another settings row takes the page away like this
    private fun ComposeUiTest.leaveAndReturn() {
        shown = false
        waitForIdle()
        shown = true
        waitForIdle()
    }

    private fun ComposeUiTest.press(text: String) { waitUntilExactlyOneExists(hasText(text), 10_000); onNodeWithText(text).performClick() }
    private fun ComposeUiTest.goBack() { onNodeWithContentDescription(appString(R.string.text_back_b52b36)).performClick() }

    private fun ComposeUiTest.writeNotes(text: String) {
        press(appString(R.string.text_project_notes_7b2dc5))
        onNodeWithText(appString(R.string.text_purpose_listening_setup_observations_16e335)).performTextReplacement(text)
        press(appString(R.string.text_use_notes_415641))
    }

    private fun tuning(pickSave: (String, String) -> File? = { _, _ -> null }, test: ComposeUiTest.(stored: () -> TuningProject) -> Unit) {
        AccountEnvironment { settingsStore.saveTuningProject(TuningProjectCodec.create("Headphones", 1)).getOrThrow() }.use { environment ->
            environment.show({ if (shown) TuningProjectsScreen(padding, onBack = {}, onOpenRack = {}, pickSave = pickSave) }) {
                test { runBlocking { environment.container.settingsStore.tuningProjects.first() }.single() }
            }
        }
    }

    @Test fun aTuningProjectIsWrittenToTheChosenFile() {
        val folder = createTempDirectory("aurora-tuning").toFile()
        val target = File(folder, "Headphones.json")
        val suggestions = mutableListOf<String>()
        try {
            tuning(pickSave = { _, name -> suggestions += name; target.takeIf { suggestions.size > 1 } }) { stored ->
                val export = appString(R.string.text_save_export_project_json_9f2b2c)
                press("Headphones")
                writeNotes("new pads")
                press(export)
                waitUntil(timeoutMillis = 10_000) { suggestions.size == 1 }
                assertEquals("new pads", stored().notes)
                assertTrue(folder.list().isNullOrEmpty())

                press(export)
                waitUntilExactlyOneExists(hasText(appString(R.string.text_project_exported_4c0502)), 10_000)
                assertEquals(listOf("Headphones.json", "Headphones.json"), suggestions)
                assertEquals(stored(), TuningProjectCodec.decodeProject(target.readText()).getOrThrow())
            }
        } finally { folder.deleteRecursively() }
    }

}
