package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.WholeWords
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString

import com.aurora.music.R
import com.aurora.music.localization.localizedSignalLabel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.AudioMeasurements
import com.aurora.music.data.AudioSpectrum
import com.aurora.music.data.PcmLevels
import com.aurora.music.data.Preservation
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.SignalFormat
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofState
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.ui.LocalDesktopContainer
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.Locale
import kotlin.math.ln
import kotlin.math.log10
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.diagnostics.ProofCard

private val NothingPlaying = ProofReport(ProofState.UNAVAILABLE, ProofReason.NOTHING_PLAYING)

@Composable
fun SignalPathScreen(contentPadding: PaddingValues, signalPath: StateFlow<SignalPath>, loudnessWatch: LoudnessWatch, proofWatch: LoudnessWatch?, onBack: () -> Unit, onOpenOutput: () -> Unit, onOpenTest: () -> Unit, windows: Boolean = HostPlatform.isWindows) {
    val path by signalPath.collectAsStateWithLifecycle()
    val rack by LocalDesktopContainer.current.settingsStore.processingRack.collectAsStateWithLifecycle(ProcessingRack())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    WatchLoudness(loudnessWatch)
    if (proofWatch != null) WatchLoudness(proofWatch)
    var reasons by rememberSaveable { mutableStateOf(false) }
    var evidence by rememberSaveable { mutableStateOf(false) }
    var meters by rememberSaveable { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RackTopBar(appString(R.string.text_signal_path_c3e29b), inner = false, onBack)
            RackList(contentPadding, listState) {
                if (!path.active) {
                    item { EmptyState(Icons.Filled.MusicNote, appString(R.string.text_nothing_playing_13ae37), subtitle = appString(R.string.signal_start_playback)) }
                    // it runs on no other system
                    if (proofWatch != null && windows) item(key = "proof") {
                        ProofCard(if (path.proof?.state == ProofState.UNAVAILABLE) path else path.copy(proof = NothingPlaying), proofWatch::startOver)
                    }
                } else {
                    item { PathVerdict(path) }
                    if (proofWatch != null) item(key = "proof") {
                        AudioGap()
                        ProofCard(path, proofWatch::startOver)
                    }
                    path.dropouts?.takeIf { it > 0 }?.let { count -> item {
                        AudioGap()
                        SettingsGroup { AudioCard(appString(R.string.output_dropouts, count)) { AudioLine(appString(R.string.output_dropouts_detail)) } }
                    } }
                    val more = path.reasons.distinct().filter { it != path.note }
                    if (more.isNotEmpty()) item {
                        AudioGap()
                        RackFold(appString(R.string.audio_path_reasons), null, reasons, { reasons = !reasons }) { AudioCard(null) { more.forEach { AudioLine(it) } } }
                    }
                    item { SettingsSectionTitle(appString(R.string.audio_path_stages)) }
                    item {
                        SettingsGroup {
                            path.stages.forEachIndexed { index, stage ->
                                if (index > 0) RackDivider(settingsSide())
                                PathStage(stage)
                            }
                        }
                    }
                    item {
                        AudioGap()
                        RackFold(appString(R.string.audio_path_evidence), null, evidence, { evidence = !evidence }) {
                            AudioCard(null) {
                                path.stages.filter { it.evidence.isNotBlank() }.forEach { stage ->
                                    Text(stage.title.localizedSignalLabel(), style = MaterialTheme.typography.labelLarge)
                                    AudioLine(stage.evidence)
                                }
                                AudioLine(appString(R.string.text_unknown_means_the_active_playback_path_cannot_report_that_detail_c0b60e))
                            }
                        }
                    }
                    item(key = "loudness") {
                        AudioGap()
                        LoudnessCard(path, loudnessWatch::startOver)
                    }
                    path.measurements?.let { measurements ->
                        item { SettingsSectionTitle(appString(R.string.text_digital_sample_levels_eed86c)) }
                        item { MeasurementCard(measurements) }
                    }
                    if (path.nodeMeters.isNotEmpty()) item {
                        AudioGap()
                        RackFold(appString(R.string.text_stage_meters_50fb37), null, meters, { meters = !meters }) {
                            AudioCard(null) {
                                path.nodeMeters.forEach { meter ->
                                    Text(rack.nodes.firstOrNull { rack.enabled && it.id == meter.id }?.shownName() ?: appString(when (meter.id) {
                                        ProductionSerialRack.STANDARD_DSP -> R.string.text_custom_dsp_df083c
                                        ProductionSerialRack.STANDARD_CONVOLUTION -> R.string.text_convolution_1c746e
                                        ProductionSerialRack.STANDARD_LIMITER -> R.string.text_limiter_20fee6
                                        else -> R.string.text_stage_ca6d0e
                                    }), style = MaterialTheme.typography.titleSmall)
                                    AudioLine(String.format(Locale.ROOT, appString(R.string.text_peak_1f_dbfs_change_1f_db_e16aea),
                                        20 * log10(meter.peak.coerceAtLeast(1e-10)), meter.changeDb).replace('-', '\u2212'))
                                    if (meter.bandChangesDb.isNotEmpty()) AudioLine(meter.bandChangesDb.joinToString(" · ") {
                                        String.format(Locale.ROOT, appString(R.string.text_1f_db_02557a), it).replace('-', '\u2212')
                                    })
                                }
                            }
                        }
                    }
                    path.usbDiagnostics?.let { usb -> item {
                        AudioGap()
                        SettingsGroup {
                            AudioCard(appString(R.string.text_usb_transport_39fd7d)) {
                                AudioLine(appString(R.string.text_completed_pending_bf3cd1, (usb.completedFrames), (usb.pendingFrames)))
                                AudioLine(appString(R.string.text_packet_errors_timeouts_e3e49f, (usb.packetErrors), (usb.timeouts)))
                            }
                        }
                    } }
                }
                item { SettingsSectionTitle(appString(R.string.nav_section_more)) }
                item {
                    SettingsGroup {
                        SettingsNavRow(Icons.Filled.Devices, appString(R.string.text_audio_output_2b89cc), appString(R.string.text_choose_a_device_or_output_mode_72ff69), onClick = onOpenOutput)
                        SettingsRowDivider()
                        SettingsNavRow(Icons.Filled.Checklist, SettingsDestinations.soundTest.label, SettingsDestinations.soundTest.description, onClick = onOpenTest)
                        SettingsRowDivider()
                        SettingsNavRow(Icons.Filled.ContentCopy, appString(R.string.text_copy_diagnostic_report_7c8feb), appString(R.string.text_playback_formats_and_processing_no_account_credentials_9d08c4)) {
                            runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(path.toDiagnosticReport()), null) }
                                .onSuccess { scope.launch { snackbar.showSnackbar(appString(R.string.text_signal_path_report_copied_ecc24d)) } }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
}

// the answer first, then the main reason for it
@Composable
private fun PathVerdict(path: SignalPath) = SettingsGroup {
    SettingsCell(16.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(when (path.preservation) {
                Preservation.PRESERVED -> Icons.Filled.Verified
                Preservation.MODIFIED -> Icons.Filled.GraphicEq
                else -> Icons.Filled.Info
            }, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(appString(when (path.preservation) {
                    Preservation.PRESERVED -> R.string.audio_path_unchanged
                    Preservation.MODIFIED -> R.string.audio_path_changed
                    else -> R.string.audio_path_unknown
                }), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(path.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MeasurementCard(measurements: AudioMeasurements) {
    var details by rememberSaveable { mutableStateOf(false) }
    if (!measurements.playing && measurements.before == null && measurements.after == null && measurements.spectrum == null)
        return RackNote(appString(R.string.text_waiting_for_audio_samples_e18779))
    SettingsGroup {
        SettingsCell(12.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioLine(if (measurements.playing) appString(R.string.text_latest_100_ms_sample_windows_332ea8) else appString(R.string.text_paused_last_measured_sample_windows_0c768c))
                MeterReading(appString(R.string.text_before_app_processing_fb479a), measurements.before)
                if (measurements.afterAvailable) MeterReading(appString(R.string.text_after_app_processing_2b0263), measurements.after)
                else AudioLine(appString(R.string.text_after_processing_measurement_unavailable_on_this_path_or_channel_bf6314))
                measurements.spectrum?.let { SpectrumChart(it) } ?: AudioLine(appString(R.string.text_waiting_for_audio_samples_e18779))
                if (measurements.overlappingPlayers) AudioLine(appString(R.string.text_crossfade_primary_player_only_8e7de0))
            }
        }
    }
    AudioGap()
    RackFold(appString(R.string.text_measurement_details_edeee9), null, details, { details = !details }) {
        AudioCard(null) { AudioLine(appString(R.string.text_sample_peak_and_rms_before_output_volume_and_android_effects_leve_08e2a4)) }
    }
}

@Composable
private fun SpectrumChart(spectrum: AudioSpectrum) {
    val before = MaterialTheme.colorScheme.onSurfaceVariant
    val after = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Text(if (spectrum.afterDb != null) appString(R.string.text_aligned_spectrum_da9b60) else appString(R.string.text_source_spectrum_5d8903), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(appString(R.string.text_before_74f396), color = before, style = MaterialTheme.typography.labelMedium)
        if (spectrum.afterDb != null) Text(appString(R.string.text_after_79ba5e), color = after, style = MaterialTheme.typography.labelMedium)
        Text("−100…+6 dBFS", style = MaterialTheme.typography.labelSmall)
    }
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        val maximum = minOf(20_000.0, spectrum.sampleRate / 2.0)
        val span = ln(maximum / 20)
        for (db in listOf(-80f, -60f, -40f, -20f, 0f)) {
            val y = (6 - db) / 106 * size.height
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f)
        }
        fun draw(values: List<Float>, color: androidx.compose.ui.graphics.Color) {
            val path = Path()
            var first = true
            for (bin in 1 until values.size) {
                val hz = bin * spectrum.sampleRate.toDouble() / ((values.size - 1) * 2)
                if (hz < 20 || hz > maximum) continue
                val x = (ln(hz / 20) / span * size.width).toFloat()
                val y = (6 - values[bin].coerceIn(-100f, 6f)) / 106 * size.height
                if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(1.5.dp.toPx()))
        }
        draw(spectrum.beforeDb, before)
        spectrum.afterDb?.let { draw(it, after) }
    }
    LeftToRight { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(appString(R.string.text_20_hz_9d51f9), style = MaterialTheme.typography.labelSmall)
        Text(appString(R.string.text_khz_dd177d, (minOf(20_000, spectrum.sampleRate / 2) / 1000)), style = MaterialTheme.typography.labelSmall)
    } }
}

@Composable
private fun MeterReading(label: String, levels: PcmLevels?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (levels == null) Text(appString(R.string.text_waiting_for_a_complete_mono_or_stereo_pcm_window_c07259), style = MaterialTheme.typography.bodyMedium)
        else {
            fun db(value: Double) = if (value <= 0.0) "−∞" else String.format(Locale.getDefault(), "%.1f", 20 * log10(value)).replace('-', '\u2212')
            Text(appString(R.string.text_peak_rms_dbfs_95c5fb, (if (levels.channels == 1) appString(R.string.text_mono_c5c553) else appString(R.string.text_left_8ae1c3)), (db(levels.leftPeak)), (db(levels.leftRms))),
                style = MaterialTheme.typography.bodyMedium)
            if (levels.channels == 2) Text(appString(R.string.text_peak_rms_dbfs_95c5fb, appString(R.string.text_right_954daa), (db(levels.rightPeak)), (db(levels.rightRms))),
                style = MaterialTheme.typography.bodyMedium)
            Text(appString(R.string.text_full_scale_samples_2918e5, (levels.fullScaleSamples)) + if (levels.invalidSamples > 0) appString(R.string.text_invalid_samples_a16776, (levels.invalidSamples)) else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PathStage(stage: SignalStage) = SettingsCell(12.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        WholeWords(stage.title.localizedSignalLabel(), style = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.primary), fontWeight = FontWeight.Bold)
        stage.format?.let { Text(formatDescription(it), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
        Text(stage.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatDescription(format: SignalFormat): String = buildList {
    add(format.rateHz?.takeIf { it > 0 }?.let { String.format(Locale.getDefault(), appString(R.string.text_1f_khz_92ed69), it / 1000f) }
        ?: appString(R.string.text_rate_unknown_7e2d67))
    add(format.bitDepth?.takeIf { it > 0 }?.let { appString(R.string.text_bit_fd7850, (it)) } ?: appString(R.string.text_depth_unknown_c30135))
    add(when (format.channels) { 1 -> appString(R.string.text_mono_c5c553); 2 -> appString(R.string.text_stereo_f4f390); null, 0 -> appString(R.string.text_channels_unknown_b12d18); else -> appString(R.string.text_channels_f248dd, (format.channels)) })
    format.encoding?.takeIf { it.isNotBlank() }?.let(::add)
}.joinToString(" · ")
