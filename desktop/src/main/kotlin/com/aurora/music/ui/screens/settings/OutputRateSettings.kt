package com.aurora.music.ui.screens.settings

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import com.aurora.music.data.OutputRatePolicyCodec
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality

// shared output converts to its own rate too, the rest only counts in exclusive mode
@Composable
fun OutputRateSettings(policy: OutputRatePolicy, exclusive: Boolean = true, onChange: ((OutputRatePolicy) -> OutputRatePolicy) -> Unit) {
    val modes = listOf(appString(R.string.text_follow_source_e0e6b1), appString(R.string.text_fixed_rate_4869d0), appString(R.string.text_compatible_maximum_932602))
    val rates = OutputRatePolicyCodec.RATES.map { appString(R.string.text_khz_dd177d, (it / 1000.0)) }
    val filters = listOf(appString(R.string.resampler_standard), appString(R.string.resampler_high), appString(R.string.resampler_minimum))
    val ditherOptions = listOf(appString(R.string.dither_automatic), appString(R.string.text_off_e3de5a), "TPDF", appString(R.string.text_noise_shaped_c7a434))
    // the last rate mode stays up while its rows fold away
    val shownMode = remember { arrayOf(policy.mode) }
    if (policy.mode != OutputRateMode.FOLLOW_SOURCE) shownMode[0] = policy.mode
    Column {
        SettingsSectionTitle(appString(R.string.text_sample_rate_7a0316))
        SettingsGroup {
            if (exclusive) {
                SettingsDropdownRow(appString(R.string.text_policy_bb9cf1), modes[policy.mode.ordinal], modes, policy.mode.ordinal) { index ->
                    onChange { it.copy(mode = OutputRateMode.entries[index]) }
                }
                SettingsReveal(policy.mode != OutputRateMode.FOLLOW_SOURCE) {
                    val fixed = shownMode[0] == OutputRateMode.FIXED
                    val selected = if (fixed) policy.fixedRate else policy.maximumRate
                    SettingsRowDivider(20.dp)
                    SettingsDropdownRow(if (fixed) appString(R.string.text_rate_3a9c73) else appString(R.string.text_maximum_a8df2f),
                        appString(R.string.text_khz_dd177d, (selected / 1000.0)), rates, OutputRatePolicyCodec.RATES.indexOf(selected)) { index ->
                        onChange { current -> if (fixed) current.copy(fixedRate = OutputRatePolicyCodec.RATES[index])
                            else current.copy(maximumRate = OutputRatePolicyCodec.RATES[index]) }
                    }
                    SettingsReveal(!fixed) {
                        SettingsRowDivider(20.dp)
                        SettingsSwitchRow(title = appString(R.string.text_keep_44_1_48_khz_family_aa509c), checked = policy.preserveFamily) { value ->
                            onChange { it.copy(preserveFamily = value) }
                        }
                    }
                }
                SettingsRowDivider(20.dp)
            }
            SettingsDropdownRow(appString(R.string.resampler_title), filters[policy.resampler.ordinal], filters, policy.resampler.ordinal,
                subtitle = filterNote(policy.resampler)) { index ->
                onChange { it.copy(resampler = ResamplerQuality.entries[index]) }
            }
            if (exclusive) {
                SettingsRowDivider(20.dp)
                SettingsDropdownRow(appString(R.string.text_integer_dither_bca696), ditherOptions[policy.dither.ordinal], ditherOptions, policy.dither.ordinal,
                    subtitle = ditherNote(policy.dither)) { index ->
                    onChange { it.copy(dither = DitherChoice.entries[index]) }
                }
            }
        }
    }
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
