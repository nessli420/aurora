package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.ComparisonScreen
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.viewmodel.ComparisonViewModel
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ComparisonScreenTest {
    private fun ComposeUiTest.awaitText(text: String) = waitUntil(timeoutMillis = 20_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.chosen(row: String, name: String) = onAllNodes(hasText(row) and hasText(name)).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.choose(row: String, from: String, to: String) {
        waitUntil(timeoutMillis = 20_000) { chosen(row, from) }
        onNodeWithText(row).performClick()
        onNode(hasText(to) and hasAnyAncestor(isPopup())).performClick()
        waitUntil(timeoutMillis = 20_000) { chosen(row, to) }
    }

    @Test fun theChosenPresetsSurviveAVisitToAnotherPage() {
        AccountEnvironment(seed = { for (name in listOf("Flat", "Warm", "Bright")) settingsStore.saveProcessingPreset(name).getOrThrow() }).use { environment ->
            runSkikoComposeUiTest(size = Size(840f, 900f)) {
                val player = FakePlayer()
                var open by mutableStateOf(true)
                setContent {
                    environment.Content {
                        CompositionLocalProvider(LocalPlayer provides player) {
                            val pages = rememberSaveableStateHolder()
                            if (open) pages.SaveableStateProvider("comparison") {
                                ComparisonScreen(PaddingValues(), onBack = {}, onOpenPresets = {},
                                    model = remember { ComparisonViewModel(environment.container, player) })
                            }
                        }
                    }
                }
                choose("Preset A", "Flat", "Bright")
                choose("Preset B", "Warm", "Flat")

                open = false
                waitForIdle()
                open = true
                awaitText("Preset A")
                waitUntil(timeoutMillis = 20_000) { chosen("Preset A", "Bright") && chosen("Preset B", "Flat") }
            }
        }
    }
}
