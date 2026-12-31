package com.aurora.music.ui.correction

import com.aurora.music.R
import com.aurora.music.data.EqDeviceKind
import com.aurora.music.data.EqSkipReason
import com.aurora.music.data.ParsedEq
import com.aurora.music.localization.appString
import java.util.Locale

internal val EqDeviceKind.label: String get() = appString(when (this) {
    EqDeviceKind.ALL -> R.string.text_all_devices_a8b16c
    EqDeviceKind.HEADPHONES -> R.string.text_headphones_studio_1f6f07
    EqDeviceKind.IN_EAR -> R.string.text_iems_wireless_buds_d69c4c
    EqDeviceKind.EARBUDS -> R.string.text_earbuds_open_ear_9a037e
    EqDeviceKind.SPEAKERS -> R.string.text_speakers_bluetooth_6dc246
})

internal val EqDeviceKind.description: String get() = appString(when (this) {
    EqDeviceKind.ALL -> R.string.text_measured_presets_for_wired_and_bluetooth_headphones_earbuds_and_s_dbd541
    EqDeviceKind.HEADPHONES -> R.string.text_over_ear_and_on_ear_headphones_including_studio_and_bluetooth_mod_d79653
    EqDeviceKind.IN_EAR -> R.string.text_in_ear_monitors_and_sealed_wireless_earbuds_match_the_model_and_a_a24f40
    EqDeviceKind.EARBUDS -> R.string.text_unsealed_earbuds_and_measured_open_ear_models_including_shokz_c45724
    EqDeviceKind.SPEAKERS -> R.string.text_measured_speaker_correction_from_spinorama_including_bluetooth_mo_beaf02
})

internal val EqSkipReason.label: String get() = appString(when (this) {
    EqSkipReason.COMMAND -> R.string.eq_skip_command
    EqSkipReason.FILTER_TYPE -> R.string.eq_skip_type
    EqSkipReason.VALUES -> R.string.eq_skip_values
    EqSkipReason.RANGE -> R.string.eq_skip_range
    EqSkipReason.CHANNEL -> R.string.eq_skip_channel
    EqSkipReason.LIMIT -> R.string.eq_skip_limit
    EqSkipReason.SAMPLE_RATE -> R.string.eq_skip_rate
    EqSkipReason.PRESET -> R.string.eq_skip_preset
    EqSkipReason.SCOPE -> R.string.eq_skip_scope
})

internal fun ParsedEq.summary(): String =
    appString(R.string.eq_filters_preamp, filterCount.toString(), String.format(Locale.getDefault(), "%.1f", preampDb))
