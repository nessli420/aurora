package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import com.aurora.music.ui.components.wheelScrollsHorizontally
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Exposure
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.theme.Slider
import com.aurora.music.ui.theme.Switch
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.music.R
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.EqCurve
import com.aurora.music.data.EqShape
import com.aurora.music.data.EqShapes
import com.aurora.music.data.FilterType
import com.aurora.music.data.ParamBand
import com.aurora.music.data.RackEqPhase
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.playback.DspBand
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.GraphicLayout
import com.aurora.music.playback.engine.EqResponseCalculator
import com.aurora.music.playback.engine.PrecisionDspCoeffBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import com.aurora.music.ui.theme.themedCorner
import com.aurora.music.util.parseDecimal

private const val SLIDERS = 0
private const val POINTS = 1
private const val MIN_HZ = 20f
private const val MAX_HZ = 20_000f
private const val SLIDER_DB = 12f
private const val PER_SLIDER = 8
private val LOG_SPAN = ln(MAX_HZ / MIN_HZ)
private val CURVE_HZ = DoubleArray(192) { MIN_HZ * (MAX_HZ / MIN_HZ).toDouble().pow(it / 191.0) }
private val GRID_HZ = floatArrayOf(32f, 64f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
private val PlotPad = 12.dp
private val SliderHeight = 208.dp

private data class SliderSet(val layout: Int, val gains: List<Float>)

// what was there before a tap replaced it, on offer while the replacement is untouched
private class Replaced<T>(val before: T, val after: T)

@Suppress("UNCHECKED_CAST")
private fun <T> replacedSaver(save: (T) -> List<Any?>, read: (List<Any?>) -> T) = listSaver<Replaced<T>?, Any>(
    { r -> if (r == null) emptyList() else listOf(ArrayList(save(r.before)), ArrayList(save(r.after))) }, { (before, after) -> Replaced(read(before as List<Any?>), read(after as List<Any?>)) })

@Suppress("UNCHECKED_CAST")
private val ReplacedSliders = replacedSaver<SliderSet>({ listOf(it.layout, ArrayList(it.gains)) }, { (layout, gains) -> SliderSet(layout as Int, gains as List<Float>) })

@Suppress("UNCHECKED_CAST")
private val ReplacedPoints = replacedSaver<List<ParamBand>>({ points -> points.map { arrayListOf(it.freqHz, it.gainDb, it.q, it.type, it.filterId, it.enabled, it.order, it.coefficients?.let(::ArrayList)) } }, { points ->
    points.map { p -> (p as List<Any?>).let { ParamBand(it[0] as Float, it[1] as Float, it[2] as Float, it[3] as Int, it[4] as String?, it[5] as Boolean?, it[6] as Int?, it[7] as List<Double>?) } }
})

// shows the value under the finger or the saved one, and sends a drag on at most every LIVE_WRITE_MS
@Stable
private class Edited<T : Any>(private val saved: State<T>, private val send: State<(T) -> Unit>) {
    val live = LiveValue<T>().also { it.write = { v -> send.value(v) } }
    val now: T get() = live.local ?: saved.value
    fun drag(v: T) = live.set(v)
    fun set(v: T) { live.local = v; live.pending.value = null; send.value(v) }
    fun done() { live.pending.value?.let(::set) }
}

@Composable
private fun <T : Any> rememberEdited(stored: T, send: (T) -> Unit): Edited<T> {
    val saved = rememberUpdatedState(stored)
    val latest = rememberUpdatedState(send)
    val edited = remember { Edited(saved, latest) }
    LaunchedEffect(edited) { edited.live.run() }
    // read here and not in the composition, so a drag only redraws what shows it
    LaunchedEffect(edited) {
        snapshotFlow { edited.live.local to saved.value }.collectLatest { (local, kept) ->
            if (local == null) return@collectLatest
            if (local != kept) delay(1_000)
            edited.live.local = null
        }
    }
    return edited
}

// sliders and points both apply, so each view draws what they add up to
@Composable
internal fun EqEditor(
    layoutIndex: Int,
    graphicGains: List<Float>,
    bands: List<ParamBand>,
    maxBands: Int,
    sampleRate: Int,
    curve: EqCurve,
    onCurve: (EqCurve) -> Unit,
    onGraphic: (Int, List<Float>) -> Unit,
    onBands: (List<ParamBand>) -> Unit,
    preamp: @Composable () -> Unit,
    footer: String? = null,
    limitHint: String? = null,
    limitAction: Pair<String, () -> Unit>? = null,
    phase: RackEqPhase = RackEqPhase.MINIMUM,
    onPhase: ((RackEqPhase) -> Unit)? = null,
    tools: List<EqTool> = emptyList(),
) {
    val count = DspCoeffBuilder.graphicLayout(layoutIndex, graphicGains).freqs.size
    val sliders = rememberEdited(SliderSet(layoutIndex, List(count) { graphicGains.getOrElse(it) { 0f } })) { onGraphic(it.layout, it.gains) }
    val points = rememberEdited(bands, onBands)
    val rate = sampleRate.coerceIn(8_000, 768_000)
    var mode by rememberSaveable { mutableIntStateOf(if (bands.isNotEmpty() && graphicGains.all { it == 0f }) POINTS else SLIDERS) }
    Column(Modifier.fillMaxWidth()) {
        SettingsCell(8.dp) { SegmentedChoice(listOf(appString(R.string.eq_slider_count), appString(R.string.eq_points)), mode) { mode = it } }
        val maths = EqMaths(rate, curve, phase)
        if (mode == SLIDERS) SlidersView(sliders, points, maths) { mode = POINTS }
        else PointsView(sliders, points, maths, maxBands, footer, limitHint, limitAction) { mode = SLIDERS }
        preamp()
        RackDivider(settingsSide())
        val allPass by remember(points) { derivedStateOf { points.now.any { it.isEnabled && it.filterType == FilterType.ALL_PASS } } }
        EqMore(maths, allPass, onCurve, onPhase, tools)
    }
}

internal class EqTool(val icon: ImageVector, val label: String, val onClick: () -> Unit)

// how the filters are worked out
private data class EqMaths(val rate: Int, val curve: EqCurve, val phase: RackEqPhase)

private val PHASES = listOf(R.string.eq_phase_minimum, R.string.eq_phase_mixed, R.string.eq_phase_linear)
internal fun RackEqPhase.label() = appString(PHASES[ordinal])

// what most people never need: how the filters are worked out, and eq files
@Composable
private fun EqMore(maths: EqMaths, allPass: Boolean, onCurve: (EqCurve) -> Unit, onPhase: ((RackEqPhase) -> Unit)?, tools: List<EqTool>) {
    var open by rememberSaveable { mutableStateOf(false) }
    val matched = maths.curve == EqCurve.MATCHED
    val shapes = listOf(appString(R.string.eq_curve_matched), appString(R.string.eq_curve_classic))
    val summary = listOfNotNull("${appString(R.string.eq_curve_title)}: ${shapes[if (matched) 0 else 1]}", onPhase?.let { "${appString(R.string.text_phase_f6371a)}: ${maths.phase.label()}" }) + tools.map { it.label }
    RowScaffold(null, appString(R.string.text_more_4bab2d), summary.joinToString(" · "), { open = !open }) {
        Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, appString(if (open) R.string.text_hide_34d8b6 else R.string.text_show_d97d1e), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsReveal(open) {
        SegmentedRow(appString(R.string.eq_curve_title), shapes, if (matched) 0 else 1) { onCurve(if (it == 0) EqCurve.MATCHED else EqCurve.COMPATIBLE) }
        Hint(appString(if (matched) R.string.eq_curve_matched_about else R.string.eq_curve_classic_about))
        if (onPhase != null) {
            SegmentedRow(appString(R.string.text_phase_f6371a), RackEqPhase.entries.map { it.label() }, maths.phase.ordinal) { onPhase(RackEqPhase.entries[it]) }
            val delayMs = remember(maths) { EqResponseCalculator.delayMs(maths.phase, maths.rate).roundToInt() }
            Hint(when (maths.phase) {
                RackEqPhase.MINIMUM -> appString(R.string.eq_phase_minimum_about)
                RackEqPhase.MIXED -> appString(R.string.eq_phase_mixed_about, delayMs)
                RackEqPhase.LINEAR -> appString(R.string.eq_phase_linear_about, delayMs)
            })
            if (maths.phase != RackEqPhase.MINIMUM && allPass) Hint(appString(R.string.eq_phase_all_pass))
        }
        tools.forEach { tool ->
            RackDivider(settingsSide())
            RowScaffold(tool.icon, tool.label, null, tool.onClick) {}
        }
    }
}

// where a text button has to start for its text to line up with the rows
@Composable
internal fun buttonSide(): Dp = (settingsSide() - 12.dp).coerceAtLeast(0.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlidersView(sliders: Edited<SliderSet>, points: Edited<List<ParamBand>>, maths: EqMaths, onPoints: () -> Unit) {
    val shape by remember(sliders) { derivedStateOf { sliders.now.let { it.layout to it.gains.size } } }
    val (index, count) = shape
    val layout = remember(shape) { DspCoeffBuilder.graphicLayout(index, List(count) { 0f }) }
    val curve by remember(layout) { derivedStateOf { EqShapes.matching(layout.freqs, sliders.now.gains) } }
    var replaced by rememberSaveable(stateSaver = ReplacedSliders) { mutableStateOf<Replaced<SliderSet>?>(null) }
    val undo by remember(sliders) { derivedStateOf { replaced?.takeIf { it.after == sliders.now }?.before } }
    // a ready curve is one tap away, so only values set by hand are kept for undo
    fun replace(next: SliderSet, keep: Boolean = curve == null) {
        val now = sliders.now
        if (next == now) return
        val before = undo ?: now.takeIf { keep }
        sliders.set(next)
        replaced = before?.let { Replaced(it, next) }
    }
    fun relayout(target: Int, size: Int) {
        val next = if (target == DspCoeffBuilder.CUSTOM_LAYOUT) DspCoeffBuilder.customLayout(size) else DspCoeffBuilder.GRAPHIC_LAYOUTS[target]
        replace(SliderSet(target, curve?.let { EqShapes.gains(it, next.freqs) } ?: resample(layout, sliders.now.gains, next)))
    }
    CurveChips(curve) { replace(SliderSet(index, EqShapes.gains(it, layout.freqs))) }
    val scroll = rememberScrollState()
    var fits by remember { mutableStateOf(true) }
    SliderPicture(layout, sliders, points, maths, scroll) { fits = it }
    val hand = Modifier.pointerHoverIcon(PointerIcon.Hand)
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = buttonSide()), Arrangement.SpaceBetween) {
        FlowRow {
            SliderCountMenu(index, count, ::relayout)
            TextButton(onClick = { replace(SliderSet(index, List(count) { 0f }), keep = true) }, enabled = curve != EqShape.FLAT, modifier = hand) { Text(appString(R.string.eq_reset)) }
            undo?.let { before -> TextButton(onClick = { sliders.set(before); replaced = null }, modifier = hand) { Text(appString(R.string.text_undo_39fc72)) } }
        }
        if (!fits) PageButtons(scroll)
    }
    if (index == DspCoeffBuilder.CUSTOM_LAYOUT) SliderCountRow(count) { relayout(index, it) }
    val also by remember(points) { derivedStateOf { points.now.count { it.isEnabled } } }
    if (also > 0) AlsoLine(appPlural(R.plurals.eq_points_too, also), appString(R.string.eq_show_points), onPoints)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun CurveChips(current: EqShape?, onPick: (EqShape) -> Unit) {
    val scroll = rememberLazyListState(((current?.ordinal ?: 0) - 1).coerceAtLeast(0))
    LaunchedEffect(current) { current?.let { scroll.reveal(it.ordinal) } }
    LazyRow(Modifier.fillMaxWidth().wheelScrollsHorizontally(scroll), scroll, PaddingValues(horizontal = settingsSide()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(EqShape.entries) { _, curve ->
            FilterChip(curve == current, { onPick(curve) }, { Text(curve.label(), maxLines = 1) }, Modifier.pointerHoverIcon(PointerIcon.Hand))
        }
    }
}

private fun EqShape.label(): String = appString(when (this) {
    EqShape.FLAT -> R.string.eq_curve_flat
    EqShape.MORE_BASS -> R.string.eq_curve_more_bass
    EqShape.LESS_BASS -> R.string.eq_curve_less_bass
    EqShape.MORE_TREBLE -> R.string.eq_curve_more_treble
    EqShape.LESS_TREBLE -> R.string.eq_curve_less_treble
    EqShape.VOCALS -> R.string.dig_vocals
    EqShape.WARM -> R.string.eq_curve_warm
    EqShape.BRIGHT -> R.string.eq_curve_bright
    EqShape.LATE_NIGHT -> R.string.eq_curve_late_night
    EqShape.SMALL_SPEAKERS -> R.string.eq_curve_small_speakers
})

// scrolls only when the item isn't whole on screen, and leaves the one before it in sight
private suspend fun LazyListState.reveal(index: Int) {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null || item.offset < 0 || item.offset + item.size > layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding) animateScrollToItem((index - 1).coerceAtLeast(0))
}

@Composable
private fun SliderCountMenu(index: Int, count: Int, onPick: (Int, Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
            Text(appPlural(R.plurals.eq_sliders, count))
            Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            (DspCoeffBuilder.GRAPHIC_LAYOUTS.map { appPlural(R.plurals.eq_sliders, it.freqs.size) } + appString(R.string.eq_custom)).forEachIndexed { i, name ->
                MenuChoice(name, i == index) { open = false; if (i != index) onPick(i, count) }
            }
        }
    }
}

@Composable
private fun MenuChoice(name: String, picked: Boolean, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(name, fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal) }, onClick = onClick, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
    trailingIcon = if (picked) { { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) } } else null,
)

@Composable
private fun SliderCountRow(count: Int, onCount: (Int) -> Unit) = BesideOrUnder({ RowName(appString(R.string.eq_slider_count)) }, 12.dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton(Icons.Filled.Remove, appString(R.string.eq_fewer_sliders), count > DspCoeffBuilder.MIN_GRAPHIC) { onCount(count - 1) }
        Text(whole(count), Modifier.sizeIn(minWidth = 32.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        StepButton(Icons.Filled.Add, appString(R.string.eq_more_sliders), count < DspCoeffBuilder.MAX_GRAPHIC) { onCount(count + 1) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, Modifier.pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default), enabled) { Icon(icon, label) }
}

// what the other view adds to the sound, with a way there
@Composable
private fun AlsoLine(text: String, action: String, onClick: () -> Unit) = BesideOrUnder({
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}, 12.dp) { TextButton(onClick, Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(action) } }

@Composable
private fun RowName(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)

// beside the text while it fits, else under it; [inset] is the control's own empty edge
@Composable
internal fun BesideOrUnder(text: @Composable () -> Unit, inset: Dp = 0.dp, control: @Composable () -> Unit) = Layout(listOf(text, control),
    Modifier.fillMaxWidth().padding(horizontal = settingsSide())) { (texts, controls), limits ->
    val action = controls.single().measure(Constraints(maxWidth = limits.maxWidth))
    val room = limits.maxWidth - action.width - 12.dp.roundToPx()
    val beside = room >= minOf(texts.single().maxIntrinsicWidth(Constraints.Infinity), 160.dp.roundToPx()) && room >= texts.single().minIntrinsicWidth(Constraints.Infinity)
    val name = texts.single().measure(Constraints(maxWidth = if (beside) room else limits.maxWidth))
    val height = if (beside) maxOf(name.height, action.height) else name.height + action.height
    layout(limits.maxWidth, height) {
        name.placeRelative(0, if (beside) (height - name.height) / 2 else 0)
        action.placeRelative(if (beside) limits.maxWidth - action.width + inset.roundToPx() else -inset.roundToPx(), if (beside) (height - action.height) / 2 else name.height)
    }
}

private class Plot(width: Float, height: Float, val left: Float, val top: Float, bottom: Float, val range: Float) {
    val w = width - left
    val h = height - top - bottom
    fun x(hz: Float) = left + ln(hz.coerceIn(MIN_HZ, MAX_HZ) / MIN_HZ) / LOG_SPAN * w
    fun y(db: Float) = top + (1f - (db.coerceIn(-range, range) + range) / (2 * range)) * h
    fun hz(x: Float) = (MIN_HZ * exp((x - left) / w * LOG_SPAN)).coerceIn(MIN_HZ, MAX_HZ)
    fun db(y: Float) = ((1f - (y - top) / h) * 2 * range - range).coerceIn(-range, range)
    fun line(curve: FloatArray) = Path().apply {
        curve.forEachIndexed { i, db ->
            val x = left + i / (curve.size - 1f) * w
            if (i == 0) moveTo(x, y(db)) else lineTo(x, y(db))
        }
    }
    fun area(curve: FloatArray) = line(curve).apply { lineTo(left + w, y(0f)); lineTo(left, y(0f)); close() }
}

private fun rangeFor(peak: Float) = when { peak <= 12f -> 12f; peak <= 18f -> 18f; else -> 24f }

@Composable
private fun plotStyle(): TextStyle = MaterialTheme.typography.labelSmall.let {
    it.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = if (it.fontSize.value < 11f) 11.sp else it.fontSize, letterSpacing = 0.sp,
        // some themes set labels in a monospace, too wide for ten sliders on a phone
        fontFamily = MaterialTheme.typography.bodySmall.fontFamily,
        fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
}

// the low end stays on the left in every language
@Composable
internal fun LeftToRight(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

@Composable
private fun SliderPicture(layout: GraphicLayout, sliders: Edited<SliderSet>, points: Edited<List<ParamBand>>, maths: EqMaths, scroll: ScrollState, onFits: (Boolean) -> Unit) = LeftToRight {
    val curves = remember(layout, maths.rate, maths.curve) { CurveBank(sliderHz(layout.freqs), maths) }
    val total = rememberTotal(curves, sliders, points, maths)
    val range by remember(total) { derivedStateOf { rangeFor(total.value.maxOf { abs(it) }) } }
    // the scale waits for the finger to lift, or the knob would run from under it
    var held by remember { mutableStateOf<Float?>(null) }
    val scale = animateFloatAsState(held ?: range, Motion.state(), label = "eqRange")

    val style = plotStyle()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val names = remember(layout, whole(1)) { layout.freqs.map(::shortHz) }
    val widest = remember(names, style, density) { (names + signed(-SLIDER_DB)).maxOf { measurer.measure(it, style).size.width } }
    val side = remember(style, density) { measurer.measure(wholeDb(-24f), style).size }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, top = 8.dp)) {
        val textHeight = with(density) { side.height.toDp() } + 4.dp
        val scaleWidth = with(density) { side.width.toDp() } + 2.dp
        val need = with(density) { widest.toDp() }
        val room = (maxWidth - scaleWidth) / layout.freqs.size
        val fits = room >= need + 1.dp
        val column = if (fits) room else (need + 8.dp).coerceAtLeast(40.dp)
        SideEffect { onFits(fits) }
        Row {
            DbScale(scale, style, Modifier.padding(vertical = textHeight).size(scaleWidth, SliderHeight))
            Box(Modifier.weight(1f).then(if (fits) Modifier else Modifier.fadeSides(scroll).wheelScrollsHorizontally(scroll).horizontalScroll(scroll))) {
                SliderCanvas(layout.freqs.size, sliders, total, scale, Modifier.matchParentSize().padding(vertical = textHeight))
                Row {
                    layout.freqs.forEachIndexed { i, hz ->
                        GainSlider(i, hz, names[i], sliders, scale, style, textHeight, Modifier.width(column)) { held = if (it) scale.value else null }
                    }
                }
            }
        }
    }
}

// a mouse has no swipe
@Composable
private fun PageButtons(scroll: ScrollState) = LeftToRight { Row {
    val scope = rememberCoroutineScope()
    fun page(direction: Int) { scope.launch { scroll.animateScrollBy(direction * scroll.viewportSize * 0.8f) } }
    StepButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, appString(R.string.text_previous_50f942), scroll.canScrollBackward) { page(-1) }
    StepButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, appString(R.string.text_next_bc9819), scroll.canScrollForward) { page(1) }
} }

private fun Modifier.fadeSides(scroll: ScrollState): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val edge = 28.dp.toPx()
    if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = edge), blendMode = BlendMode.DstIn)
    if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(0f to Color.Black, 1f to Color.Transparent, startX = size.width - edge, endX = size.width), blendMode = BlendMode.DstIn)
}

@Composable
private fun DbScale(range: State<Float>, style: TextStyle, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        val plot = Plot(size.width, size.height, 0f, PlotPad.toPx(), PlotPad.toPx(), range.value)
        for (step in -2..2) {
            val db = range.value * step / 2
            val text = measurer.measure(wholeDb(db), style)
            drawText(text, topLeft = Offset(size.width - 2.dp.toPx() - text.size.width, plot.y(db) - text.size.height / 2f))
        }
    }
}

@Composable
private fun SliderCanvas(count: Int, sliders: Edited<SliderSet>, total: State<FloatArray>, range: State<Float>, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val plot = Plot(size.width, size.height, 0f, PlotPad.toPx(), PlotPad.toPx(), range.value)
        for (step in -2..2) plot.y(range.value * step / 2).let { y -> drawLine(muted.copy(alpha = if (step == 0) .4f else .14f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx()) }
        drawPath(plot.area(total.value), accent.copy(alpha = .12f))
        drawPath(plot.line(total.value), accent.copy(alpha = .5f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        val gains = sliders.now.gains
        for (i in 0 until count) {
            val x = size.width * (i + .5f) / count
            val y = plot.y(gains.getOrElse(i) { 0f })
            drawLine(muted.copy(alpha = .28f), Offset(x, plot.y(SLIDER_DB)), Offset(x, plot.y(-SLIDER_DB)), 4.dp.toPx(), StrokeCap.Round)
            drawLine(accent, Offset(x, plot.y(0f)), Offset(x, y), 4.dp.toPx(), StrokeCap.Round)
            drawCircle(accent, 9.dp.toPx(), Offset(x, y))
        }
    }
}

// only the touch and the texts: the canvas behind the row draws the track and the knob
@Composable
private fun GainSlider(index: Int, hz: Float, name: String, sliders: Edited<SliderSet>, range: State<Float>, style: TextStyle, textHeight: Dp, modifier: Modifier, onHold: (Boolean) -> Unit) {
    val value by remember(sliders, index) { derivedStateOf { sliders.now.gains.getOrElse(index) { 0f } } }
    val hold by rememberUpdatedState(onHold)
    fun moved(db: Float) = sliders.now.let { set -> set.copy(gains = set.gains.mapIndexed { i, g -> if (i == index) roundTenth(db.coerceIn(-SLIDER_DB, SLIDER_DB)) else g }) }
    val spoken = if (hz < 1_000f) appString(R.string.text_hz_648ee5, name) else appString(R.string.reverb_value_khz, name.dropLast(1))
    val state = appString(R.string.concert_loudness_value, signed(value))
    Column(modifier.semantics(mergeDescendants = true) {
        contentDescription = spoken
        stateDescription = state
        progressBarRangeInfo = ProgressBarRangeInfo(value, -SLIDER_DB..SLIDER_DB)
        setProgress { sliders.set(moved(it)); true }
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(signed(value), Modifier.height(textHeight), style = style, color = if (value == 0f) style.color else MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
        Box(Modifier.fillMaxWidth().height(SliderHeight).pointerHoverIcon(PointerIcon.Hand).pointerInput(sliders, index) {
            var tapped = 0L
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val plot = Plot(size.width.toFloat(), size.height.toFloat(), 0f, PlotPad.toPx(), PlotPad.toPx(), range.value)
                val knob = plot.y(sliders.now.gains.getOrElse(index) { 0f })
                val off = abs(down.position.y - knob)
                if (off > 24.dp.toPx()) { waitForUpOrCancellation()?.let { sliders.set(moved(plot.db(it.position.y))) }; return@awaitEachGesture }
                try {
                    when (dragFrom(down, sideways = false, onStart = { hold(true) }) { by -> sliders.drag(moved(plot.db(knob + by.y))) }) {
                        DragEnd.DRAGGED -> sliders.done()
                        DragEnd.TAPPED -> if (off > 14.dp.toPx()) sliders.set(moved(plot.db(down.position.y)))
                            else if (down.uptimeMillis - tapped <= viewConfiguration.doubleTapTimeoutMillis) { tapped = 0L; sliders.set(moved(0f)) }
                            else tapped = down.uptimeMillis
                        DragEnd.LOST -> {}
                    }
                } finally { hold(false) }
            }
        })
        Text(name, Modifier.height(textHeight).padding(top = 4.dp), style = style, maxLines = 1, softWrap = false)
    }
}

private enum class DragEnd { DRAGGED, TAPPED, LOST }

// nothing is taken from the page's own scrolling until the finger clearly pulls the handle
private suspend fun AwaitPointerEventScope.dragFrom(down: PointerInputChange, sideways: Boolean, onStart: () -> Unit, onMove: (Offset) -> Unit): DragEnd {
    val slop = 3.dp.toPx()
    var from: Offset? = null
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return if (from != null) DragEnd.DRAGGED else DragEnd.LOST
        if (!change.pressed) return if (from != null) DragEnd.DRAGGED else DragEnd.TAPPED
        val start = from ?: run {
            if (change.isConsumed) return DragEnd.LOST
            val moved = change.position - down.position
            if (!sideways && abs(moved.x) > slop && abs(moved.x) > abs(moved.y)) return DragEnd.LOST
            if (abs(moved.y) <= slop && (!sideways || abs(moved.x) <= slop)) null else change.position.also { from = it; onStart() }
        } ?: continue
        change.consume()
        onMove(change.position - start)
    }
}

@Composable
private fun PointsView(sliders: Edited<SliderSet>, points: Edited<List<ParamBand>>, maths: EqMaths, maxBands: Int, footer: String?, limitHint: String?,
    limitAction: Pair<String, () -> Unit>?, onSliders: () -> Unit) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    val on by remember(points) { derivedStateOf { points.now.map { it.isEnabled } } }
    val current = selected.coerceIn(0, (on.size - 1).coerceAtLeast(0))
    var replaced by rememberSaveable(stateSaver = ReplacedPoints) { mutableStateOf<Replaced<List<ParamBand>>?>(null) }
    val undo by remember(points) { derivedStateOf { replaced?.takeIf { it.after == points.now }?.before } }
    fun add(hz: Float, db: Float) {
        val now = points.now
        if (now.size >= maxBands) return
        selected = now.size
        points.set(now + ParamBand(hz, db, 1f))
    }
    fun remove() {
        val now = points.now
        val next = now.filterIndexed { i, _ -> i != current }
        points.set(next)
        replaced = Replaced(now, next)
        selected = (current - 1).coerceAtLeast(0)
    }
    val addNew = { add(freeFrequency(points.now), 0f) }
    PointsGraph(sliders, points, maths, current, { selected = it }, ::add)
    if (on.isEmpty()) Hint(appString(R.string.eq_points_empty))
    else {
        PointTabs(on, current, on.size < maxBands, { selected = it }, addNew)
        key(current) { PointControls(current, points) { editing = true } }
    }
    PointActions(current, on.isEmpty(), maxBands > 0, addNew, ::remove, undo?.let { before -> { points.set(before); replaced = null } })
    if (on.size >= maxBands) {
        Hint(listOfNotNull(appString(R.string.eq_points_limit, maxBands), limitHint).joinToString(" "))
        limitAction?.let { (label, action) -> TextButton(onClick = action, modifier = Modifier.padding(start = buttonSide()).pointerHoverIcon(PointerIcon.Hand)) { Text(label) } }
    }
    if (on.isNotEmpty()) Hint(appString(R.string.eq_points_hint))
    footer?.let { Hint(it) }
    val also by remember(sliders) { derivedStateOf { sliders.now.gains.any { it != 0f } } }
    if (also) AlsoLine(appString(R.string.eq_sliders_too), appString(R.string.eq_show_sliders), onSliders)
    Spacer(Modifier.height(4.dp))
    if (editing) points.now.getOrNull(current)?.let { band ->
        RackBandDialog(band, appString(R.string.eq_point, whole(current + 1)), onDismiss = { editing = false }) {
            points.set(points.now.put(current, it))
            editing = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PointActions(current: Int, empty: Boolean, canAdd: Boolean, onAdd: () -> Unit, onRemove: () -> Unit, onUndo: (() -> Unit)?) = FlowRow(Modifier.padding(horizontal = buttonSide())) {
    val hand = Modifier.pointerHoverIcon(PointerIcon.Hand)
    if (empty) TextButton(onAdd, hand, enabled = canAdd) { Text(appString(R.string.eq_add_point)) }
    else TextButton(onRemove, hand) { Text(appString(R.string.eq_remove_point, whole(current + 1))) }
    onUndo?.let { TextButton(it, hand) { Text(appString(R.string.text_undo_39fc72)) } }
}

@Composable
private fun PointsGraph(sliders: Edited<SliderSet>, points: Edited<List<ParamBand>>, maths: EqMaths, selected: Int, onSelect: (Int) -> Unit, onAdd: (Float, Float) -> Unit) = LeftToRight {
    val bank = remember(maths.rate, maths.curve) { CurveBank(CURVE_HZ, maths) }
    val total = rememberTotal(bank, sliders, points, maths)
    val peak by remember(total) { derivedStateOf { rangeFor(maxOf(total.value.maxOf { abs(it) }, points.now.maxOfOrNull { if (it.filterType.hasGain) abs(it.gainDb) else 0f } ?: 0f)) } }
    var held by remember { mutableStateOf<Float?>(null) }
    val range = animateFloatAsState(held ?: peak, Motion.state(), label = "eqRange")
    val count by remember(points) { derivedStateOf { points.now.size } }

    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surface.copy(alpha = 1f)
    val style = plotStyle()
    val measurer = rememberTextMeasurer(32)
    val density = LocalDensity.current
    val side = remember(style, density) { measurer.measure(wholeDb(-24f), style).size }
    val numbers = remember(count, style, density, whole(1)) { List(count) { measurer.measure(whole(it + 1), style) } }
    val pick by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val add by rememberUpdatedState(onAdd)
    val latestSide by rememberUpdatedState(side)
    val label = appString(R.string.eq_graph)

    fun plot(width: Float, height: Float) = with(density) { Plot(width, height, latestSide.width + 6.dp.toPx(), PlotPad.toPx(), latestSide.height + 6.dp.toPx(), range.value) }
    // a filter without a gain sits on its own curve
    fun dots(plot: Plot): List<Offset?> = points.now.mapIndexed { i, band ->
        if (band.filterType == FilterType.CUSTOM_BIQUAD) null
        else Offset(plot.x(band.freqHz), plot.y(if (band.filterType.hasGain) band.gainDb else bank.point(i, band).at(band.freqHz)))
    }
    Canvas(Modifier.fillMaxWidth().padding(start = 6.dp, end = settingsSide(), top = 4.dp).height(240.dp).semantics { contentDescription = label }.pointerInput(points, bank, density) {
        var tapped = 0L
        var spot = Offset.Zero
        val reach = 24.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val plot = plot(size.width.toFloat(), size.height.toFloat())
            val dots = dots(plot)
            fun away(i: Int) = dots[i]?.let { (it - down.position).getDistance() } ?: Float.MAX_VALUE
            // the picked point wins, so one under another can still be moved
            val target = pick.takeIf { it in dots.indices && away(it) <= reach } ?: dots.indices.minByOrNull(::away)?.takeIf { away(it) <= reach }
            if (target == null) {
                val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                if (up.uptimeMillis - tapped <= viewConfiguration.doubleTapTimeoutMillis && (up.position - spot).getDistance() <= reach) {
                    tapped = 0L
                    add(roundHz(plot.hz(up.position.x)), roundTenth(plot.db(up.position.y).coerceIn(-15f, 15f)))
                } else {
                    tapped = up.uptimeMillis
                    spot = up.position
                    dots.indices.filter { dots[it] != null }.minByOrNull { abs(dots[it]!!.x - up.position.x) }?.let { select(it) }
                }
                return@awaitEachGesture
            }
            val start = points.now[target]
            val from = dots[target]!!
            try {
                val end = dragFrom(down, sideways = true, onStart = { select(target); held = range.value }) { by ->
                    points.drag(points.now.put(target, start.copy(freqHz = roundHz(plot.hz(from.x + by.x)),
                        gainDb = if (start.filterType.hasGain) roundTenth(plot.db(from.y + by.y)) else start.gainDb)))
                }
                if (end == DragEnd.DRAGGED) points.done() else if (end == DragEnd.TAPPED) select(target)
            } finally { held = null }
        }
    }) {
        val plot = plot(size.width, size.height)
        for (step in -2..2) {
            val db = range.value * step / 2
            val y = plot.y(db)
            drawLine(muted.copy(alpha = if (step == 0) .4f else .14f), Offset(plot.left, y), Offset(size.width, y), 1.dp.toPx())
            val text = measurer.measure(wholeDb(db), style)
            drawText(text, topLeft = Offset(plot.left - 6.dp.toPx() - text.size.width, y - text.size.height / 2f))
        }
        val names = GRID_HZ.map { measurer.measure(shortHz(it), style) }
        val every = ceil((names.maxOf { it.size.width } + 4.dp.toPx()) / (plot.x(GRID_HZ[1]) - plot.x(GRID_HZ[0]))).toInt()
        GRID_HZ.forEachIndexed { i, hz ->
            val x = plot.x(hz)
            drawLine(muted.copy(alpha = .1f), Offset(x, plot.top), Offset(x, plot.top + plot.h), 1.dp.toPx())
            if (i % every == 0) drawText(names[i], topLeft = Offset((x - names[i].size.width / 2f).coerceAtMost(size.width - names[i].size.width), size.height - names[i].size.height))
        }
        val bands = points.now
        val curves = bands.mapIndexed(bank::point)
        curves.forEachIndexed { i, c -> if (i != pick && bands[i].isEnabled) drawPath(plot.line(c), muted.copy(alpha = .35f), style = Stroke(1.dp.toPx())) }
        curves.getOrNull(pick)?.let { c ->
            drawPath(plot.area(c), accent.copy(alpha = .12f))
            drawPath(plot.line(c), accent.copy(alpha = .55f), style = Stroke(1.5.dp.toPx()))
        }
        drawPath(plot.line(total.value), accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        val dots = dots(plot)
        dots.indices.sortedBy { it == pick }.forEach { i ->
            val center = dots[i] ?: return@forEach
            val radius = (if (i == pick) 9 else 6).dp.toPx()
            val alpha = if (bands[i].isEnabled) 1f else .45f
            drawCircle(surface, radius, center)
            if (i == pick) drawCircle(accent.copy(alpha = alpha), radius, center)
            drawCircle(accent.copy(alpha = alpha), radius, center, style = Stroke(2.dp.toPx()))
        }
        val area = Rect(plot.left, 0f, size.width, plot.top + plot.h)
        placeNumbers(dots, numbers.map { Size(it.size.width.toFloat(), it.size.height.toFloat()) }, pick, 11.dp.toPx(), area).forEachIndexed { i, at ->
            if (at != null) drawText(numbers[i], if (i == pick) ink else muted, at)
        }
    }
}

private val SIDES = listOf(0f to -1f, 0f to 1f, 1f to 0f, -1f to 0f, 1f to -1f, -1f to -1f, 1f to 1f, -1f to 1f)

// numbers beside their dots without overlap; the picked one goes first, no room means none
internal fun placeNumbers(dots: List<Offset?>, sizes: List<Size>, picked: Int, reach: Float, area: Rect): List<Offset?> {
    val taken = ArrayList<Rect>()
    val spots = arrayOfNulls<Offset>(dots.size)
    for (i in dots.indices.sortedByDescending { it == picked }) {
        val dot = dots[i] ?: continue
        val size = sizes.getOrNull(i) ?: continue
        // away from the 0 line, where the curves are
        val out = if (dot.y > area.center.y) -1 else 1
        val free = SIDES.map { (x, y) -> Rect(Offset(dot.x + x * (reach + size.width / 2) - size.width / 2, dot.y + y * out * (reach + size.height / 2) - size.height / 2), size) }
            .filter { spot -> spot.left >= area.left && spot.top >= area.top && spot.right <= area.right && spot.bottom <= area.bottom && taken.none { it.inflate(reach / 3).overlaps(spot) } }
        val spot = free.firstOrNull { spot -> dots.none { it != null && spot.inflate(reach / 2).contains(it) } } ?: free.firstOrNull() ?: continue
        taken += spot
        spots[i] = spot.topLeft
    }
    return spots.asList()
}

@Composable
private fun PointTabs(on: List<Boolean>, current: Int, canAdd: Boolean, onSelect: (Int) -> Unit, onAdd: () -> Unit) {
    val scroll = rememberLazyListState()
    LaunchedEffect(current, on.size) { scroll.reveal(current) }
    Row(Modifier.fillMaxWidth().padding(start = (settingsSide() - 16.dp).coerceAtLeast(0.dp), end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f, fill = false).wheelScrollsHorizontally(scroll), scroll) {
            itemsIndexed(on) { i, enabled -> PointTab(i + 1, i == current, enabled) { onSelect(i) } }
        }
        StepButton(Icons.Filled.Add, appString(R.string.eq_add_point), canAdd, onAdd)
    }
}

@Composable
private fun PointTab(number: Int, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val ink by animateColorAsState((if (active) accent else MaterialTheme.colorScheme.onSurface).copy(alpha = if (enabled) 1f else .5f), Motion.state(), label = "bandTabInk")
    val line by animateColorAsState(if (active) accent else accent.copy(alpha = 0f), Motion.state(), label = "bandTabLine")
    val name = appString(R.string.eq_point, whole(number))
    val off = appString(R.string.text_off_e3de5a)
    Column(Modifier.paperClip(RoundedCornerShape(themedCorner(8.dp))).pointerHoverIcon(PointerIcon.Hand).selectable(active, role = Role.Tab, onClick = onClick)
        .semantics { contentDescription = name; if (!enabled) stateDescription = off }.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(whole(number), style = MaterialTheme.typography.titleMedium, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, color = ink)
        Box(Modifier.padding(top = 4.dp).size(width = 16.dp, height = 2.dp).background(line, RoundedCornerShape(themedCorner(1.dp))))
    }
}

@Composable
private fun PointControls(index: Int, points: Edited<List<ParamBand>>, onEditCustom: () -> Unit) {
    val held by remember(points, index) { derivedStateOf { points.now.getOrNull(index) } }
    val band = held ?: return
    val type = band.filterType
    fun drag(next: ParamBand) = points.drag(points.now.put(index, next))
    fun set(next: ParamBand) = points.set(points.now.put(index, next))
    val name = appString(R.string.eq_point, whole(index + 1))
    BesideOrUnder({ Text(name, style = MaterialTheme.typography.titleMedium) }) {
        Box(Modifier.heightIn(min = 56.dp), Alignment.Center) {
            Switch(band.isEnabled, { set(band.copy(enabled = it)) }, Modifier.pointerHoverIcon(PointerIcon.Hand).semantics { contentDescription = name })
        }
    }
    MenuRow(appString(R.string.eq_filter_type), type.label, FilterType.entries.map { it.label }, type.ordinal) { FilterType.entries[it].let { next -> if (next != type) set(retype(band, next)) } }
    if (type == FilterType.CUSTOM_BIQUAD) {
        TextButton(onEditCustom, Modifier.padding(start = buttonSide()).pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.eq_edit_point, whole(index + 1))) }
        return
    }
    ValueSlider(appString(R.string.eq_frequency), band.freqHz, 10f..24_000f, MIN_HZ..MAX_HZ, log = true, shown = appString(R.string.text_hz_648ee5, plainHz(band.freqHz)), plain = ::plainHz,
        step = { v, d -> v * 2f.pow(d / 12f) }, round = ::roundHz, onDrag = { drag(band.copy(freqHz = it)) }, onDone = points::done) { set(band.copy(freqHz = it)) }
    if (type.hasGain) ValueSlider(appString(if (type == FilterType.TILT) R.string.eq_tilt else R.string.text_gain_96dd91), band.gainDb, -30f..30f, -24f..24f, log = false,
        shown = appString(R.string.concert_loudness_value, signed(band.gainDb)), plain = ::signed, step = { v, d -> v + d * .5f }, round = ::roundTenth,
        onDrag = { drag(band.copy(gainDb = it)) }, onDone = points::done) { set(band.copy(gainDb = it)) }
    if (type.hasQ) ValueSlider("Q", band.q, .1f..100f, .1f..20f, log = true, shown = plainQ(band.q), plain = ::plainQ,
        step = { v, d -> v * 1.1f.pow(d) }, round = { (it * 100).roundToInt() / 100f }, onDrag = { drag(band.copy(q = it)) }, onDone = points::done) { set(band.copy(q = it)) }
    if (type.orders.size > 1) MenuRow(appString(R.string.text_slope_638d02), appString(R.string.text_db_oct_29dc5a, band.filterOrder * 6),
        type.orders.map { appString(R.string.text_db_oct_29dc5a, it * 6) }, type.orders.indexOf(band.filterOrder)) { set(band.copy(order = type.orders[it])) }
}

@Composable
private fun MenuRow(name: String, value: String, options: List<String>, picked: Int, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    BesideOrUnder({ RowName(name) }) {
        Box(Modifier.padding(vertical = 4.dp)) {
            Row(Modifier.valueBox().clickable(role = Role.DropdownList, onClickLabel = name) { open = true }.heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(value, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(open, { open = false }) { options.forEachIndexed { i, option -> MenuChoice(option, i == picked) { open = false; onPick(i) } } }
        }
    }
}

// the soft ground that says a value can be tapped
@Composable
private fun Modifier.valueBox(): Modifier = paperClip(RoundedCornerShape(themedCorner(10.dp))).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .07f)).pointerHoverIcon(PointerIcon.Hand)

@Composable
internal fun ValueSlider(name: String, value: Float, allowed: ClosedFloatingPointRange<Float>, range: ClosedFloatingPointRange<Float>, log: Boolean, shown: String, plain: (Float) -> String,
    step: (Float, Int) -> Float, round: (Float) -> Float, beside: @Composable () -> Unit = {}, onDrag: (Float) -> Unit, onDone: () -> Unit, onSet: (Float) -> Unit) {
    val part = value.coerceIn(range).let { if (log) ln(it / range.start) / ln(range.endInclusive / range.start) else (it - range.start) / (range.endInclusive - range.start) }
    fun valueAt(p: Float) = if (log) range.start * (range.endInclusive / range.start).pow(p) else range.start + p * (range.endInclusive - range.start)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        BesideOrUnder({ RowName(name) }) { Row(verticalAlignment = Alignment.CenterVertically) { beside(); TypedValue(name, value, allowed, shown, plain) { onSet(round(it)) } } }
        Row(Modifier.fillMaxWidth().padding(horizontal = buttonSide()), verticalAlignment = Alignment.CenterVertically) {
            StepButton(Icons.Filled.Remove, appString(R.string.eq_decrease, name), value > allowed.start) { onSet(round(step(value, -1)).coerceIn(allowed)) }
            Slider(part, { onDrag(round(valueAt(it))) }, Modifier.weight(1f).semantics { contentDescription = name; stateDescription = shown }, onValueChangeFinished = onDone)
            StepButton(Icons.Filled.Add, appString(R.string.eq_increase, name), value < allowed.endInclusive) { onSet(round(step(value, 1)).coerceIn(allowed)) }
        }
    }
}

// the value itself until it is tapped, then a field for it that applies every number it can use
@Composable
private fun TypedValue(name: String, value: Float, allowed: ClosedFloatingPointRange<Float>, shown: String, plain: (Float) -> String, onSet: (Float) -> Unit) {
    var typed by remember { mutableStateOf<TextFieldValue?>(null) }
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface, fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
    val field = typed
    if (field == null) {
        Box(Modifier.valueBox().clickable(role = Role.Button, onClickLabel = appString(R.string.audio_type_value, name)) { plain(value).let { typed = TextFieldValue(it, TextRange(0, it.length)) } }
            .sizeIn(minWidth = 64.dp, minHeight = 48.dp).padding(horizontal = 12.dp), Alignment.Center) { Text(shown, style = style, maxLines = 1) }
        return
    }
    fun parse(input: String) = parseDecimal(input.removePrefix("+"))?.toFloat()?.takeIf { it in allowed }
    fun type(next: TextFieldValue) { val same = next.text == typed?.text; typed = next; if (!same) parse(next.text)?.let(onSet) }
    val valid = parse(field.text) != null
    val line = if (valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // number keyboards often have no minus. the press leaves the focus in the field
        if (allowed.start < 0f) IconButton({ field.text.let { if (it.startsWith("−") || it.startsWith("-")) it.drop(1) else "−" + it.removePrefix("+") }.let { type(TextFieldValue(it, TextRange(it.length))) } },
            Modifier.focusProperties { canFocus = false }.pointerHoverIcon(PointerIcon.Hand)) { Icon(Icons.Filled.Exposure, appString(R.string.text_switch_gain_between_boost_and_cut_ec1830)) }
        BasicTextField(field, ::type, Modifier.valueBox().drawBehind { drawRect(line, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
            .width(112.dp).heightIn(min = 48.dp).focusRequester(focus).semantics { contentDescription = name }
            .onFocusChanged { if (focused && !it.isFocused) typed = null; focused = it.isFocused },
            textStyle = style.copy(textAlign = TextAlign.Center, color = if (valid) style.color else MaterialTheme.colorScheme.error), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (valid) typed = null }), cursorBrush = SolidColor(line),
            decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp), Alignment.Center) { inner() } })
    }
}

@Composable
private fun Hint(text: String) = Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 6.dp),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

// what everything adds up to. a long filter takes a moment to work out, until then the sum of its bands stands in
@Composable
private fun rememberTotal(bank: CurveBank, sliders: Edited<SliderSet>, points: Edited<List<ParamBand>>, maths: EqMaths): State<FloatArray> {
    val sum = remember(bank) { derivedStateOf { sliders.now.let { bank.total(DspCoeffBuilder.graphicLayout(it.layout, it.gains), it.gains, points.now) } } }
    val exact = remember(bank, maths.phase) { mutableStateOf<Pair<FloatArray, FloatArray>?>(null) }
    LaunchedEffect(exact) {
        if (maths.phase == RackEqPhase.MINIMUM) return@LaunchedEffect
        snapshotFlow { Triple(sum.value, sliders.now, points.now) }.collectLatest { (rough, set, bands) ->
            delay(60)
            val audio = AudioPrefs(dspGraphicLayout = set.layout, dspGraphicBands = set.gains, dspParametric = bands, dspEqCurve = maths.curve)
            withContext(Dispatchers.Default) { runCatching { EqResponseCalculator.phasedMagnitude(audio, maths.phase, maths.rate, bank.hz) }.getOrNull() }
                ?.let { db -> exact.value = rough to FloatArray(db.size) { db[it].toFloat() } }
        }
    }
    return remember(sum, exact) { derivedStateOf { exact.value?.takeIf { it.first === sum.value }?.second ?: sum.value } }
}

// the response of every slider and point over the same frequencies; only one that changed is worked out again
private class CurveBank(hz: DoubleArray, private val maths: EqMaths) {
    // past half the rate there is no sound, and the maths would mirror what is below
    val hz = DoubleArray(hz.size) { hz[it].coerceAtMost(maths.rate * .499) }
    private val w = DoubleArray(hz.size) { 2.0 * PI * this.hz[it] / maths.rate }
    private val cos1 = DoubleArray(w.size) { cos(w[it]) }
    private val cos2 = DoubleArray(w.size) { cos(2.0 * w[it]) }
    private val sin1 = DoubleArray(w.size) { sin(w[it]) }
    private val sin2 = DoubleArray(w.size) { sin(2.0 * w[it]) }
    private val known = HashMap<Int, Pair<DspBand, FloatArray>>()

    fun point(index: Int, band: ParamBand): FloatArray = curve(-1 - index, DspBand.from(band))

    fun total(layout: GraphicLayout, gains: List<Float>, points: List<ParamBand>): FloatArray {
        val sum = FloatArray(w.size)
        fun add(curve: FloatArray) { for (i in sum.indices) sum[i] += curve[i] }
        gains.forEachIndexed { i, g -> if (g != 0f && i < layout.freqs.size) add(curve(i, DspBand(layout.freqs[i], g, layout.q))) }
        points.forEachIndexed { i, band -> if (band.isEnabled) add(point(i, band)) }
        return sum
    }

    private fun curve(slot: Int, band: DspBand): FloatArray {
        known[slot]?.let { (old, curve) -> if (old == band) return curve }
        return response(band).also { known[slot] = band to it }
    }

    private fun response(band: DspBand): FloatArray {
        val sections = if (band.enabled) runCatching { PrecisionDspCoeffBuilder.cascade(band, maths.rate, maths.curve) }.getOrNull().orEmpty() else emptyList()
        return FloatArray(w.size) { i ->
            sections.sumOf { c ->
                val nr = c.b0 + c.b1 * cos1[i] + c.b2 * cos2[i]; val ni = -(c.b1 * sin1[i] + c.b2 * sin2[i])
                val dr = 1.0 + c.a1 * cos1[i] + c.a2 * cos2[i]; val di = -(c.a1 * sin1[i] + c.a2 * sin2[i])
                val den = dr * dr + di * di
                if (den > 0.0) 10.0 * log10((nr * nr + ni * ni).coerceAtLeast(1e-30) / den) else 0.0
            }.toFloat()
        }
    }
}

// slider frequencies at column centers, log steps between them
internal fun sliderHz(freqs: FloatArray): DoubleArray = DoubleArray(freqs.size * PER_SLIDER + 1) { i ->
    val at = i / PER_SLIDER.toDouble() - .5
    val low = at.toInt().coerceIn(0, freqs.size - 2)
    freqs[low] * (freqs[low + 1] / freqs[low]).toDouble().pow(at - low)
}

private fun FloatArray.at(hz: Float): Float = this[(ln(hz.coerceIn(MIN_HZ, MAX_HZ) / MIN_HZ) / LOG_SPAN * (size - 1)).roundToInt().coerceIn(0, size - 1)]

private fun List<ParamBand>.put(index: Int, band: ParamBand) = mapIndexed { i, old -> if (i == index) band else old }

// keep the curve when the slider count changes by reading the old curve at the new frequencies
private fun resample(from: GraphicLayout, gains: List<Float>, to: GraphicLayout): List<Float> = to.freqs.map { hz ->
    val f = from.freqs
    val value = when {
        hz <= f.first() -> gains.first()
        hz >= f.last() -> gains.last()
        else -> {
            val i = f.indexOfLast { it <= hz }
            gains[i] + (gains[i + 1] - gains[i]) * ln(hz / f[i]) / ln(f[i + 1] / f[i])
        }
    }
    roundTenth(value)
}

private fun freeFrequency(bands: List<ParamBand>): Float {
    if (bands.isEmpty()) return 1_000f
    val points = (listOf(MIN_HZ, MAX_HZ) + bands.map { it.freqHz.coerceIn(MIN_HZ, MAX_HZ) }).map { ln(it) }.sorted()
    val (low, high) = points.zipWithNext().maxBy { (a, b) -> b - a }
    return roundHz(exp((low + high) / 2))
}

private fun retype(band: ParamBand, type: FilterType) = ParamBand(
    freqHz = band.freqHz,
    gainDb = if (type.hasGain) band.gainDb else 0f,
    q = if (!type.hasQ) .70710677f else if (band.filterType.hasQ) band.q else 1f,
    type = type.code, filterId = type.id, enabled = band.isEnabled, order = type.orders.first(),
    coefficients = if (type == FilterType.CUSTOM_BIQUAD) band.coefficients ?: listOf(1.0, 0.0, 0.0, 0.0, 0.0) else null,
)

// digits of the language in use, like every other value here
private fun whole(n: Int): String = "%d".format(n)
private fun roundTenth(v: Float) = (v * 10).roundToInt() / 10f
private fun roundHz(v: Float) = if (v < 1_000f) roundTenth(v) else v.roundToInt().toFloat()
private fun plainHz(v: Float): String = when (v) {
    v.roundToInt().toFloat() -> whole(v.roundToInt())
    roundTenth(v) -> "%.1f".format(v)
    else -> "%.2f".format(v)
}
private fun plainQ(v: Float): String = "%.2f".format(v)
private fun sign(v: Float) = if (v < 0f) "−" else "+"
private fun signed(v: Float): String = if (roundTenth(v) == 0f) whole(0) else sign(v) + "%.1f".format(abs(v))
private fun wholeDb(v: Float): String = if (v.roundToInt() == 0) whole(0) else sign(v) + whole(abs(v.roundToInt()))
private fun shortHz(hz: Float): String = if (hz >= 1_000f) {
    val k = hz / 1_000f
    (if (k == k.roundToInt().toFloat()) whole(k.roundToInt()) else "%.1f".format(k)) + "K"
} else whole(hz.roundToInt())
