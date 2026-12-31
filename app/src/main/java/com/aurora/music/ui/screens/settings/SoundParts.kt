package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.WholeWords
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.ParamBand
import com.aurora.music.data.SettingsStore
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.lookLabelStyle
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.Switch
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.paperClip
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// optional sections open and close the same way on every audio screen
@Composable
internal fun AudioSection(visible: Boolean, modifier: Modifier = Modifier, spacing: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    AnimatedVisibility(visible, enter = expandVertically(Motion.enter()) + fadeIn(Motion.enter()),
        exit = shrinkVertically(Motion.exit()) + fadeOut(Motion.exit())) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

// where the texts of the sound rows start
@Composable
internal fun soundInset(icon: Boolean = true) = settingsSide() + if (!icon) 0.dp else if (isClassicLook()) 50.dp else 38.dp

// the words and the switch are two targets side by side. a switch that would squeeze the words goes under them
@Composable
internal fun SoundRow(icon: ImageVector?, title: String, summary: String?, checked: Boolean? = null, onCheck: (Boolean) -> Unit = {}, open: Boolean? = null, leads: Boolean = true, onClick: (() -> Unit)? = null) =
    SoundRowLayout(icon, title, summary, Modifier.then(if (onClick == null) Modifier else Modifier
        .clickable(onClickLabel = open?.let { appString(if (it) R.string.text_hide_34d8b6 else R.string.text_show_d97d1e) }, onClick = onClick)),
        end = if (onClick == null) null else when (open) { null -> Icons.AutoMirrored.Filled.KeyboardArrowRight.takeIf { leads }; true -> Icons.Filled.ExpandLess; false -> Icons.Filled.ExpandMore },
        control = checked?.let { { Switch(it, onCheck, Modifier.semantics { contentDescription = title }) } })

// a row that is one large switch
@Composable
internal fun SoundSwitchRow(icon: ImageVector, title: String, summary: String?, checked: Boolean, onCheck: (Boolean) -> Unit) =
    Box(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onCheck)) {
        SoundRowLayout(icon, title, summary, Modifier, null) { Switch(checked, null) }
    }

@Composable
private fun SoundArrow(icon: ImageVector?) { if (icon != null) Icon(icon, null, Modifier.padding(start = 4.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
private fun SoundRowLayout(icon: ImageVector?, title: String, summary: String?, tap: Modifier, end: ImageVector?, control: (@Composable () -> Unit)?) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val side = settingsSide()
    val lead = soundInset(icon != null)
    val room = maxWidth - lead - (if (control == null) side - 8.dp else side + 60.dp) - (if (end == null) 0.dp else 24.dp)
    val least = maxOf(160.dp, 120.dp * LocalDensity.current.fontScale)
    // on a small phone the arrow stands beside the title, so the switch still has its place
    val slim = control != null && end != null && room < least && room + 24.dp >= least
    val under = control != null && !slim && room < least
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(tap.weight(1f).heightIn(min = 60.dp).padding(start = side, end = if (control == null || under) side - 8.dp else 0.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) Box(Modifier.size(lead - side - 12.dp, 38.dp), Alignment.CenterStart) {
                    if (isClassicLook()) Box(Modifier.size(38.dp).paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
                        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    } else Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.padding(start = if (icon == null) 0.dp else 12.dp).weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WholeWords(title, if (isClassicLook()) MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium) else lookLabelStyle(), Modifier.weight(1f, false))
                        if (slim) SoundArrow(end)
                    }
                    if (!summary.isNullOrBlank()) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!slim) SoundArrow(end)
            }
            if (control != null && !under) Box(Modifier.padding(start = 8.dp, end = side)) { control() }
        }
        if (control != null && under) Box(Modifier.padding(start = lead, bottom = 8.dp).heightIn(min = 48.dp), Alignment.CenterStart) { control() }
    }
}

// a line of text beside the button that changes it
@Composable
internal fun SoundLine(text: String, action: String, error: Boolean = false, onClick: () -> Unit) = BesideOrUnder({
    Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}, 12.dp) { TextButton(onClick = onClick, Modifier.defaultMinSize(1.dp)) { Text(action) } }

// [scale] is what one unit of the setting counts on the slider, 100 for percent
@Composable
internal fun SoundSlider(name: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: (Float) -> String, step: Float, grid: Float = step, scale: Float = 1f,
    beside: @Composable () -> Unit = {}, write: suspend (Float) -> Unit) {
    val live = rememberLiveValue(value) { write(it) }
    val now = (live.local ?: value) * scale
    val span = range.start * scale..range.endInclusive * scale
    val decimals = if (grid >= 1f) 0 else if (grid >= 0.1f) 1 else 2
    fun even(v: Float) = ((v / grid).roundToInt() * grid.toDouble()).toFloat()
    fun set(v: Float) = live.set((v / scale).coerceIn(range))
    ValueSlider(name, now, span, span, false, shown(now), { "%.${decimals}f".format(it).replace('-', '−') }, { v, by -> v + by * step }, ::even, beside, ::set, {}, ::set)
}

internal fun percentText(value: Float) = rackNumber(value.toDouble(), "%")

// what shapes the sound right now, in the order of the page
internal fun soundNames(audio: AudioPrefs, headphones: String): List<String> = buildList {
    val points = audio.dspParametric.any { it.isEnabled }
    if (audio.dspGraphicBands.any { it != 0f } || points && headphones.isBlank() || audio.dspPreampDb != 0f && !points) add(R.string.text_equalizer_3b64a9)
    if (points && headphones.isNotBlank()) add(R.string.text_headphones_453cce)
    if (audio.dspCrossfeed > 0f) add(R.string.text_crossfeed_e6b7b4)
    if (audio.dspWidth != 1f) add(R.string.text_stereo_width_336051)
    if (audio.dspSaturation > 0f) add(R.string.sound_warmth)
    if (audio.dspCompEnabled) add(R.string.text_compressor_b23f61)
    if (audio.dspLimiterEnabled) add(R.string.text_limiter_20fee6)
    if (audio.channelsAdjusted()) add(R.string.sound_balance)
}.map { appString(it) }

internal fun AudioPrefs.channelsAdjusted() = dspBalance != 0f || dspDelayLeftMs > 0f || dspDelayRightMs > 0f || dspTrimLeftDb != 0f || dspTrimRightDb != 0f

// slider drags land in a conflated draft so datastore writes never overlap or drop edits
internal class EqDraft(private val store: SettingsStore, private val ready: suspend () -> Unit) {
    val graphic = MutableStateFlow<Pair<Int, List<Float>>?>(null)
    val bands = MutableStateFlow<List<ParamBand>?>(null)

    suspend fun run() = coroutineScope {
        launch { send(graphic) { store.setDspGraphic(it.first, it.second) } }
        launch { send(bands) { store.setDspParametric(it) } }
    }

    // a draft stays a moment after its write, or the old value would show until the saved one arrives
    private suspend fun <T : Any> send(draft: MutableStateFlow<T?>, write: suspend (T) -> Unit) {
        var sent: T? = null
        try {
            draft.collect { v ->
                if (v == null) return@collect
                ready(); write(v); sent = v
                delay(LIVE_WRITE_MS)
                if (draft.compareAndSet(v, null)) sent = null
            }
        } finally {
            draft.value?.takeIf { it != sent }?.let { v -> withContext(NonCancellable) { ready(); write(v) } }
        }
    }
}
