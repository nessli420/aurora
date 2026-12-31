package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity

@Composable
fun LoudnessSettingsScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenSignalPath: () -> Unit,
) {
    val container = LocalDesktopContainer.current
    val store = container.settingsStore
    val scan by container.loudnessScanner.progress.collectAsStateWithLifecycle()
    val prefs by store.audioPrefs.collectAsStateWithLifecycle(initialValue = AudioPrefs())
    val playback by store.playbackPrefs.collectAsStateWithLifecycle(initialValue = PlaybackPrefs())
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxWidth()) {
        RackTopBar(SettingsDestinations.loudness.label, inner = false, onBack)
        RackList(contentPadding, listState) {
            item {
                SettingsGroup {
                    val modes = listOf(appString(R.string.text_off_e3de5a), appString(R.string.text_track_b1c5a7), appString(R.string.text_album_dfb4c9))
                    val mode = prefs.replayGain.coerceIn(0, 2)
                    fun choose(next: Int) { scope.launch { store.setReplayGain(next) } }
                    // with large text three words side by side would be cut
                    if (LocalDensity.current.fontScale > 1.4f) RackChoiceRow(appString(R.string.text_volume_leveling_a9df98), modes, mode, onSelect = ::choose)
                    else SegmentedRow(appString(R.string.text_volume_leveling_a9df98), modes, mode) { choose(it) }
                    RackNote(appString(when (mode) {
                        1 -> R.string.text_track_mode_uses_each_track_s_gain_tag_to_reduce_volume_difference_c08f12
                        2 -> R.string.text_album_mode_uses_album_gain_tags_to_preserve_relative_levels_withi_99c44e
                        else -> R.string.text_off_leaves_replaygain_disabled_56fb0f
                    }))
                    SettingsReveal(prefs.replayGain != 0) {
                        RackDivider(settingsSide())
                        GainRow(appString(R.string.text_preamp_fa89ca), playback.replayGainPreampDb) { store.setReplayGainPreamp(it) }
                        GainRow(appString(R.string.loudness_untagged), playback.replayGainUntaggedDb) { store.setReplayGainUntagged(it) }
                    }
                }
            }
            item {
                AudioGap()
                SettingsGroup {
                    SettingsNavRow(Icons.Filled.GraphicEq, appString(if (scan.running) R.string.text_scanning_replaygain_c527cc else R.string.text_scan_replaygain_d09e86),
                        when {
                            scan.running && scan.total > 0 -> "${scan.done} / ${scan.total} • ${scan.current}"
                            scan.failed > 0 -> appString(R.string.loudness_failed, scan.failed)
                            else -> appString(R.string.loudness_scan_hint)
                        }, if (scan.running) appString(R.string.text_cancel_77dfd2) else null) {
                        if (scan.running) container.loudnessScanner.cancel() else container.loudnessScanner.scan()
                    }
                }
            }
            item { RackNote(appString(R.string.loudness_about).trim()) }
            item { SettingsSectionTitle(appString(R.string.text_related_settings_661f04)) }
            item {
                SettingsGroup {
                    SettingsDestinationRow(Icons.Filled.Tune, SettingsDestinations.equalizer,
                        appString(R.string.text_preamp_limiter_and_other_effect_gain_controls_32ddcd), onClick = onOpenEq)
                    SettingsRowDivider()
                    SettingsDestinationRow(Icons.Filled.Route, SettingsDestinations.signalPath,
                        appString(R.string.text_check_whether_volume_leveling_is_active_or_bypassed_05e612), onClick = onOpenSignalPath)
                }
            }
        }
    }
}

// the slider moves in half steps, a typed value is kept as it is
@Composable
private fun GainRow(title: String, value: Float, save: suspend (Float) -> Unit) {
    val live = rememberLiveValue(value, save)
    val range = -GainPolicy.MAX_TRIM_DB..GainPolicy.MAX_TRIM_DB
    AudioSliderRow(title, live.local ?: value, range, ::trim, audioTenth(range), fromPlace = { (it * 2).roundToInt() / 2f }) { live.set(it) }
}

private fun trim(db: Float) = if (abs(db) < 0.05f) rackDb(0f) else (if (db > 0) "+" else "") + rackDb(db)
