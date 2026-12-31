package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.aurora.music.R
import com.aurora.music.data.DspMode
import com.aurora.music.data.SettingsStore
import com.aurora.music.ui.screens.settings.ProcessingPresetsScreen
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ProcessingPresetsScreenTest {
    private val events = mutableListOf<String>()
    private fun screen(seed: suspend SettingsStore.() -> Unit, test: AudioPage.(SettingsStore) -> Unit) = audioPage(seed, {
        ProcessingPresetsScreen(PaddingValues(), onBack = { events += "back" }, onOpenSignalPath = { events += "signal" })
    }, test)
    private val two: suspend SettingsStore.() -> Unit = {
        setDspMode(DspMode.CUSTOM); setReplayGain(2); saveProcessingPreset("Warm evening").getOrThrow()
        setDspMode(DspMode.OFF); setReplayGain(1); saveProcessingPreset("Studio flat").getOrThrow()
    }

    @Test fun aTapUsesAPresetAndMarksIt() = screen(two) { store ->
        shows(R.string.audio_in_use)
        ui.onNodeWithText("Studio flat").assertIsSelected()
        press("Warm evening")
        until("applied") { store.audioPrefs.first().let { it.replayGain == 2 && it.dspMode == DspMode.CUSTOM } }
        ui.waitUntil("marked", 20_000) { runCatching { ui.onNodeWithText("Warm evening").assertIsSelected() }.isSuccess }
        ui.onNodeWithText("Studio flat").assertIsNotSelected()
        reach(R.string.text_signal_path_c3e29b)
        assertEquals(listOf("signal"), events)
    }

    @Test fun theMarkGoesWhenTheSoundChanges() = screen(two) { store ->
        shows(R.string.audio_in_use)
        kotlinx.coroutines.runBlocking { store.setReplayGain(0) }
        ui.waitUntil("unmarked", 20_000) { runCatching { ui.onNodeWithText("Studio flat").assertIsNotSelected() }.isSuccess }
    }

    @Test fun deletingAsksFirst() = screen(two) { store ->
        shows("Warm evening")
        menu("Warm evening")
        press(R.string.text_delete_f6fdbe)
        shows(R.string.text_delete_preset_f004e2)
        until("kept") { store.processingPresetLibrary.first().presets.size == 2 }
        press(R.string.text_delete_f6fdbe)
        until("deleted") { store.processingPresetLibrary.first().presets.map { it.name } == listOf("Studio flat") }
    }

    @Test fun theFirstPresetIsSavedFromTheEmptyPage() = screen({}) { store ->
        press(R.string.audio_save_sound)
        ui.onNode(hasSetTextAction()).performTextInput("Mine")
        press(R.string.text_save_efc007)
        until("saved") { store.processingPresetLibrary.first().presets.map { it.name } == listOf("Mine") }
        shows(R.string.audio_in_use)
    }
}
