package com.aurora.music.ui.screens.settings

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.aurora.music.R
import com.aurora.music.data.LoudnessSince
import com.aurora.music.data.LoudnessState
import com.aurora.music.data.SignalPath
import com.aurora.music.data.loudnessState
import com.aurora.music.localization.appString
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.theme.TextButton
import java.util.Locale
import kotlin.math.abs

private const val LOWEST = -40f
private const val NONE = "–"

/** Loudness of what goes out, measured as long as this is on the screen. */
@Composable
fun LoudnessCard(path: SignalPath, watch: LoudnessWatch) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(watch, owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { watch.look() } }
    LoudnessPanel(path, watch::startOver)
}

@Composable
internal fun LoudnessPanel(path: SignalPath, onStartOver: () -> Unit) {
    val state = path.loudnessState
    SettingsGroup {
        if (state == LoudnessState.IDLE || state == LoudnessState.UNAVAILABLE) SettingsCell(16.dp) {
            Title()
            Quiet(appString(if (state == LoudnessState.IDLE) R.string.live_loudness_idle else R.string.live_loudness_unavailable))
        } else Meter(path, onStartOver)
    }
}

@Composable
private fun Title() = Text(appString(R.string.text_loudness_59e6cf), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Meter(path: SignalPath, onStartOver: () -> Unit) {
    val measurements = path.measurements
    val loudness = measurements?.loudness
    var explained by rememberSaveable { mutableStateOf(false) }
    SettingsCell(16.dp) {
        Title()
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(decimal(loudness?.shortTerm), Modifier.alignByBaseline(), style = MaterialTheme.typography.displaySmall.tabular(), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                Text("LUFS", Modifier.alignByBaseline(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
            Quiet(appString(R.string.live_loudness_short))
        }
        Scale(loudness?.shortTerm)
        Steady(counted(loudness?.since, loudness?.countedMs ?: 0, measurements?.playing != false),
            LoudnessSince.entries.map { counted(it, 3_599_000, playing = false) } + counted(null, 0, playing = true), Modifier.padding(top = 12.dp))
        AudioSection(explained) { Quiet(appString(R.string.live_loudness_lufs_about), Modifier.padding(top = 8.dp)) }
    }
    BoxWithConstraints {
        val stacked = maxWidth / LocalDensity.current.fontScale < 240.dp
        Column(Modifier.fillMaxWidth()) {
            @Composable fun row(title: Int, about: Int, value: String, unit: String = "", warn: Boolean = false) = Reading(appString(title), appString(about), value, unit, warn, explained, stacked)
            row(R.string.live_loudness_now, R.string.live_loudness_now_about, decimal(loudness?.momentary), "LUFS")
            row(R.string.live_loudness_average, R.string.live_loudness_average_about, decimal(loudness?.integrated), "LUFS")
            // an untouched file is as loud before as after
            if (loudness == null || measurements.afterAvailable)
                row(R.string.live_loudness_source, R.string.live_loudness_source_about, decimal(measurements?.sourceLoudness?.integrated), "LUFS")
            row(R.string.live_loudness_range, R.string.live_loudness_range_about, decimal(loudness?.range), "LU")
            row(R.string.live_loudness_peak, R.string.live_loudness_peak_about, decimal(loudness?.truePeakDb, plus = true), "dBTP", warn = (loudness?.truePeakDb ?: 0.0) >= .05)
            row(R.string.live_loudness_ratio, R.string.live_loudness_ratio_about, decimal(loudness?.peakToLoudness), "LU")
            row(R.string.live_loudness_correlation, R.string.live_loudness_correlation_about, decimal(loudness?.correlation, plus = true, digits = 2))
        }
    }
    SettingsCell(8.dp) {
        val places = listOf(R.string.live_loudness_with_volume, R.string.live_loudness_before_volume, R.string.live_loudness_untouched).map { appString(it) }
        Steady(loudness?.let { places[if (!measurements.afterAvailable) 2 else if (measurements.volumeIncluded) 0 else 1] }, places, Modifier.padding(top = 4.dp))
        if (path.systemEffects) Quiet(appString(R.string.live_loudness_system_effects), Modifier.padding(top = 4.dp))
        if (measurements?.overlappingPlayers == true) Quiet(appString(R.string.text_crossfade_primary_player_only_8e7de0))
        FlowRow(Modifier.fillMaxWidth().offset(x = (-12).dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onStartOver, Modifier.heightIn(min = 48.dp), enabled = loudness != null) { Text(appString(R.string.live_loudness_restart)) }
            TextButton({ explained = !explained }, Modifier.heightIn(min = 48.dp)) { Text(appString(if (explained) R.string.live_loudness_explain_hide else R.string.live_loudness_explain)) }
        }
    }
}

// as high as the longest of [all], so nothing moves when another one is shown
@Composable
private fun Steady(shown: String?, all: List<String>, modifier: Modifier) = Box(modifier) {
    for (text in all) Quiet(text, Modifier.alpha(0f).clearAndSetSemantics {})
    if (shown != null) Quiet(shown)
}

// from -40 to 0 LUFS, left to right in every language like the scale of any meter
@Composable
private fun Scale(level: Double?) {
    val share by animateFloatAsState(((level ?: Double.NEGATIVE_INFINITY).toFloat().coerceIn(LOWEST, 0f) - LOWEST) / -LOWEST, tween(450, easing = LinearEasing), label = "loudness")
    val fill = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(Modifier.fillMaxWidth().padding(top = 12.dp).height(8.dp)) {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = round)
            if (share > 0f) drawRoundRect(fill, size = Size((size.width * share).coerceAtLeast(size.height), size.height), cornerRadius = round)
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween) {
            for (mark in -40..0 step 10) Text(decimal(mark.toDouble(), digits = 0), style = MaterialTheme.typography.labelSmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun counted(since: LoudnessSince?, ms: Long, playing: Boolean): String {
    if (since == null) return appString(if (playing) R.string.text_waiting_for_audio_samples_e18779 else R.string.text_paused_c7dfb6)
    val text = appString(when (since) {
        LoudnessSince.SONG -> R.string.live_loudness_song
        LoudnessSince.WATCH -> R.string.live_loudness_watch
        LoudnessSince.HAND -> R.string.live_loudness_hand
    }, formatTime((ms / 1000).toInt()))
    return if (playing) text else "$text · ${appString(R.string.text_paused_c7dfb6)}"
}

@Composable
private fun Reading(title: String, about: String, value: String, unit: String, warn: Boolean, explained: Boolean, stacked: Boolean) = SettingsCell(8.dp) {
    val ink = if (warn) MaterialTheme.colorScheme.error else Color.Unspecified
    val shown = if (unit.isEmpty() || value == NONE) value else "\u2066$value $unit\u2069"
    val style = MaterialTheme.typography.bodyLarge.tabular()
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        if (stacked) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(shown, style = style, color = ink, fontWeight = FontWeight.Medium)
        } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyMedium)
            // as wide as its longest value, so the title beside it never wraps anew
            Text(shown, Modifier.alignByBaseline().widthIn(min = with(LocalDensity.current) { style.fontSize.toDp() } * 6.2f), style = style, color = ink,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
        }
        AudioSection(explained) { Quiet(about, Modifier.padding(top = 2.dp)) }
    }
}

private fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")

// signs of its own, since a minus would move to the other end in arabic
private fun decimal(value: Double?, plus: Boolean = false, digits: Int = 1): String {
    if (value == null) return NONE
    if (value.isInfinite()) return "\u2066−∞\u2069"
    val size = String.format(Locale.getDefault(), "%.${digits}f", abs(value))
    val zero = size.none { it.isDigit() && Character.digit(it, 10) > 0 }
    return "\u2066${if (zero) "" else if (value < 0) "−" else if (plus) "+" else ""}$size\u2069"
}
