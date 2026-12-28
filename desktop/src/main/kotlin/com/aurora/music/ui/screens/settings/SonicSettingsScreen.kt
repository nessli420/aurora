package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.ui.theme.Motion
import kotlinx.coroutines.launch

@Composable
fun SonicSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val app = com.aurora.music.desktop.ui.LocalDesktopContainer.current
    val progress by app.sonicEngine.progress.collectAsStateWithLifecycle()
    val analyzed by app.sonicEngine.analyzedCount.collectAsStateWithLifecycle()
    val auto by app.settingsStore.sonicAutoAnalyze.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(SettingsDestinations.analysis.label, onBack)
        SettingsScroll(contentPadding) {

            Box(Modifier.padding(vertical = 16.dp)) {
                SettingsGroup {
                    Row(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(appString(R.string.text_tracks_analyzed_3d39e3, (analyzed)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(appString(R.string.text_powers_sonic_radio_auto_dj_and_mix_transitions_4e309b), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            SettingsSectionTitle(appString(R.string.text_analyze_0e524d))
            Box(Modifier.padding(vertical = 8.dp)) {
                SettingsGroup {
                    Row(
                        Modifier.fillMaxWidth().then(if (progress.running) Modifier else Modifier.pointerHoverIcon(PointerIcon.Hand))
                            .clickable(enabled = !progress.running) { app.sonicEngine.scan() }
                            .padding(horizontal = settingsSide(), vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Crossfade(progress.running, Modifier.size(38.dp), Motion.state(), label = "sonicScan") { running ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (running) CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Filled.Radio, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (progress.running) appString(R.string.text_analyzing_library_c854a6) else appString(R.string.text_analyze_library_afcfa4),
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when {
                                    progress.running -> "${progress.done} / ${progress.total} • ${progress.current}"
                                    analyzed > 0 -> appString(R.string.text_analyzed_tap_to_scan_new_tracks_5933cd, (analyzed))
                                    else -> appString(R.string.text_analyze_the_whole_library_including_streamed_tracks_68593c)
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        AnimatedVisibility(progress.running, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
                            Text(
                                appString(R.string.text_cancel_77dfd2), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.paperClip(RoundedCornerShape(50)).pointerHoverIcon(PointerIcon.Hand).clickable { app.sonicEngine.cancel() }.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            SettingsReveal(progress.failed > 0 || progress.error != null) {
                Text(
                    progress.error ?: appString(R.string.text_tracks_unavailable_tap_analyze_library_to_retry_dc5b2d, (progress.failed)),
                    modifier = Modifier.padding(horizontal = settingsSide()), color = MaterialTheme.colorScheme.error)
            }
            SettingsSectionTitle(appString(R.string.text_automation_a15fde))
            SettingsGroup {
                SettingsSwitchRow(
                    Icons.Filled.AutoAwesome, appString(R.string.text_auto_analyze_on_launch_854335),
                    appString(R.string.text_analyze_new_tracks_across_your_library_including_streams_841790), auto,
                ) { v -> scope.launch { app.settingsStore.setSonicAutoAnalyze(v) } }
            }

            Text(
                appString(R.string.text_sonic_radio_compares_the_actual_sound_of_your_tracks_timbre_harmo_001cdd) +
                    appString(R.string.text_on_your_device_streams_are_read_from_your_server_without_adding_d_4dfc77) +
                    appString(R.string.text_analysis_uses_network_data_and_takes_time_on_large_libraries_comp_a41cc1) +
                    appString(R.string.text_you_can_cancel_and_resume_unavailable_tracks_are_retried_on_the_n_af1eea),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = settingsSide(), vertical = 10.dp),
            )
        }
    }
}
