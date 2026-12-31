package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.EqCurve
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.screens.settings.EqualizerScreen
import com.aurora.music.ui.screens.settings.shownName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class EqualizerScreenTest {
    private val opened = mutableListOf<String>()

    private fun home(seed: suspend SettingsStore.() -> Unit = {}, test: AudioPage.(SettingsStore) -> Unit) =
        audioPage(seed, { EqualizerScreen(PaddingValues(), MutableStateFlow(AudioFixtures.activePath), onBack = {}) { opened += it.route } }, test)

    // the switch of a row carries the name of the row
    private fun AudioPage.flip(id: Int) {
        val switch = hasContentDescription(appString(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        list.performScrollToNode(switch)
        ui.onNode(switch).performClick()
    }

    private fun AudioPage.scrollTo(text: String) = list.performScrollToNode(hasText(text))

    @Test fun theMasterSwitchTurnsEverythingOffAndBackOn() = home({ setDspMode(DspMode.CUSTOM); setDspCrossfeed(0.4f) }) { store ->
        shows(R.string.sound_effects)
        press(R.string.sound_effects)
        until("off") { store.audioPrefs.first().dspMode == DspMode.OFF }
        shows(R.string.sound_off_note)
        press(R.string.sound_effects)
        until("on") { store.audioPrefs.first().dspMode == DspMode.CUSTOM }
        until("same sound") { store.audioPrefs.first().dspCrossfeed == 0.4f }
    }

    @Test fun anEffectStartsWithSomethingToHearAndRemembersItsValue() = home { store ->
        shows(R.string.sound_effects)
        flip(R.string.text_crossfeed_e6b7b4)
        until("own engine with a start value") { store.audioPrefs.first().let { it.dspMode == DspMode.CUSTOM && it.dspCrossfeed == 0.3f } }
        store.write { setDspCrossfeed(0.55f) }
        scrollTo("55%")
        flip(R.string.text_crossfeed_e6b7b4)
        until("off") { store.audioPrefs.first().dspCrossfeed == 0f }
        // the row leaves the screen in between
        scrollTo(appString(R.string.sound_effects))
        flip(R.string.text_crossfeed_e6b7b4)
        until("the last value of the visit") { store.audioPrefs.first().dspCrossfeed == 0.55f }
    }

    @Test fun oneEffectIsOpenAtATime() = home({ setDspMode(DspMode.CUSTOM) }) {
        shows(R.string.sound_effects)
        reach(R.string.text_compressor_b23f61)
        shows(R.string.text_threshold_c51f7b)
        reach(R.string.text_limiter_20fee6)
        shows(R.string.text_ceiling_e29db9)
        ui.waitUntil("the compressor closes", 20_000) { ui.onAllNodes(hasText(appString(R.string.text_threshold_c51f7b))).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aLoudCurveCanBeFixed() = home({ setDspMode(DspMode.CUSTOM); setDspLimiterEnabled(false); setDspParametric(listOf(ParamBand(1000f, 6f, 1f))) }) { store ->
        shows(R.string.sound_effects)
        scrollTo(appString(R.string.sound_fix))
        press(R.string.sound_fix)
        until("room for the boost") { store.audioPrefs.first().dspPreampDb in -6.2f..-5.8f }
    }

    @Test fun headphonesAreSwitchedWithoutLosingThem() = home({ setDspMode(DspMode.CUSTOM); setDspParametric(listOf(ParamBand(1000f, 2f, 1f))); setActiveEqProfile("HD 600") }) { store ->
        shows("HD 600")
        flip(R.string.text_headphones_453cce)
        until("off") { store.audioPrefs.first().dspParametric.none { it.isEnabled } }
        assertEquals("HD 600", ui.runOnIdle { kotlinx.coroutines.runBlocking { store.activeEqProfile.first() } })
        flip(R.string.text_headphones_453cce)
        until("on") { store.audioPrefs.first().dspParametric.all { it.isEnabled } }
        press(R.string.text_headphones_453cce)
        ui.runOnIdle { assertEquals(listOf(Routes.SETTINGS_HEADPHONES), opened) }
    }

    @Test fun theCorrectionOfTheOutputIsSwitchedAlsoWithTheRackOn() = home({
        setDspMode(DspMode.CUSTOM); setProcessingRack(ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)).getOrThrow()
        processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, "android:22:" + "a".repeat(64), "Desk DAC", "USB audio"))
        setHeadphoneCorrection(HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(ParamBand(1000f, 2f, 1f))), "AutoEQ")).getOrThrow()
    }) { store ->
        shows("HD 600")
        flip(R.string.text_headphones_453cce)
        until("off, and still there") { store.headphoneCorrections.first().let { !it.enabled && it.devices.size == 1 } }
        flip(R.string.text_headphones_453cce)
        until("on") { store.headphoneCorrections.first().enabled }
        assertTrue(ui.runOnIdle { kotlinx.coroutines.runBlocking { store.processingRack.first().enabled } })
    }

    @Test fun theFilterShapeAndEqFilesAreFoldedUnderMore() = home({ setDspMode(DspMode.CUSTOM); setDspEqCurve(EqCurve.COMPATIBLE); setDspParametric(listOf(ParamBand(1000f, 2f, 1f))) }) { store ->
        shows(R.string.sound_effects)
        reach(R.string.text_more_4bab2d)
        reach(R.string.eq_curve_matched)
        until("matched") { store.audioPrefs.first().dspEqCurve == EqCurve.MATCHED }
        reach(R.string.text_import_eq_text_337ca7)
        ui.onNode(hasSetTextAction() and hasText(appString(R.string.text_eq_text_7e59d7))).performTextReplacement("Preamp: -4 dB\nFilter 1: ON PK Fc 2000 Hz Gain 4 dB Q 1")
        press(R.string.text_preview_f1fbb2)
        press(R.string.text_load_ddcb77)
        until("loaded") { store.audioPrefs.first().let { it.dspPreampDb == -4f && it.dspParametric.map { band -> band.freqHz } == listOf(2000f) } }
        press(R.string.text_undo_39fc72)
        until("back") { store.audioPrefs.first().let { it.dspPreampDb == 0f && it.dspParametric.map { band -> band.freqHz } == listOf(1000f) } }
    }

    @Test fun theRackTakesThePlaceOfTheEqualizer() {
        val rack = ProcessingRack.recommended(AudioPrefs()).copy(enabled = true)
        home({ setDspMode(DspMode.CUSTOM); setProcessingRack(rack).getOrThrow() }) { store ->
            shows(R.string.sound_effects)
            scrollTo(rack.nodes.first().shownName())
            reach(R.string.sound_edit_rack)
            ui.runOnIdle { assertEquals(listOf(Routes.SETTINGS_PROCESSING_RACK), opened) }
            reach(R.string.sound_use_simple)
            until("the simple settings") { !store.processingRack.first().enabled && store.audioPrefs.first().dspMode == DspMode.CUSTOM }
            scrollTo(appString(R.string.text_preamp_fa89ca))
        }
    }

    @Test fun moreToolsLeadToEveryAudioPage() = home {
        shows(R.string.sound_effects)
        listOf(R.string.reverb_title, R.string.text_saved_processing_presets_f22d4b, R.string.text_preset_rules_c9d4d1, R.string.text_compare_presets_b7d8ea, R.string.sound_test_title, R.string.text_measurement_tuning_815052,
            R.string.text_impulse_responses_b2ac6e, R.string.text_processing_rack_f7dff1, R.string.text_listening_levels_c1db13, R.string.text_volume_loudness_0e8ee1).forEach(::reach)
        ui.runOnIdle {
            assertEquals(listOf(Routes.SETTINGS_REVERB, Routes.SETTINGS_PROCESSING_PRESETS, Routes.SETTINGS_PRESET_RULES, Routes.SETTINGS_COMPARISON, Routes.SETTINGS_SOUND_TEST, Routes.SETTINGS_TUNING, Routes.SETTINGS_IMPULSES,
                Routes.SETTINGS_PROCESSING_RACK, Routes.SETTINGS_LISTENING, Routes.SETTINGS_LOUDNESS), opened)
        }
    }

    private fun SettingsStore.write(change: suspend SettingsStore.() -> Unit) = kotlinx.coroutines.runBlocking { change() }
}
