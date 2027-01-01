package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.aurora.music.R
import com.aurora.music.data.ProcessingPresetLibrary
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.appString
import com.aurora.music.playback.compare.AbxTrial
import com.aurora.music.playback.compare.ComparisonChoice
import com.aurora.music.playback.compare.ComparisonLevels
import com.aurora.music.playback.compare.ComparisonMethod
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.playback.compare.ComparisonSelection
import com.aurora.music.playback.compare.ComparisonUiState
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.diagnostics.ComparisonActions
import com.aurora.music.ui.diagnostics.ComparisonContent
import com.aurora.music.ui.diagnostics.report
import com.aurora.music.ui.diagnostics.text
import com.aurora.music.ui.diagnostics.words
import com.aurora.music.ui.screens.settings.ComparisonScreen
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.ui.testing.runPageTest
import com.aurora.music.viewmodel.ComparisonViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ComparisonScreenTest {
    private val original get() = appString(R.string.abx_original)
    private val now get() = appString(R.string.abx_now)
    private val a get() = appString(R.string.abx_side, "A")
    private val b get() = appString(R.string.abx_side, "B")

    private fun AccountEnvironment.show(page: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) =
        runPageTest(size = Size(840f, 1600f)) {
            setContent { Content { page() } }
            test()
        }

    private fun ComposeUiTest.chosen(row: String, name: String) = onAllNodes(hasText(row) and hasText(name)).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.awaitSides(first: String, second: String) = waitUntil(timeoutMillis = 20_000) { chosen(a, first) && chosen(b, second) }
    private fun ComposeUiTest.choose(row: String, to: String) {
        onNodeWithText(row).performClick()
        onNode(hasText(to) and hasAnyAncestor(isPopup())).performClick()
        waitUntil(timeoutMillis = 20_000) { chosen(row, to) }
    }

    @Test fun theChosenSidesSurviveAVisitToAnotherPage() {
        AccountEnvironment(seed = { for (name in listOf("Flat", "Warm", "Bright")) settingsStore.saveProcessingPreset(name).getOrThrow() }).use { environment ->
            val player = FakePlayer()
            var open by mutableStateOf(true)
            environment.show({
                CompositionLocalProvider(LocalPlayer provides player) {
                    val pages = rememberSaveableStateHolder()
                    if (open) pages.SaveableStateProvider("comparison") {
                        ComparisonScreen(PaddingValues(), onBack = {}, onOpenPresets = {}, model = remember { ComparisonViewModel(environment.container, player) })
                    }
                }
            }) {
                awaitSides(original, now)
                waitUntil(timeoutMillis = 20_000) { runCatching { choose(a, "Bright") }.isSuccess }
                awaitSides("Bright", now)
                choose(b, "Flat")

                open = false
                waitForIdle()
                open = true
                awaitSides("Bright", "Flat")
            }
        }
    }

    private class Started(val a: ComparisonChoice, val b: ComparisonChoice, val seconds: Int, val blind: Boolean)
    private fun page(state: ComparisonUiState, song: String = "Song", converts: Boolean = true, select: (ComparisonSelection) -> Unit = {}, guess: (Boolean) -> Unit = {},
        stop: () -> Unit = {}, started: (Started) -> Unit = {}): @Composable () -> Unit = {
        ComparisonContent(PaddingValues(), state, ProcessingPresetLibrary(), song, current = null, exported = null, converts,
            ComparisonActions({}, {}, { a, b, seconds, blind -> started(Started(a, b, seconds, blind)) }, stop, select, guess, {}, {}, {}))
    }

    @Test fun theOriginalAndTheSoundOfNowStartWithoutAPreset() {
        AccountEnvironment().use { environment ->
            var started: Started? = null
            environment.show(page(ComparisonUiState()) { started = it }) {
                awaitSides(original, now)
                onNodeWithText(appString(R.string.abx_save_hint)).assertExists()
                // the other side's sound makes them change places
                choose(a, now)
                awaitSides(now, original)
                onNodeWithText(appString(R.string.abx_pass_mark, 12, 16)).assertDoesNotExist()
                onNodeWithText(appString(R.string.text_blind_abx_16_trials_eab67b)).performClick()
                onNodeWithText(appString(R.string.abx_pass_mark, 12, 16)).assertExists()
                onNodeWithText(appString(R.string.text_start_abx_d3d188)).assertIsEnabled().performClick()
                waitForIdle()
                assertEquals(ComparisonChoice.Now, started!!.a); assertEquals(ComparisonChoice.Original, started!!.b)
                assertTrue(started!!.blind); assertEquals(0, started!!.seconds)
            }
            environment.show(page(ComparisonUiState(), song = "")) {
                awaitSides(original, now)
                onNodeWithText(appString(R.string.text_start_a_b_6348cf)).assertIsNotEnabled()
                onNodeWithText(appString(R.string.abx_converter_out), substring = true).assertDoesNotExist()
            }
            environment.show(page(ComparisonUiState(), converts = false)) { onNodeWithText(appString(R.string.abx_converter_out), substring = true).assertExists() }
        }
    }

    @Test fun thePreparationShowsHowFarItIsAndCanBeStopped() {
        AccountEnvironment().use { environment ->
            var stopped = false
            environment.show(page(ComparisonUiState(preparing = true, progress = .4f), stop = { stopped = true })) {
                onNodeWithText(appString(R.string.abx_preparing)).assertExists()
                onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(.4f, 0f..1f))).assertExists()
                onNodeWithText(a).assertDoesNotExist()
                onNodeWithText(appString(R.string.text_cancel_77dfd2)).performClick()
                waitForIdle()
                assertTrue(stopped)
            }
        }
    }

    @Test fun theListenerSwitchesAndGuessesWithoutSeeingTheLevels() {
        val playing = ComparisonUiState(active = true, rate = 48_000, selectionFrames = 720_000)
        AccountEnvironment().use { environment ->
            val picked = ArrayList<ComparisonSelection>(); val guessed = ArrayList<Boolean>()
            environment.show(page(playing.copy(blind = true, answered = 2, selection = ComparisonSelection.X), select = { picked += it }, guess = { guessed += it })) {
                onNodeWithText(appString(R.string.text_trial_of_1d28cf, 3, 16)).assertExists()
                onNodeWithText("X").assertIsSelected()
                for (selection in ComparisonSelection.entries) onNodeWithText(selection.name).performClick()
                onNodeWithText(appString(R.string.text_x_is_a_4e9e48)).performClick()
                onNodeWithText(appString(R.string.text_x_is_b_76d9a9)).performClick()
                waitForIdle()
                assertEquals(ComparisonSelection.entries, picked); assertEquals(listOf(true, false), guessed)
                for (note in listOf(R.string.abx_same, R.string.abx_bypassed_note)) onNodeWithText(appString(note)).assertDoesNotExist()
            }
            val levels = ComparisonLevels(1.0, 1.0, -20.0, -20.0, .5, ComparisonMethod.LOUDNESS)
            environment.show(page(playing.copy(same = true, bypassed = true, levels = levels))) {
                for (line in listOf(appString(R.string.abx_same), appString(R.string.abx_bypassed_note), levels.text())) onNodeWithText(line).assertExists()
                onNodeWithText("X").assertDoesNotExist()
                onNodeWithText(appString(R.string.text_x_is_a_4e9e48)).assertDoesNotExist()
            }
        }
    }

    private fun finished(right: Int, runs: Int) = ComparisonUiState(rate = 48_000, selectionFrames = 720_000, runs = runs,
        result = AbxTrial(BooleanArray(16) { true }).also { trial -> repeat(16) { trial.guess(it < right) } }.result())

    @Test fun theResultSaysWhatItProvesAndWhatItDoesNot() {
        AccountEnvironment().use { environment ->
            environment.show(page(finished(16, 1))) { onNodeWithText(appString(R.string.abx_heard, "65536")).assertExists() }
            environment.show(page(finished(12, 3))) {
                onNodeWithText(appString(R.string.abx_heard_repeated, 3, "11%")).assertExists()
                onNodeWithText(appString(R.string.abx_heard, "26")).assertDoesNotExist()
                onNodeWithText(appString(R.string.abx_repeated, 3)).assertExists()
                onNodeWithText("0.0000", substring = true).assertDoesNotExist()
            }
            environment.show(page(finished(0, 1))) {
                onNodeWithText(appString(R.string.abx_miss, "100%")).assertExists()
                onNodeWithText(appString(R.string.abx_repeated, 1)).assertDoesNotExist()
            }
        }
        val report = finished(12, 2).report()
        for (line in listOf(appString(R.string.abx_sides, original, now), appString(R.string.abx_runs, 2), appString(R.string.abx_heard_repeated, 2, "7.5%"))) assertTrue(line, line in report.lines())
    }

    @Test fun everyReasonHasItsOwnWords() {
        val words = ComparisonProblem.entries.map { it.words() }
        assertEquals(words.size, words.toSet().size)
        assertFalse(words.any { it.isBlank() })
        AccountEnvironment().use { environment ->
            environment.show(page(ComparisonUiState(problem = ComparisonProblem.BYPASSED))) {
                onNodeWithText(ComparisonProblem.BYPASSED.words()).assertExists()
                awaitSides(original, now)
            }
        }
    }
}
