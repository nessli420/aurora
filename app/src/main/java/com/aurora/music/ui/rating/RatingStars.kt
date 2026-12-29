package com.aurora.music.ui.rating

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.likePop
import kotlin.math.abs
import kotlin.math.roundToInt

private const val STARS = 5
private val Digits = listOf(Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4, Key.NumPad5)

@Composable
internal fun starsSaid(stars: Int): String = if (stars == 0) appString(R.string.rating_none) else appString(R.string.rating_stars, stars)

// tap or slide to rate; a star has 60 dp, and less where five don't fit
@Composable
fun RatingStars(stars: Int, onRate: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    var held by remember { mutableStateOf<Int?>(null) }
    var pointed by remember { mutableIntStateOf(0) }
    var touched by remember { mutableStateOf(false) }
    // the star let go of stays until the rating itself has changed
    LaunchedEffect(stars) { if (!touched) held = null }
    val rate by rememberUpdatedState { value: Int -> if (value != stars) onRate(value) else held = null }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = LocalHapticFeedback.current
    val name = appString(R.string.rating_yours)
    val said = starsSaid(stars)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // the arrows move it like any other slider
    val arrows = Modifier.onKeyEvent { event ->
        val to = when (event.key) { Key.DirectionRight -> stars + if (rtl) -1 else 1; Key.DirectionLeft -> stars - if (rtl) -1 else 1; Key.MoveHome -> 0; Key.MoveEnd -> STARS; else -> return@onKeyEvent false }
        if (event.isShortcut || event.isShiftPressed) return@onKeyEvent false
        if (event.type == KeyEventType.KeyDown) rate(to.coerceIn(0, STARS))
        true
    }
    val touch = if (!enabled) Modifier else arrows.focusable(interactionSource = interaction).pointerHoverIcon(PointerIcon.Hand).pointerInput(rtl) {
        fun starAt(x: Float) = ((if (rtl) size.width - x else x) / size.width * STARS).toInt().coerceIn(0, STARS - 1) + 1
        fun hold(x: Float) { val at = starAt(x); if (at != held) { held = at; haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) } }
        awaitEachGesture {
            val down = awaitFirstDown()
            touched = true
            hold(down.position.x)
            var sliding = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (change == null || change.isConsumed) { held = null; break }
                    if (!change.pressed) { change.consume(); held?.let(rate); break }
                    val moved = change.position - down.position
                    if (abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y)) sliding = true
                    if (sliding) { change.consume(); hold(change.position.x) }
                    // up and down belongs to the sheet
                    else if (change.position.y !in 0f..size.height.toFloat() || awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) { held = null; break }
                }
            } finally {
                touched = false
            }
        }
    }.pointerInput(rtl) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                val mouse = event.changes.first()
                pointed = if (event.type == PointerEventType.Exit || mouse.type != PointerType.Mouse) 0 else ((if (rtl) size.width - mouse.position.x else mouse.position.x) / size.width * STARS).toInt() + 1
            }
        }
    }
    val mark = if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, MaterialTheme.shapes.medium) else Modifier
    Row(modifier.widthIn(max = 60.dp * STARS).fillMaxWidth().then(mark).then(touch).clearAndSetSemantics {
        contentDescription = name
        stateDescription = said
        progressBarRangeInfo = ProgressBarRangeInfo(stars.toFloat(), 0f..STARS.toFloat(), STARS - 1)
        if (enabled) setProgress { onRate(it.roundToInt().coerceIn(0, STARS)); true } else disabled()
    }) {
        val shown = held ?: stars
        repeat(STARS) { i -> Box(Modifier.weight(1f).height(60.dp), Alignment.Center) { Star(i < shown, i < pointed) } }
    }
}

@Composable
private fun Star(on: Boolean, pointed: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fill by animateFloatAsState(if (on) 1f else 0f, Motion.state(), label = "star")
    val near by animateFloatAsState(if (pointed) 1f else 0f, Motion.state(), label = "starPointed")
    Box(Modifier.size(40.dp).likePop(on, Unit).graphicsLayer { scaleX = 1f + near * 0.08f; scaleY = scaleX }) {
        Icon(Icons.Filled.StarBorder, null, Modifier.size(40.dp).alpha(1f - fill), tint = lerp(colors.onSurfaceVariant.copy(alpha = 0.75f), colors.primary, near))
        Icon(Icons.Filled.Star, null, Modifier.size(40.dp).alpha(fill), tint = colors.primary)
    }
}

private val KeyEvent.isShortcut get() = isCtrlPressed || isAltPressed || isMetaPressed

// 1 to 5 rate and 0 takes it back, from anywhere inside
internal fun Modifier.ratingKeys(onRate: (Int) -> Unit): Modifier = onKeyEvent { event ->
    val stars = (event.utf16CodePoint - '0'.code).takeIf { it in 0..STARS } ?: Digits.indexOf(event.key)
    if (stars < 0 || event.isShortcut) return@onKeyEvent false
    if (event.type == KeyEventType.KeyDown) onRate(stars)
    true
}
