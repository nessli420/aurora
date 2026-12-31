package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqPhase
import com.aurora.music.data.RackInput
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.SettingsStore
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.ProcessingRackScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
class ProcessingRackScreenTest {
    private fun stage(name: String, kind: RackNodeKind = RackNodeKind.GAIN, inputs: List<RackInput>? = null) =
        ProcessingRackNode(UUID.nameUUIDFromBytes(name.toByteArray()).toString(), name, kind, inputs = inputs)
    private val rack = ProcessingRack(enabled = true, name = "Desk", nodes = listOf(stage("First"), stage("Second"), stage("Third", RackNodeKind.LIMITER)))

    private fun screen(seed: ProcessingRack, events: MutableList<String> = mutableListOf(), test: ComposeUiTest.(SettingsStore) -> Unit) {
        AccountEnvironment({ settingsStore.setProcessingRack(seed).getOrThrow() }).use { environment ->
            runSkikoComposeUiTest(size = Size(412f, 900f)) {
                setContent {
                    environment.Content {
                        ProcessingRackScreen(PaddingValues(), MutableStateFlow(AudioFixtures.activePath), onBack = { events += "back" }, onOpenPresets = { events += "presets" },
                            onOpenSignalPath = { events += "signal" }, onOpenTuning = { events += "tuning" }, onOpenImpulses = { events += "impulses" })
                    }
                }
                shows(if (seed.nodes.isEmpty()) appString(R.string.rack_start_from) else seed.name)
                test(environment.container.settingsStore)
            }
        }
    }

    private fun ComposeUiTest.shows(text: String) = waitUntil(text, 20_000) { onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeUiTest.press(text: String) = onNodeWithText(text).performClick()
    private fun ComposeUiTest.press(id: Int) = press(appString(id))
    private fun ComposeUiTest.toggle(name: String) = onNode(hasContentDescription(name) and isToggleable())
    private fun ComposeUiTest.menu(name: String) = onNodeWithContentDescription(appString(R.string.text_actions_for_cf6f1b, name)).performClick()
    private fun ComposeUiTest.saved(store: SettingsStore, what: String, done: (ProcessingRack) -> Boolean) = waitUntil(what, 20_000) { done(runBlocking { store.processingRack.first() }) }
    private fun ProcessingRack.names() = nodes.map { it.name }

    @Test fun aSwitchIsOnWhileItsStageWorks() = screen(rack) { store ->
        toggle("Second").assertIsOn().performClick()
        saved(store, "off") { it.nodes[1].bypass }
        toggle("Second").assertIsOff().performClick()
        saved(store, "on again") { !it.nodes[1].bypass }
        press(R.string.rack_use)
        saved(store, "rack off") { !it.enabled }
    }

    @Test fun aStageIsDraggedByItsHandleAndByHoldingItsRow() = screen(rack) { store ->
        val row = with(onNodeWithText("Second").fetchSemanticsNode()) { boundsInRoot.top } - with(onNodeWithText("First").fetchSemanticsNode()) { boundsInRoot.top }
        onNodeWithContentDescription(appString(R.string.rack_drag, "First")).performTouchInput { down(center); repeat(12) { moveBy(Offset(0f, row / 8)) }; up() }
        saved(store, "handle") { it.names() == listOf("Second", "First", "Third") }
        waitForIdle()
        onNodeWithText("Third").performTouchInput { down(center); advanceEventTime(900); repeat(20) { moveBy(Offset(0f, -row / 8)) }; up() }
        saved(store, "hold") { it.names() == listOf("Third", "Second", "First") }
    }

    @Test fun aStageMovesAndIsDeletedFromItsMenuAndComesBack() = screen(rack) { store ->
        menu("First")
        onNodeWithText(appString(R.string.nav_move_up)).assertIsNotEnabled()
        press(R.string.nav_move_down)
        saved(store, "moved") { it.names() == listOf("Second", "First", "Third") }
        menu("First")
        press(R.string.text_delete_f6fdbe)
        saved(store, "deleted") { it.names() == listOf("Second", "Third") }
        press(R.string.text_undo_39fc72)
        saved(store, "back") { it.names() == listOf("Second", "First", "Third") }
    }

    @Test fun aStageStaysBelowItsSource() = screen(rack.copy(nodes = listOf(stage("First"), stage("Branch", inputs = listOf(RackInput(stage("First").id)))))) { store ->
        menu("Branch")
        onNodeWithText(appString(R.string.nav_move_up)).assertIsNotEnabled()
        press(R.string.text_delete_f6fdbe)
        saved(store, "deleted") { it.names() == listOf("First") }
    }

    @Test fun aNewStageGoesInFrontOfTheLastLimiterAndOpens() = screen(rack) { store ->
        press(R.string.text_add_stage_931c98)
        press(R.string.text_compressor_b23f61)
        saved(store, "added") { it.nodes.map { node -> node.kind } == listOf(RackNodeKind.GAIN, RackNodeKind.GAIN, RackNodeKind.COMPRESSOR, RackNodeKind.LIMITER) }
        shows(appString(R.string.text_threshold_c51f7b))
        onNodeWithText(appString(R.string.rack_routing)).performScrollTo().performClick()
        onNodeWithText(appString(R.string.rack_sound_from)).performScrollTo().performClick()
        press(R.string.rack_choose_sources)
        press(R.string.rack_add_source)
        press(R.string.text_save_efc007)
        saved(store, "routed") { it.nodes[2].inputs?.map { edge -> edge.source } == listOf(stage("Second").id, RackInput.INPUT) }
    }

    @Test fun anEqualizerStageHasAPhase() = screen(rack.copy(nodes = listOf(stage("Curve", RackNodeKind.EQ)))) { store ->
        press("Curve")
        shows(appString(R.string.text_more_4bab2d))
        onNodeWithText(appString(R.string.text_more_4bab2d)).performScrollTo().performClick()
        shows(appString(R.string.eq_phase_linear))
        onNodeWithText(appString(R.string.eq_phase_linear)).performScrollTo().performClick()
        saved(store, "linear") { it.nodes.single().eqPhase == RackEqPhase.LINEAR }
    }

    @Test fun anEmptyRackStartsFromTheSimpleSettings() = screen(rack.copy(nodes = emptyList(), enabled = false)) { store ->
        press(R.string.text_recommended_order_642c4b)
        saved(store, "filled") { it.nodes.lastOrNull()?.kind == RackNodeKind.LIMITER && !it.enabled }
    }

    @Test fun theMenuLeadsToPresetsAndTheSignalPath() {
        val events = mutableListOf<String>()
        screen(rack, events) {
            menu("Desk")
            press(R.string.text_saved_processing_presets_f22d4b)
            waitUntil(timeoutMillis = 20_000) { events.isNotEmpty() }
        }
        assertEquals(listOf("presets"), events)
    }
}
