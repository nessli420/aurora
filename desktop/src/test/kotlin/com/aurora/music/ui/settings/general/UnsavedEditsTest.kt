package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runInternalSkikoComposeUiTest
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import com.aurora.music.R
import com.aurora.music.data.ArtistSeparator
import com.aurora.music.data.ArtistSeparators
import com.aurora.music.data.HeadphoneCorrectionCodec
import com.aurora.music.data.SeparatorMatch
import com.aurora.music.data.listening.ListeningObservation
import com.aurora.music.data.routes.OutputDeviceCategory
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.data.tuning.MeasurementTextImporter
import com.aurora.music.data.tuning.TuningFitConfig
import com.aurora.music.data.tuning.TuningFitter
import com.aurora.music.data.tuning.TuningNormalization
import com.aurora.music.data.tuning.TuningProject
import com.aurora.music.data.tuning.TuningProjectCodec
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.ArtistSeparatorsScreen
import com.aurora.music.ui.screens.settings.ListeningLevelsScreen
import com.aurora.music.ui.screens.settings.TuningProjectsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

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

    @Test fun separatorsAskBeforeLeavingAndOutliveTheirPage() {
        val remove = appString(R.string.text_remove_separator_8580c6)
        val own = ArtistSeparators(ArtistSeparators.defaults() + ArtistSeparator("x", SeparatorMatch.SPACED))
        AccountEnvironment { settingsStore.setArtistSeparators(own) }.use { environment ->
            fun stored() = runBlocking { environment.container.settingsStore.artistSeparators.first() }
            var left = 0
            environment.show({ if (shown) ArtistSeparatorsScreen(padding, onBack = { left++ }) }) {
                waitUntilExactlyOneExists(hasText(remove), 10_000)
                goBack()
                assertEquals(1, left)

                press(remove)
                goBack()
                assertEquals(1, left)
                press(appString(R.string.text_keep_editing_d4d9e3))
                leaveAndReturn()
                onNodeWithText(remove).assertDoesNotExist()

                goBack()
                press(appString(R.string.text_leave_without_saving_634bae))
                assertEquals(2, left)
                leaveAndReturn()
                waitUntilExactlyOneExists(hasText(remove), 10_000)
                assertEquals(own, stored())

                press(remove)
                goBack()
                press(appString(R.string.text_save_leave_fc9cb3))
                waitUntil(timeoutMillis = 10_000) { left == 3 }
                assertEquals(ArtistSeparators(), stored())
            }
        }
    }

    private fun ComposeUiTest.menu(entry: Int) {
        onNodeWithContentDescription(appString(R.string.text_actions_for_cf6f1b, "Headphones")).performClick()
        press(appString(entry))
    }

    private fun ComposeUiTest.writeNotes(text: String) {
        menu(R.string.text_project_notes_7b2dc5)
        onNodeWithText(appString(R.string.text_purpose_listening_setup_observations_16e335)).performTextReplacement(text)
        press(appString(R.string.text_apply_cfea41))
    }

    private fun tuning(pickSave: (String, String) -> File? = { _, _ -> null }, test: ComposeUiTest.(stored: () -> TuningProject) -> Unit) {
        AccountEnvironment { settingsStore.saveTuningProject(TuningProjectCodec.create("Headphones", 1)).getOrThrow() }.use { environment ->
            environment.show({ if (shown) TuningProjectsScreen(padding, onBack = {}, onOpenRack = {}, pickSave = pickSave) }) {
                test { runBlocking { environment.container.settingsStore.tuningProjects.first() }.single() }
            }
        }
    }

    @Test fun tuningEditsOutliveTheirPageUntilTheyAreSavedOrGivenUp() = tuning { stored ->
        val unsaved = appString(R.string.text_unsaved_changes_292672)
        press("Headphones")
        writeNotes("new pads")
        onNodeWithText("new pads").assertExists()

        leaveAndReturn()
        waitUntilExactlyOneExists(hasText(unsaved), 10_000)
        press("Headphones")
        onNodeWithText("new pads").assertExists()
        onNodeWithText(unsaved).assertExists()
        assertEquals("", stored().notes)

        menu(R.string.text_undo_39fc72)
        onNodeWithText("new pads").assertDoesNotExist()
        writeNotes("old pads")
        goBack()
        press(appString(R.string.text_leave_without_saving_634bae))
        press("Headphones")
        onNodeWithText("old pads").assertDoesNotExist()

        writeNotes("velour pads")
        press(appString(R.string.text_save_project_2dd802))
        waitUntil(timeoutMillis = 10_000) { stored().notes == "velour pads" }
        leaveAndReturn()
        waitUntilExactlyOneExists(hasText("Headphones"), 10_000)
        onNodeWithText(unsaved).assertDoesNotExist()
    }

    @Test fun aTuningProjectIsWrittenToTheChosenFile() {
        val folder = createTempDirectory("aurora-tuning").toFile()
        val target = File(folder, "Headphones.json")
        val suggestions = mutableListOf<String>()
        try {
            tuning(pickSave = { _, name -> suggestions += name; target.takeIf { suggestions.size > 1 } }) { stored ->
                val export = R.string.text_save_export_project_json_9f2b2c
                press("Headphones")
                writeNotes("new pads")
                menu(export)
                waitUntil(timeoutMillis = 10_000) { suggestions.size == 1 }
                assertEquals("new pads", stored().notes)
                assertTrue(folder.list().isNullOrEmpty())

                menu(export)
                waitUntilExactlyOneExists(hasText(appString(R.string.text_project_exported_4c0502)), 10_000)
                assertEquals(listOf("Headphones.json", "Headphones.json"), suggestions)
                assertEquals(stored(), TuningProjectCodec.decodeProject(target.readText()).getOrThrow())
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun aFitWithMoreFiltersThanACorrectionTakesSaysSo() {
        fun measured(shift: Int) = MeasurementTextImporter.parse((0..480).joinToString("\n") { "${20 * 1000.0.pow(it / 480.0)} ${4 * sin(2 * PI * (it + shift) / 20)}" }).getOrThrow()
        val project = TuningProjectCodec.create("Rippled", 1).copy(measurementLeft = measured(0), measurementRight = measured(3),
            config = TuningFitConfig(bandBudget = 100, normalization = TuningNormalization.NONE, smoothingOctaves = 0.0))
        val fitted = project.copy(generatedFit = runBlocking { TuningFitter.fit(project) })
        assertTrue(fitted.generatedFit!!.channels.sumOf { it.bands.size } > HeadphoneCorrectionCodec.MAX_FILTERS)
        AccountEnvironment { settingsStore.saveTuningProject(fitted).getOrThrow() }.use { environment ->
            environment.show({ TuningProjectsScreen(padding, onBack = {}, onOpenRack = {}) }) {
                press("Rippled")
                press(appString(R.string.text_review_append_to_rack_8cbb43))
                waitUntilExactlyOneExists(hasText(appString(R.string.correction_from_tuning_limit)), 10_000)
                onNodeWithText(appString(R.string.correction_from_tuning)).assertIsNotEnabled()
                onNodeWithText(appString(R.string.correction_from_tuning_note)).assertDoesNotExist()
            }
        }
    }

    @Test fun aRefusedCalibrationStaysInItsEditor() {
        val output = ProcessingRoute(ProcessingRouteKind.ANDROID, "android:22:" + "a".repeat(64), "DAC", category = OutputDeviceCategory.USB)
        AccountEnvironment().use { environment ->
            val levels = environment.container.listeningLevels
            val routes = environment.container.settingsStore.processingRoutes
            fun play() {
                routes.publish(output)
                levels.observe(ListeningObservation(routes.current, playing = true, postDsp = null, downstreamGain = null, volumeIndex = 10,
                    volumeMuted = false, pathSupported = true, volumeMaximum = 15))
            }
            play()
            environment.show({
                val holder = rememberSaveableStateHolder()
                if (shown) holder.SaveableStateProvider("levels") { ListeningLevelsScreen(padding, onBack = {}) }
            }) {
                val save = appString(R.string.text_save_calibration_a1068b)
                press(appString(R.string.text_add_calibration_d9508f))
                mapOf(R.string.text_headphone_name_3e45cb to "Studio", R.string.text_sensitivity_031cfc to "98,5",
                    R.string.text_impedance_ohms_3727d3 to "32", R.string.text_dac_output_v_rms_full_scale_sine_28c8da to "1,25",
                    R.string.text_dac_gain_setting_4940ab to "Low", R.string.text_additional_gain_db_b50044 to "0",
                    R.string.text_hardware_attenuation_db_a52110 to "0", R.string.levels_desktop_hardware_points to "10=-3,5",
                    R.string.text_calibration_source_50c2e0 to "Data sheet", R.string.text_estimated_uncertainty_db_99228f to "4",
                ).forEach { (label, text) -> onNodeWithText(appString(label)).performTextReplacement(text) }

                routes.publish(ProcessingRoute())
                press(save)
                waitUntilExactlyOneExists(hasText("A stable headphone output must be playing."), 10_000)
                leaveAndReturn()
                onNodeWithText("Studio").assertExists()
                onNodeWithText("1,25").assertExists()

                play()
                press(save)
                waitUntilDoesNotExist(hasText(save), 10_000)
                val profile = levels.state.value.profiles.single()
                assertEquals("Studio", profile.name)
                assertEquals(98.5, profile.sensitivityDb, 0.0)
                assertEquals(-3.5, profile.volumeCurve.single().attenuationDb, 0.0)
                assertEquals(output.key, profile.routeKey)
            }
        }
    }
}
