package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.aurora.music.data.OutputRatePolicyCodec
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality

// shared output converts to its own rate too, the rest only counts in exclusive mode
@Composable
fun OutputRateSettings(policy: OutputRatePolicy, exclusive: Boolean = true, note: String? = null, onChange: ((OutputRatePolicy) -> OutputRatePolicy) -> Unit) {
    Column {
        SettingsSectionTitle(appString(R.string.text_sample_rate_7a0316))
        if (note != null) RackNote(note)
        if (!exclusive) SettingsGroup { ConverterRow(policy, onChange) } else ExclusiveRates(policy, onChange)
    }
}

@Composable
private fun ExclusiveRates(policy: OutputRatePolicy, onChange: ((OutputRatePolicy) -> OutputRatePolicy) -> Unit) {
    val modes = listOf(appString(R.string.text_follow_source_e0e6b1), appString(R.string.text_fixed_rate_4869d0), appString(R.string.text_compatible_maximum_932602))
    val rates = OutputRatePolicyCodec.RATES.map { appString(R.string.text_khz_dd177d, (it / 1000.0)) }
    // the last rate mode stays up while its rows fold away
    val shownMode = remember { arrayOf(policy.mode) }
    if (policy.mode != OutputRateMode.FOLLOW_SOURCE) shownMode[0] = policy.mode
    var advanced by rememberSaveable { mutableStateOf(false) }
    SettingsGroup {
        RackChoiceRow(appString(R.string.text_mode_a7b93d), modes, policy.mode.ordinal) { index -> onChange { it.copy(mode = OutputRateMode.entries[index]) } }
        SettingsReveal(policy.mode != OutputRateMode.FOLLOW_SOURCE) {
            val fixed = shownMode[0] == OutputRateMode.FIXED
            val selected = if (fixed) policy.fixedRate else policy.maximumRate
            RackDivider(settingsSide())
            RackChoiceRow(if (fixed) appString(R.string.text_rate_3a9c73) else appString(R.string.text_maximum_a8df2f), rates, OutputRatePolicyCodec.RATES.indexOf(selected)) { index ->
                onChange { current -> if (fixed) current.copy(fixedRate = OutputRatePolicyCodec.RATES[index])
                    else current.copy(maximumRate = OutputRatePolicyCodec.RATES[index]) }
            }
            SettingsReveal(!fixed) {
                RackDivider(settingsSide())
                SettingsSwitchRow(title = appString(R.string.text_keep_44_1_48_khz_family_aa509c), checked = policy.preserveFamily) { value ->
                    onChange { it.copy(preserveFamily = value) }
                }
            }
        }
    }
    AudioGap()
    RackFold(appString(R.string.audio_advanced), appString(R.string.resampler_title) + ": " + policy.resampler.label() + "\n" + appString(R.string.text_integer_dither_bca696) + ": " + policy.dither.label(),
        advanced, { advanced = !advanced }) {
        RackDivider(settingsSide())
        ConverterRow(policy, onChange)
        RackDivider(settingsSide())
        RackChoiceRow(appString(R.string.text_integer_dither_bca696), DitherChoice.entries.map { it.label() }, policy.dither.ordinal) { index -> onChange { it.copy(dither = DitherChoice.entries[index]) } }
        RackNote(ditherNote(policy.dither))
    }
}

@Composable
private fun ColumnScope.ConverterRow(policy: OutputRatePolicy, onChange: ((OutputRatePolicy) -> OutputRatePolicy) -> Unit) {
    RackChoiceRow(appString(R.string.resampler_title), ResamplerQuality.entries.map { it.label() }, policy.resampler.ordinal) { index -> onChange { it.copy(resampler = ResamplerQuality.entries[index]) } }
    RackNote(filterNote(policy.resampler))
}

@Composable
private fun ResamplerQuality.label() = appString(when (this) {
    ResamplerQuality.STANDARD -> R.string.resampler_standard
    ResamplerQuality.HIGH -> R.string.resampler_high
    ResamplerQuality.MINIMUM_PHASE -> R.string.resampler_minimum
})

@Composable
private fun DitherChoice.label() = when (this) {
    DitherChoice.AUTOMATIC -> appString(R.string.dither_automatic)
    DitherChoice.OFF -> appString(R.string.text_off_e3de5a)
    DitherChoice.TPDF -> "TPDF"
    DitherChoice.NOISE_SHAPED -> appString(R.string.text_noise_shaped_c7a434)
}

@Composable
private fun filterNote(quality: ResamplerQuality): String = appString(when (quality) {
    ResamplerQuality.STANDARD -> R.string.resampler_about_standard
    ResamplerQuality.HIGH -> R.string.resampler_about_high
    ResamplerQuality.MINIMUM_PHASE -> R.string.resampler_about_minimum
})

@Composable
private fun ditherNote(choice: DitherChoice): String = appString(when (choice) {
    DitherChoice.AUTOMATIC -> R.string.dither_about_automatic
    DitherChoice.OFF -> R.string.dither_about_off
    DitherChoice.TPDF -> R.string.dither_about_tpdf
    DitherChoice.NOISE_SHAPED -> R.string.dither_about_shaped
})
