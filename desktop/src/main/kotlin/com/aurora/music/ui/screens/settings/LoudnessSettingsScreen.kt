package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.launch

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
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(SettingsDestinations.loudness.label, onBack)
        SettingsList(contentPadding) {
            item { SettingsSectionTitle("ReplayGain") }
            item {
                SegmentedRow(appString(R.string.text_volume_leveling_a9df98), listOf(appString(R.string.text_off_e3de5a), appString(R.string.text_track_b1c5a7), appString(R.string.text_album_dfb4c9)), prefs.replayGain.coerceIn(0, 2)) { mode ->
                    scope.launch { store.setReplayGain(mode) }
                }
            }
            item {
                Text(
                    when (prefs.replayGain) {
                        1 -> appString(R.string.text_track_mode_uses_each_track_s_gain_tag_to_reduce_volume_difference_c08f12)
                        2 -> appString(R.string.text_album_mode_uses_album_gain_tags_to_preserve_relative_levels_withi_99c44e)
                        else -> appString(R.string.text_off_leaves_replaygain_disabled_56fb0f)
                    } + appString(R.string.loudness_about),
                    Modifier.padding(horizontal = settingsSide(), vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (prefs.replayGain != 0) item {
                SettingsGroup {
                    SettingsSliderRow(appString(R.string.text_preamp_fa89ca), trim(playback.replayGainPreampDb), playback.replayGainPreampDb, -GainPolicy.MAX_TRIM_DB..GainPolicy.MAX_TRIM_DB, 59) { v ->
                        scope.launch { store.setReplayGainPreamp(v) }
                    }
                    SettingsSliderRow(appString(R.string.loudness_untagged), trim(playback.replayGainUntaggedDb), playback.replayGainUntaggedDb, -GainPolicy.MAX_TRIM_DB..GainPolicy.MAX_TRIM_DB, 59) { v ->
                        scope.launch { store.setReplayGainUntagged(v) }
                    }
                }
            }
            item {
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
private fun trim(db: Float) = String.format(java.util.Locale.US, "%+.1f dB", db)
