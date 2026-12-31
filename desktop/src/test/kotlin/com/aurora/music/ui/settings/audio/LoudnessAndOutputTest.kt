package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.aurora.music.R
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.ui.screens.settings.AdvancedAudioSettingsScreen
import com.aurora.music.ui.screens.settings.AudioOutputSettingsScreen
import com.aurora.music.ui.screens.settings.LoudnessSettingsScreen
import com.aurora.music.ui.screens.settings.OutputRateSettings
import com.aurora.music.ui.settings.general.FakePlayer
import com.aurora.music.ui.testing.distinctColors
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun hasClickLabel(text: String) = SemanticsMatcher("does $text") { it.config.getOrNull(SemanticsActions.OnClick)?.label == text }

@OptIn(ExperimentalTestApi::class)
class LoudnessAndOutputTest {
    @Test fun loudnessStoresTheLevelingModeAndTheTrims() {
        val events = mutableListOf<String>()
        audioPage(page = { LoudnessSettingsScreen(PaddingValues(), onBack = { events += "back" }, onOpenEq = { events += "eq" }, onOpenSignalPath = { events += "signal" }) }) { store ->
            press(R.string.text_track_b1c5a7)
            until("track") { store.audioPrefs.first().replayGain == 1 }
            shows(R.string.text_preamp_fa89ca)
            ui.onNode(hasClickLabel(appString(R.string.audio_type_value, appString(R.string.text_preamp_fa89ca)))).performClick()
            ui.onNode(hasSetTextAction()).performTextReplacement("-3,4")
            press(R.string.text_save_efc007)
            until("typed") { store.playbackPrefs.first().replayGainPreampDb == -3.4f }
            reach(R.string.text_equalizer_effects_e6ad57)
            reach(R.string.text_signal_path_c3e29b)
            assertEquals(listOf("eq", "signal"), events)
        }
    }

    @Test fun advancedAudioOpensDesktopDestinations() {
        val opened = mutableListOf<String>()
        AudioSettingsScene("advanced-audio") {
            AdvancedAudioSettingsScreen(PaddingValues(), onBack = {}, onOpen = { opened += it.route })
        }.use { scene ->
            assertTrue(scene.shot().distinctColors() > 10)
            listOf(161f, 228f, 295f, 362f, 472f, 539f, 606f).forEach { scene.click(400f, it) }
            assertEquals(listOf(Routes.SETTINGS_PROCESSING_RACK, Routes.SETTINGS_PROCESSING_PRESETS, Routes.SETTINGS_IMPULSES, Routes.SETTINGS_PRESET_RULES,
                Routes.SETTINGS_TUNING, Routes.SETTINGS_COMPARISON, Routes.SETTINGS_LISTENING), opened)
        }
    }

    @Test fun outputRateMenusEditThePolicy() {
        var latest = OutputRatePolicy()
        audioPage(page = {
            var policy by remember { mutableStateOf(OutputRatePolicy()) }
            Column { OutputRateSettings(policy) { change -> policy = change(policy).also { latest = it } } }
        }) {
            press(R.string.text_mode_a7b93d)
            press(R.string.text_fixed_rate_4869d0)
            until("fixed") { latest.mode == OutputRateMode.FIXED }
            press(R.string.text_rate_3a9c73)
            press(appString(R.string.text_khz_dd177d, 96.0))
            until("the rate") { latest.fixedRate == 96_000 }
        }
    }

    @Test fun theConverterAndDitherAreFoldedAndSharedModeKeepsTheConverter() {
        var latest = OutputRatePolicy()
        var exclusive by mutableStateOf(true)
        audioPage(page = {
            var policy by remember { mutableStateOf(OutputRatePolicy(resampler = ResamplerQuality.STANDARD)) }
            Column { OutputRateSettings(policy, exclusive) { change -> policy = change(policy).also { latest = it } } }
        }) {
            press(R.string.audio_advanced)
            press(R.string.resampler_title)
            press(R.string.resampler_high)
            until("the converter") { latest.resampler == ResamplerQuality.HIGH }
            press(R.string.text_integer_dither_bca696)
            press("TPDF")
            until("the dither") { latest.dither == DitherChoice.TPDF }
            exclusive = false
            ui.waitUntil("no dither in shared mode", 20_000) { ui.onAllNodes(hasText(appString(R.string.text_integer_dither_bca696), substring = true)).fetchSemanticsNodes().isEmpty() }
            shows(R.string.resampler_about_high)
        }
    }

    @Test fun theOutputBufferIsChosenFromAList() {
        lateinit var container: DesktopContainer
        audioPage(page = {
            container = LocalDesktopContainer.current
            CompositionLocalProvider(LocalPlayer provides remember { FakePlayer() }) { AudioOutputSettingsScreen(PaddingValues(), onBack = {}, onOpenSignalPath = {}) }
        }) {
            reach(R.string.text_output_buffer_61b372)
            press(appString(R.string.text_ms_1191ce, 100))
            until("100 ms") { container.desktopSettings.outputBufferMs.first() == 100 }
        }
    }
}
