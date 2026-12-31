package com.aurora.music.ui.correction

import com.aurora.music.R
import com.aurora.music.data.EqDeviceKind
import com.aurora.music.data.EqSkipReason
import com.aurora.music.data.ParsedEq
import com.aurora.music.localization.appString
import java.util.Locale

internal val EqDeviceKind.label: String get() = appString(when (this) {
    EqDeviceKind.ALL -> R.string.headphones_kind_all
    EqDeviceKind.HEADPHONES -> R.string.headphones_kind_over
    EqDeviceKind.IN_EAR -> R.string.headphones_kind_in
    EqDeviceKind.EARBUDS -> R.string.headphones_kind_earbuds
    EqDeviceKind.SPEAKERS -> R.string.concert_listen_speakers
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
