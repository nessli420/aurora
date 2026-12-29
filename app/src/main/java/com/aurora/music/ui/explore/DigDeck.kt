package com.aurora.music.ui.explore

import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.themedCorner
import com.aurora.music.ui.theme.look
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.aurora.music.R
import com.aurora.music.data.PreviewState
import com.aurora.music.explore.DigCard
import com.aurora.music.explore.DigDial
import com.aurora.music.explore.DigDials
import com.aurora.music.explore.DigEnd
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigScale
import com.aurora.music.explore.DigState
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.pressClickable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

private val CardWidth = 440.dp
private val Shape = RoundedCornerShape(24.dp)

// a flick shorter than this lands on the next song before its preview starts
private const val SETTLE_MS = 250L
private const val THROW_MS = 220
private const val TILT = 7f

// a card on its way off the table
private class Thrown(val card: DigCard, val liked: Boolean, val from: Float)

// one song at a time, played in short and thrown to one side or the other
@Composable
internal fun DigDeck(state: DigState, model: DigModel, host: ExploreHost, modifier: Modifier = Modifier) {
    val card = state.card
    LifecycleStartEffect(host.previews) {
        host.previews.staying = true
        onStopOrDispose { host.previews.staying = false; host.previews.stop() }
    }
    LaunchedEffect(card?.key) {
        if (card == null) return@LaunchedEffect host.previews.stop()
        delay(SETTLE_MS)
        host.previews.play(card.song)
    }
    val thrown = remember { mutableStateListOf<Thrown>() }
    // where the card under the finger is now, for a throw from the buttons
    val table = remember { TablePlace() }
    var returned by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val answer = { liked: Boolean ->
        state.card?.let { thrown += Thrown(it, liked, table.x); returned = null; model.answer(liked) }
        Unit
    }
    val undo = {
        state.answers.lastOrNull()?.let { returned = it.card.key to it.liked; model.undo() }
        Unit
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val keys = Modifier.focusRequester(focus).onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val command = event.isCtrlPressed || event.isMetaPressed
        when {
            !command && event.key == Key.DirectionRight -> { answer(true); true }
            !command && event.key == Key.DirectionLeft -> { answer(false); true }
            command && event.key == Key.Z -> { undo(); true }
            else -> false
        }
    }.focusable()

    BoxWithConstraints(modifier.then(keys), contentAlignment = Alignment.TopCenter) {
        val big = bigText()
        val high = maxHeight
        Column(Modifier.widthIn(max = CardWidth).fillMaxWidth().then(if (big) Modifier.verticalScroll(rememberScrollState()) else Modifier.heightIn(max = high)), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(if (big) Modifier.fillMaxWidth() else Modifier.weight(1f, fill = false).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                when {
                    card != null -> Table(state, card, host, thrown, table, returned?.takeIf { it.first == card.key }?.second, answer, undo)
                    state.end != null -> Ended(state, model)
                    else -> Looking(state)
                }
                thrown.forEach { gone -> key(gone) { Leaving(gone, state.dials, host) { thrown -= gone } } }
            }
            Spacer(Modifier.height(16.dp))
            Answers(state, host, answer, undo)
        }
    }
}

private class TablePlace { var x = 0f }

// as wide as there is, and no higher than the room above the text
private fun Modifier.squareOrLess() = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val placeable = measurable.measure(Constraints.fixed(width, min(width, constraints.maxHeight)))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

@Composable
private fun Table(state: DigState, card: DigCard, host: ExploreHost, thrown: List<Thrown>, table: TablePlace, returned: Boolean?, onAnswer: (Boolean) -> Unit, onUndo: () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        val width = constraints.maxWidth.toFloat()
        val (most, fling) = with(LocalDensity.current) { 140.dp.toPx() to 1_000.dp.toPx() }
        val reach = min(width * 0.28f, most)
        val drag = remember(card.key) { Animatable(if (returned == null) 0f else if (returned) width * 1.2f else -width * 1.2f) }
        // comes up from behind the one that left
        val rise = remember(card.key) { Animatable(if (returned != null) 1f else 0f) }
        LaunchedEffect(card.key) {
            table.x = 0f
            launch { rise.animateTo(1f, Motion.enter()) }
            if (drag.value != 0f) drag.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
        }
        val over by remember(card.key, reach) { derivedStateOf { if (abs(drag.value) < reach) 0 else if (drag.value > 0) 1 else -1 } }
        LaunchedEffect(card.key, over) { if (over != 0) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate) }
        val left by remember(card.key) { derivedStateOf { drag.value < 0f } }

        // the song that waits is the one this side leads to
        val next = if (left) state.ifDisliked else state.ifLiked
        Box(Modifier.matchParentSize().graphicsLayer {
            val near = (abs(drag.value) / width).coerceIn(0f, 1f)
            val scale = 0.94f + 0.06f * near
            scaleX = scale; scaleY = scale
            transformOrigin = TransformOrigin(0.5f, 1f)
            translationY = 10.dp.toPx() * (1 - near)
        }) {
            if (next != null) key(next.key) { CardFace(next, state.dials, null, Modifier.fillMaxSize().clearAndSetSemantics { }, veil = 0.35f) }
            else Box(Modifier.fillMaxSize().paperClip(Shape).background(MaterialTheme.colorScheme.background).auroraPanel(paperSquare(Shape)))
        }

        val like = appString(R.string.text_like_c7e02c)
        val dislike = appString(R.string.dig_dislike)
        val back = appString(R.string.text_undo_39fc72)
        val drags = rememberDraggableState { delta -> scope.launch { drag.snapTo(drag.value + delta); table.x = drag.value } }
        CardFace(card, state.dials, host, Modifier.graphicsLayer {
            translationX = drag.value
            rotationZ = drag.value / width * TILT
            transformOrigin = TransformOrigin(0.5f, 1f)
            val scale = 0.94f + 0.06f * rise.value
            scaleX = scale; scaleY = scale
        }.draggable(drags, Orientation.Horizontal, onDragStopped = { velocity ->
            val flung = abs(velocity) > fling && velocity * drag.value > 0
            if (abs(drag.value) >= reach || flung) { table.x = drag.value; onAnswer(drag.value > 0) }
            else { drag.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)); table.x = 0f }
        }).semantics {
            liveRegion = LiveRegionMode.Polite
            customActions = listOfNotNull(CustomAccessibilityAction(like) { onAnswer(true); true }, CustomAccessibilityAction(dislike) { onAnswer(false); true },
                CustomAccessibilityAction(back) { onUndo(); true }.takeIf { state.answers.isNotEmpty() })
        }, stamp = { (drag.value / reach).coerceIn(-1f, 1f) })
    }
}

@Composable
private fun Leaving(gone: Thrown, dials: DigDials, host: ExploreHost, onGone: () -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 10.dp).clearAndSetSemantics { }) {
    val width = constraints.maxWidth.toFloat()
    val x = remember { Animatable(gone.from) }
    LaunchedEffect(gone) {
        x.animateTo(if (gone.liked) width * 1.3f else -width * 1.3f, tween(THROW_MS, easing = Motion.EaseIn))
        onGone()
    }
    CardFace(gone.card, dials, null, Modifier.graphicsLayer {
        translationX = x.value
        rotationZ = x.value / width * TILT
        transformOrigin = TransformOrigin(0.5f, 1f)
        alpha = 1f - ((abs(x.value) / width - 0.7f) / 0.6f).coerceIn(0f, 1f)
    }, stamp = { if (gone.liked) 1f else -1f })
}

// [host] plays its preview when it is the one on the table; [stamp] runs from -1, thrown away, to 1, kept
@Composable
private fun CardFace(card: DigCard, dials: DigDials, host: ExploreHost?, modifier: Modifier, veil: Float = 0f, stamp: () -> Float = { 0f }) {
    val colors = MaterialTheme.colorScheme
    val big = bigText()
    // a panel can be see-through, and there is another card behind this one
    Column(modifier.paperClip(Shape).background(colors.background).auroraPanel(paperSquare(Shape))) {
        Box(if (big) Modifier.fillMaxWidth().aspectRatio(1.3f) else Modifier.weight(1f, fill = false).squareOrLess()) {
            Artwork(card.song.artworkUrl, card.song.accent, Modifier.fillMaxSize(), corner = 0.dp)
            if (veil > 0f) Box(Modifier.fillMaxSize().background(colors.surface.copy(alpha = veil)))
            if (host != null) PreviewLine(host, card, Modifier.align(Alignment.BottomCenter))
            Stamp(Icons.Filled.Favorite, colors.primary, colors.onPrimary, { stamp() }, Modifier.align(Alignment.TopStart).padding(16.dp))
            Stamp(Icons.Filled.Close, colors.surface, colors.onSurface, { -stamp() }, Modifier.align(Alignment.TopEnd).padding(16.dp))
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
            Text(card.song.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(card.song.artist, card.source).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val near = card.near
            if (near != null) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Link(Modifier.padding(end = 8.dp))
                Text(if (card.steps <= 1) appString(R.string.explore_next_to_one, near.title) else near.title + " · " + appPlural(R.plurals.dig_steps, card.steps),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Readout(card, dials, Modifier.padding(top = 12.dp))
        }
    }
}

@Composable
private fun Stamp(icon: ImageVector, fill: Color, ink: Color, amount: () -> Float, modifier: Modifier) =
    Box(modifier.graphicsLayer {
        val shown = amount().coerceIn(0f, 1f)
        alpha = shown
        val scale = 0.7f + 0.3f * shown
        scaleX = scale; scaleY = scale
    }.size(56.dp).paperClip(CircleShape).background(fill), contentAlignment = Alignment.Center) { Icon(icon, null, tint = ink, modifier = Modifier.size(28.dp)) }

// how far the preview is, along the foot of the cover
@Composable
private fun PreviewLine(host: ExploreHost, card: DigCard, modifier: Modifier) {
    val preview by host.previews.state.collectAsState()
    val mine = preview.takeIf { it.song?.id == card.song.id }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(mine?.startedAt) { progress.follow(mine) }
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.fillMaxWidth().height(4.dp).drawBehind {
        if (progress.value <= 0f) return@drawBehind
        drawRect(Color.Black.copy(alpha = 0.35f))
        drawRect(color, size = Size(size.width * progress.value, size.height))
    })
}

private suspend fun Animatable<Float, *>.follow(preview: PreviewState?) {
    val from = preview?.startedAt?.takeIf { it > 0 }
    if (from == null) { snapTo(0f); return }
    val left = preview.lengthMs - (System.nanoTime() - from) / 1_000_000
    snapTo((1f - left.toFloat() / preview.lengthMs).coerceIn(0f, 1f))
    animateTo(1f, tween(left.toInt().coerceAtLeast(0), easing = LinearEasing))
}

// where the song stands on every dial, with a tick for what was asked
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Readout(card: DigCard, dials: DigDials, modifier: Modifier) {
    val traits = card.traits
    FlowRow(modifier.heightIn(min = 46.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DigDial.entries.forEach { dial ->
            val value = traits[dial] ?: return@forEach
            val said = when (dial) {
                DigDial.POPULARITY -> traits.plays?.let(DigScale::plays) ?: "$value"
                DigDial.TEMPO -> traits.bpm?.toString() ?: "$value"
                else -> "$value"
            }
            Trait(if (dial == DigDial.POPULARITY && traits.plays != null) appString(R.string.dig_plays) else if (dial == DigDial.TEMPO) appString(R.string.dig_beats) else dialName(dial), said, value, dials[dial])
        }
    }
}

@Composable
private fun Trait(name: String, said: String, value: Int, asked: Int?) {
    val colors = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.widthIn(min = 44.dp).width(IntrinsicSize.Max).clearAndSetSemantics { contentDescription = "$name $said" }) {
        Text(said, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(name, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
        Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(8.dp).drawBehind {
            val y = size.height / 2
            fun x(at: Int) = (at / 100f * size.width).let { if (rtl) size.width - it else it }
            drawLine(colors.onSurface.copy(alpha = 0.16f), Offset(0f, y), Offset(size.width, y), 3.dp.toPx())
            drawLine(colors.primary, Offset(x(0), y), Offset(x(value), y), 3.dp.toPx())
            if (asked != null) drawLine(colors.onSurface, Offset(x(asked), 0f), Offset(x(asked), size.height), 2.dp.toPx())
        })
    }
}

@Composable
private fun Looking(state: DigState) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).auroraPanel(paperSquare(Shape))) {
        Box(Modifier.weight(1f, fill = false).squareOrLess().background(colors.onSurface.copy(alpha = 0.05f)), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp) }
        Column(Modifier.fillMaxWidth().heightIn(min = 156.dp).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(appString(R.string.dig_looking), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (state.seen > 0) Text(appPlural(R.plurals.dig_seen, state.seen), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun Ended(state: DigState, model: DigModel) = Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).auroraPanel(paperSquare(Shape)), horizontalAlignment = Alignment.CenterHorizontally) {
    if (state.end == DigEnd.NO_ANSWER) EmptyState(Icons.Outlined.CloudOff, appString(R.string.dig_no_answer), action = appString(R.string.text_try_again_042c86), onAction = model::retry)
    else EmptyState(Icons.Outlined.Explore, appString(R.string.dig_end), subtitle = appString(R.string.dig_end_hint), action = appString(R.string.dig_another_song), onAction = { model.back(); model.back() })
}

// left and right stay where a swipe goes, whichever way the language reads
@Composable
private fun Answers(state: DigState, host: ExploreHost, onAnswer: (Boolean) -> Unit, onUndo: () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val colors = MaterialTheme.colorScheme
    val card = state.card
    val preview by host.previews.state.collectAsState()
    val mine = card != null && preview.song?.id == card.song.id
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Round(Icons.AutoMirrored.Filled.Undo, appString(R.string.text_undo_39fc72), 48.dp, Color.Transparent, colors.onSurfaceVariant, state.answers.isNotEmpty(), onClick = onUndo)
        Round(Icons.Filled.Close, appString(R.string.dig_dislike), 64.dp, colors.surfaceContainerHigh, colors.onSurface, card != null) { onAnswer(false) }
        Box(contentAlignment = Alignment.Center) {
            Round(if (mine) Icons.Filled.Stop else Icons.Filled.PlayArrow, appString(if (mine) R.string.suggest_stop else R.string.suggest_preview), 52.dp, Color.Transparent, colors.onSurface, card != null, outline = colors.outlineVariant) { card?.let { host.previews.toggle(it.song) } }
            if (mine && preview.startedAt == 0L) CircularProgressIndicator(Modifier.size(52.dp), strokeWidth = 2.dp)
        }
        Round(Icons.Filled.Favorite, appString(R.string.text_like_c7e02c), 64.dp, colors.primary, colors.onPrimary, card != null) { onAnswer(true) }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { if (card != null) SongOptions(host, card.song, null) }
    }
}

@Composable
private fun Round(icon: ImageVector, label: String, size: Dp, fill: Color, ink: Color, enabled: Boolean, outline: Color? = null, onClick: () -> Unit) {
    // console has square keys
    val shape = if (look() == PageLayout.CONSOLE) RoundedCornerShape(themedCorner(16.dp).coerceAtMost(size / 2)) else CircleShape
    Box(Modifier.size(size).alpha(if (enabled) 1f else 0.38f).paperClip(shape).background(fill).then(if (outline == null) Modifier else Modifier.border(1.dp, outline, paperSquare(shape)))
        .pressClickable(enabled = enabled, role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand), contentAlignment = Alignment.Center) { Icon(icon, label, tint = ink, modifier = Modifier.size(size * 0.42f)) }
}
