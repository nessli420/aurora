package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AudioEffectsController
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SoundEngine
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.player.ChoiceChips
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

internal fun systemNames(audio: AudioPrefs): List<String> = buildList {
    if (audio.eqEnabled) add(R.string.text_equalizer_3b64a9)
    if (audio.bassBoost > 0) add(R.string.text_bass_boost_c946c9)
    if (audio.virtualizer > 0) add(R.string.sound_virtualizer)
    if (audio.loudnessGain > 0) add(R.string.text_loudness_59e6cf)
}.map { appString(it) }

// the effects of the phone only run in their own mode, and it stays chosen with all of them off
internal suspend fun SettingsStore.runSystem() {
    val wanted = audioPrefs.first().run { eqEnabled || bassBoost > 0 || virtualizer > 0 || loudnessGain > 0 }
    if (wanted && !soundState(true).first().running) useSoundEngine(SoundEngine.SYSTEM, true) else setDspMode(DspMode.SYSTEM)
}

// the equalizer the phone brings along, with as many bands and presets as it has
@Composable
internal fun SystemEqualizer(audio: AudioPrefs, fx: AudioEffectsController, store: SettingsStore, onOwn: () -> Unit, save: (suspend SettingsStore.() -> Unit) -> Unit) = SettingsGroup {
    val bands = List(fx.bandCount) { audio.eqBands.getOrElse(it) { 0 } }
    SoundSwitchRow(Icons.Filled.GraphicEq, appString(R.string.text_equalizer_3b64a9),
        if (fx.available) appString(R.string.text_band_graphic_eq_036641, bands.size) else appString(R.string.text_not_supported_on_this_device_a07536), audio.eqEnabled) { on ->
        save { setEqEnabled(on); runSystem() }
    }
    if (fx.presetNames.isNotEmpty()) ChoiceChips(listOf(appString(R.string.text_custom_081ae3)) + fx.presetNames, audio.eqPreset + 1, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp)) { index ->
        save {
            setEqPreset(index - 1)
            if (index > 0) { setEqBands(fx.presetBandLevels(index - 1)); setEqEnabled(true); runSystem() }
        }
    }
    bands.forEachIndexed { index, level ->
        val hz = fx.bandFreqsHz.getOrElse(index) { 0 }
        SoundSlider(if (hz < 1000) appString(R.string.reverb_value_hz, "%d".format(hz)) else appString(R.string.reverb_value_khz, "%.1f".format(hz / 1000f)),
            level.toFloat(), fx.minBandMb.toFloat()..fx.maxBandMb.toFloat(), ::rackDb, 0.5f, 0.1f, 0.01f) { value ->
            store.setEqBands(bands.mapIndexed { i, old -> if (i == index) value.roundToInt() else old }); store.setEqPreset(-1); store.setEqEnabled(true); store.runSystem()
        }
    }
    SoundLine(appString(R.string.text_android_system_effects_device_dependent_dafe2f), appString(R.string.sound_use_own), onClick = onOwn)
}
