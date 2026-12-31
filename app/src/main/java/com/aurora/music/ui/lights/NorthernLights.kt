package com.aurora.music.ui.lights

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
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
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import com.aurora.music.R
import com.aurora.music.lights.LightsClock
import com.aurora.music.lights.LightsCurtain
import com.aurora.music.lights.LightsLand
import com.aurora.music.lights.LightsLandscape
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsRays
import com.aurora.music.lights.LightsScheme
import com.aurora.music.lights.LightsSong
import com.aurora.music.lights.skyStops
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.formatTime
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

// where things stand in a sky, in dp; the ground runs on below the header as far as picture says
@Immutable
private class LightsView(val height: Float, val picture: Float, val hem: Float, val tall: Float, val horizon: Float, val veil: Float, val peak: Float, val sky: Int, val land: Int)
private val Phone = LightsView(276f, 372f, 154f, 190f, 268f, 140f, 28f, 14, 3)
private val Wide = LightsView(352f, 420f, 128f, 180f, 330f, 90f, 44f, 9, 6)

// the sky, stars, curtain and land behind the top of a page. the snow runs on a little below its box, so what follows lies on it
@Composable
fun LightsHeader(
    modifier: Modifier = Modifier,
    height: Dp = 276.dp,
    // other folds for another page, null is the one of home
    seed: Int? = null,
    // false leaves the sky and the land
    curtain: Boolean = true,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val state = LocalLights.current
    val prefs = LocalUiPrefs.current.lights
    val scheme = drawnScheme(state)
    val ground = MaterialTheme.colorScheme.background
    val pulse = state.sky
    val rays = remember { LightsRays() }
    val water = remember { LightsRays() }
    val land = remember { LightsLand() }
    var seen by remember { mutableStateOf(true) }
    // how much of the header is left, so the sky and the snow below it have faded before the header is gone
    val left = remember { mutableFloatStateOf(1f) }
    if (curtain) Watch(state, pulse, seen)
    FollowSong(state, pulse, state.song, 0f, state.playing, prefs)
    Box(modifier.fillMaxWidth().heightIn(min = height).onGloballyPositioned {
        val bounds = it.boundsInWindow()
        seen = it.isAttached && !bounds.isEmpty
        left.floatValue = (bounds.height / it.size.height.coerceIn(1, 200)).coerceIn(0f, 1f)
    }) {
        Box(Modifier.matchParentSize().withTail().graphicsLayer { alpha = left.floatValue }.drawWithCache {
            val at = place(Size(size.width, size.height - SnowTail.toPx()))
            val paint = scenery(scheme(), at, land, prefs, seed?.let { it % 90 + 1 } ?: at.view.land, ground, starTop = 4.dp.toPx(), starBottom = at.horizon * .65f)
            onDrawBehind { paint() }
        })
        if (curtain) Box(Modifier.matchParentSize().graphicsLayer {}.drawWithCache {
            val at = place(size)
            val colors = scheme()
            val painter = state.painter(colors)
            val sea = prefs.landscape == LightsLandscape.SEA
            // the water takes the edge off what it mirrors
            val haze = Brush.verticalGradient(0f to Color(colors.horizon).copy(alpha = .3f), 1f to ground.copy(alpha = .8f), startY = at.horizon, endY = at.bottom)
            onDrawBehind {
                pulse.frame
                LightsCurtain.sky(rays, size.width, at.hem, at.tall, density, seed ?: at.view.sky, prefs, pulse.clock, colors.dark)
                clipRect(0f, 0f, size.width, at.horizon) { painter.draw(drawContext.canvas, rays) }
                if (sea) {
                    LightsCurtain.reflect(water, rays, at.horizon, density, pulse.clock)
                    clipRect(0f, at.horizon, size.width, at.bottom) { painter.draw(drawContext.canvas, water); drawRect(haze, Offset(0f, at.horizon), Size(size.width, at.bottom - at.horizon)) }
                }
            }
        })
        Box(Modifier.matchParentSize().drawWithCache {
            val colors = scheme()
            val end = place(size).view.veil.dp.toPx()
            val veil = Color(colors.veil)
            val brush = Brush.verticalGradient(0f to veil.copy(alpha = .72f), .55f to veil.copy(alpha = .5f), 1f to veil.copy(alpha = 0f), endY = end)
            onDrawBehind { drawRect(brush, size = Size(size.width, end)) }
        })
        content()
    }
}

// a whole page of calm sky with the land at its foot, for the player; horizon is a share of the height
@Composable
fun LightsRoom(modifier: Modifier = Modifier, horizon: Float = .822f) {
    val state = LocalLights.current
    val prefs = LocalUiPrefs.current.lights
    val scheme = drawnScheme(state)
    val ground = MaterialTheme.colorScheme.background
    val land = remember { LightsLand() }
    Spacer(modifier.graphicsLayer {}.drawWithCache {
        val y = size.height * horizon
        val view = if (size.width >= WIDE.dp.toPx()) Wide else Phone
        val paint = scenery(scheme(), Place(view, 0f, 0f, y, size.height), land, prefs, 9, ground, starTop = y * .67f, starBottom = y * .83f, peak = 26f)
        onDrawBehind { paint() }
    })
}

// what the snow runs on below the header, inside the layer, since a fading layer cuts off what is outside of it
private val SnowTail = 96.dp

private fun Modifier.withTail(): Modifier = layout { measurable, room ->
    val placed = measurable.measure(room.offset(vertical = SnowTail.roundToPx()))
    layout(placed.width, placed.height - SnowTail.roundToPx()) { placed.place(0, 0) }
}

private class Place(val view: LightsView, val hem: Float, val tall: Float, val horizon: Float, val bottom: Float)

private fun CacheDrawScope.place(size: Size): Place {
    val view = if (size.width >= WIDE.dp.toPx()) Wide else Phone
    val grown = (size.height / view.height.dp.toPx()).coerceIn(.4f, 1.25f)
    return Place(view, view.hem.dp.toPx() * grown, view.tall.dp.toPx() * grown, size.height - (view.height - view.horizon).dp.toPx() * grown.coerceAtMost(1f), size.height + (view.picture - view.height).dp.toPx())
}

// everything that stands still, made once per size and colour; the result draws it
private fun CacheDrawScope.scenery(colors: LightsScheme, at: Place, land: LightsLand, prefs: LightsPrefs, seed: Int, ground: Color, starTop: Float, starBottom: Float, peak: Float = at.view.peak, rise: Float = 1f): DrawScope.() -> Unit {
    val w = size.width
    val horizon = at.horizon
    val sky = colors.sky
    val stops = colors.skyStops
    val open = prefs.landscape == LightsLandscape.NONE
    // without land the sky itself sinks into the page; a see-through window has no ground to end on
    val end = if (ground.alpha < 1f) Color(colors.ground).copy(alpha = 0f) else ground
    val foot = if (open) at.bottom else horizon + 12.dp.toPx()
    val air = Brush.verticalGradient(*Array(sky.size + if (open) 1 else 0) { if (it < sky.size) stops[it] * horizon / foot to Color(sky[it]) else 1f to end }, endY = foot)
    if (colors.dark && prefs.stars) land.stars(w, starTop, starBottom, density, seed) else land.stars(0f, 0f, 0f, density, seed)
    // the land keeps its shape while its size changes with rise
    land.shape(w, horizon, at.bottom, density, seed, prefs.landscape, peak * rise)
    val hills = Path(); val snow = Path()
    if (land.count > 0) {
        hills.moveTo(0f, foot); snow.moveTo(0f, at.bottom)
        for (i in 0 until land.count) { hills.lineTo(land.x[i], land.mountains[i]); snow.lineTo(land.x[i], land.snow[i]) }
        hills.lineTo(w, foot); snow.lineTo(w, at.bottom); hills.close(); snow.close()
    }
    val far = Brush.verticalGradient(0f to Color(colors.mountainTop), 1f to Color(colors.mountainFoot), startY = horizon - 46.dp.toPx() * rise, endY = horizon)
    val sea = prefs.landscape == LightsLandscape.SEA
    val near = Brush.verticalGradient(0f to Color(if (sea) colors.horizon else colors.snow), 1f to end, startY = horizon - 4.dp.toPx(), endY = minOf(at.bottom, horizon + 110.dp.toPx()))
    val star = Color(colors.star)
    val glint = Color(if (colors.dark) colors.ink else colors.containerLow)
    return {
        drawRect(air, size = Size(w, foot))
        drawRect(grain, size = Size(w, foot))
        for (i in 0 until land.stars) drawCircle(star, land.starRadius[i], Offset(land.starX[i], land.starY[i]), land.starLight[i])
        if (land.count > 0) {
            drawPath(hills, far)
            drawPath(snow, near)
            for (i in 0 until land.glints) drawLine(glint, Offset(land.glintX[i], land.glintY[i]), Offset(land.glintX[i] + land.glintWidth[i], land.glintY[i]), 1.dp.toPx(), StrokeCap.Round, alpha = land.glintLight[i])
        }
    }
}

// where the parts of a seek curtain stand at a height in dp, between the desktop's 78 and the player's 190
private class SeekView(height: Float) {
    private val k = ((height - 78f) / 112f).coerceIn(-.3f, 1.4f)
    private fun at(small: Float, large: Float) = small + (large - small) * k
    val hem = at(62f, 162f)
    val tall = at(62f, 176f)
    val dip = at(11f, 30f)
    val ray = at(4f, 3.6f)
    val knob = at(5f, 6f)
    // the finger gets the hem and what is near it, the tips of the rays let a swipe through
    val reach = (height - hem + 64f).coerceIn(48f, height.coerceAtLeast(48f))
}

// how far beside the ends of the line it can still be grabbed: a thumb on the screen's edge, or a click on a time there, is no seek
private val BesideLine = 12.dp

// where a key moves the line, null for keys that are not its own
private fun KeyEvent.moved(from: Float, mirrored: Boolean): Float? = when {
    isCtrlPressed || isAltPressed || isShiftPressed || isMetaPressed -> null
    key == Key.DirectionLeft || key == Key.DirectionRight -> (from + if ((key == Key.DirectionRight) != mirrored) .01f else -.01f).coerceIn(0f, 1f)
    key == Key.MoveHome -> 0f
    key == Key.MoveEnd -> 1f
    else -> null
}

private data class Landing(val fraction: Float, val origin: Float) {
    fun landed(position: Float) = fraction == origin || (position >= fraction - .002f && abs(position - fraction) < abs(position - origin))
}

// the curtain as the seek bar, with the contract of Waveform. give it the full width of the screen: inset is the space beside the line, and its rays may rise a little above its box
@Composable
fun LightsSeek(
    progress: Float,
    onSeek: ((Float) -> Unit)?,
    modifier: Modifier = Modifier,
    seed: Int = 0,
    height: Dp = 190.dp,
    inset: Dp = 24.dp,
    // what the time a screen reader says is worked out from
    durationSec: Int = 0,
    playing: Boolean = LocalLights.current.playing,
    onSeekingChanged: (Boolean) -> Unit = {},
    timecodes: @Composable (previewFraction: Float?) -> Unit = {},
) {
    val state = LocalLights.current
    val prefs = LocalUiPrefs.current.lights
    val box = height.coerceAtLeast(48.dp)
    val view = remember(box) { SeekView(box.value) }
    val song = rememberSong(seed)
    val target = progress.coerceIn(0f, 1f)
    val latestTarget by rememberUpdatedState(target)
    val seek by rememberUpdatedState(onSeek)
    val seeking by rememberUpdatedState(onSeekingChanged)
    val touchSlop = LocalViewConfiguration.current.touchSlop
    var touch by remember(seed) { mutableStateOf<Float?>(null) }
    var pending by remember(seed) { mutableStateOf<Landing?>(null) }
    // where a drag holds the knob, until the eased place has caught up with it
    val drag = remember(seed) { mutableFloatStateOf(-1f) }
    // the place the arrow keys hold, it seeks when the key is let go
    var keyed by remember(seed) { mutableStateOf<Float?>(null) }
    val focused = remember { mutableStateOf(false) }
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val beside = (inset - BesideLine).coerceAtLeast(0.dp)
    val pulse = remember(song) { LightsPulse().apply { start(song.seed, target) } }

    LaunchedEffect(seed, target, pending) { pending?.let { if (it.landed(target)) pending = null } }
    LaunchedEffect(seed, pending) { if (pending != null) { delay(1500); pending = null } }
    LaunchedEffect(seed, touch, pending) { if (touch == null && pending == null && drag.floatValue >= 0f) { delay(250); drag.floatValue = -1f } }
    FollowSong(state, pulse, song.seed, touch ?: keyed ?: pending?.fraction ?: target, playing, prefs)

    val land: (Float) -> Unit = { pending = Landing(it, latestTarget); seek?.invoke(it) }
    val percent = ((touch ?: keyed ?: pending?.fraction ?: target) * 100).roundToInt()
    val seekLabel = appString(R.string.tablet_seek)

    Box(modifier.fillMaxWidth().height(box)) {
        SeekPicture(state, pulse, song, view, prefs, inset, knob = true, held = drag, focused = focused, modifier = Modifier.matchParentSize())
        if (onSeek != null) Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = beside).fillMaxWidth().height(view.reach.dp)
            // merges, so it stays a control of its own inside a player that takes taps
            .semantics(mergeDescendants = true) {
                contentDescription = seekLabel
                progressBarRangeInfo = ProgressBarRangeInfo(percent / 100f, 0f..1f)
                if (durationSec > 0) stateDescription = "${formatTime(percent * durationSec / 100)} / ${formatTime(durationSec)}"
                setProgress { land(it.coerceIn(0f, 1f)); true }
            }
            .onFocusChanged {
                focused.value = it.isFocused
                if (!it.isFocused && keyed != null) { keyed = null; seeking(false) }
            }
            .onKeyEvent { event ->
                val to = event.moved(keyed ?: pending?.fraction ?: latestTarget, mirrored) ?: return@onKeyEvent false
                if (event.type == KeyEventType.KeyDown) { if (keyed == null) seeking(true); keyed = to }
                else keyed?.let { keyed = null; land(it); seeking(false) }
                true
            }
            .focusable()
            .pointerInput(song, inset, touchSlop) {
                val edge = (inset - beside).toPx()
                fun place(x: Float) = song.find(((x - edge) / (size.width - 2 * edge).coerceAtLeast(1f)).coerceIn(0f, 1f)).let { if (it < .001f) 0f else if (it > .999f) 1f else it }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    pending = null
                    drag.floatValue = -1f
                    var last = place(down.position.x)
                    touch = last
                    seeking(true)
                    var moved = false
                    var released = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            last = place(change.position.x)
                            if (!change.pressed) {
                                if (!change.changedToUp()) break
                                change.consume()
                                released = true
                                break
                            }
                            touch = last
                            if (abs(change.position.x - down.position.x) > touchSlop) moved = true
                            if (moved) drag.floatValue = last
                            change.consume()
                        }
                        if (released) land(last)
                    } finally {
                        touch = null
                        if (!released) drag.floatValue = -1f
                        seeking(false)
                    }
                }
            })
    }
    timecodes(touch ?: keyed ?: pending?.fraction)
}

// the mini player's progress: the same curtain, low and without a knob
@Composable
fun LightsLine(progress: Float, modifier: Modifier = Modifier, seed: Int = 0, height: Dp = 60.dp, inset: Dp = 20.dp, playing: Boolean = LocalLights.current.playing, rays: Boolean = LocalUiPrefs.current.lights.inMiniPlayer) {
    val state = LocalLights.current
    val prefs = LocalUiPrefs.current.lights
    val song = rememberSong(seed)
    val pulse = remember(song) { LightsPulse().apply { start(song.seed, progress.coerceIn(0f, 1f)) } }
    val view = remember(height) { LineView(height.value) }
    FollowSong(state, pulse, song.seed, progress.coerceIn(0f, 1f), playing, prefs)
    // without rays the bare line follows the song itself, with no clock to run
    val bare = remember { mutableFloatStateOf(0f) }
    SideEffect { bare.floatValue = progress.coerceIn(0f, 1f) }
    SeekPicture(state, pulse, song, view.view, prefs, inset, knob = false, held = bare.takeIf { !rays }, line = view, rays = rays, modifier = modifier.fillMaxWidth().height(height))
}

private class LineView(height: Float) {
    val view = SeekView(height)
    private val k = height / 60f
    val hem = 46f * k; val tall = 48f * k; val dip = 8f * k; val ray = 3f
}

@Composable
internal fun rememberSong(seed: Int): LightsSong = remember(seed) { LightsSong(Math.floorMod(seed * 31 + 7, 997)) }

@Composable
private fun SeekPicture(state: LightsState, pulse: LightsPulse, song: LightsSong, view: SeekView, prefs: LightsPrefs, inset: Dp, knob: Boolean, held: FloatState?, modifier: Modifier, line: LineView? = null, rays: Boolean = true, focused: State<Boolean>? = null) {
    val scheme = drawnScheme(state)
    val out = remember { LightsRays() }
    val rest = remember { Path() }
    val played = remember { Path() }
    var seen by remember { mutableStateOf(true) }
    Watch(state, pulse, seen && rays)
    Box(modifier.onGloballyPositioned { seen = it.isAttached && !it.boundsInWindow().isEmpty }.graphicsLayer {}.drawWithCache {
        val colors = scheme()
        val painter = state.painter(colors)
        val hem = (line?.hem ?: view.hem).dp.toPx()
        // taller lights stop before they reach what stands above the bar
        val tall = (line?.tall ?: view.tall).dp.toPx().coerceAtMost((hem + 60.dp.toPx()) / 1.12f / prefs.height.coerceIn(.5f, 1.5f))
        val left = inset.toPx()
        val width = size.width - 2 * left
        val top = hem - tall * .9f
        val at = (hem - top) / (size.height - top)
        val glow = Color(colors.glow)
        val air = Brush.verticalGradient(0f to glow.copy(alpha = 0f), .3f * at / .85f to glow.copy(alpha = glow.alpha * .16f), .6f * at / .85f to glow.copy(alpha = glow.alpha * .5f), at to glow, 1f to glow.copy(alpha = 0f), startY = top, endY = size.height)
        val thin = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val thick = Stroke((if (knob) 3.dp else 2.5.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val dip = (line?.dip ?: view.dip).dp.toPx()
        val ray = (line?.ray ?: view.ray).dp.toPx()
        val radius = view.knob.dp.toPx()
        val hemRest = Color(colors.hemRest); val hemPlayed = Color(colors.hemPlayed); val ring = Color(colors.knobRing); val dot = Color(colors.knob)
        onDrawBehind {
            pulse.frame
            val dragged = held?.floatValue ?: -1f
            val shown = if (dragged >= 0f) dragged else pulse.clock.progress
            LightsCurtain.seek(out, song, left, width, hem, tall, dip, ray, density, prefs, pulse.clock, colors.dark, shown)
            if (out.lineCount == 0) return@onDrawBehind
            rest.follow(out, out.played, out.lineCount - 1)
            drawPath(rest, hemRest, style = thin)
            if (rays) {
                drawRect(air, Offset(0f, top), Size(size.width, size.height - top), blendMode = if (colors.dark) BlendMode.Plus else BlendMode.SrcOver)
                painter.draw(drawContext.canvas, out)
            }
            played.follow(out, 0, out.played)
            drawPath(played, hemPlayed, style = thick)
            if (knob) Offset(out.lineX[out.played], out.lineY[out.played]).let {
                drawCircle(ring, radius + 3.dp.toPx(), it)
                drawCircle(dot, radius, it)
                if (focused?.value == true) drawCircle(dot, radius + 6.dp.toPx(), it, style = Stroke(2.dp.toPx()))
            }
        }
    })
}

private fun Path.follow(line: LightsRays, from: Int, to: Int) {
    rewind()
    moveTo(line.lineX[from], line.lineY[from])
    for (i in from + 1..to) lineTo(line.lineX[i], line.lineY[i])
}

// a small still sky for a mix without a cover, or to show a palette; clip it to the shape it needs
@Composable
fun LightsTile(seed: Int, modifier: Modifier = Modifier, scheme: LightsScheme? = null, prefs: LightsPrefs = LocalUiPrefs.current.lights) {
    val state = LocalLights.current
    val current = drawnScheme(state)
    val land = remember { LightsLand() }
    val own = remember(scheme) { scheme?.let(::RayPainter) }
    Spacer(modifier.drawWithCache {
        val colors = scheme ?: current()
        val painter = own ?: state.painter(colors)
        val s = size.minDimension / 140.dp.toPx()
        val at = Place(Phone, size.height * .63f, size.height * .6f, size.height * .843f, size.height)
        val paint = scenery(colors, at, land, prefs, seed % 90 + 1, Color(colors.ground), size.height * .03f, size.height * .6f, peak = 44f, rise = .6f * s.coerceAtMost(1.6f))
        onDrawBehind {
            paint()
            LightsCurtain.sky(TileRays, size.width, at.hem, at.tall, density, seed, prefs, TileClock, colors.dark, back = false)
            clipRect { painter.draw(drawContext.canvas, TileRays) }
        }
    })
}

// tiles are drawn one after another and never move, so they share these
private val TileRays = LightsRays()
private val TileClock = LightsClock().apply { rest() }

// the wave out of the logo: in front of a section's title and under the chosen tab
@Composable
fun WaveMark(modifier: Modifier = Modifier, width: Dp = 24.dp, color: Color = MaterialTheme.colorScheme.secondary, shown: Boolean = true) {
    val on by animateFloatAsState(if (shown) 1f else 0f, Motion.state(300), label = "wave")
    val path = remember { Path() }
    Canvas(modifier.size(width, width * .4f)) {
        if (on == 0f) return@Canvas
        val k = size.width / 40f
        path.rewind()
        path.moveTo(4f * k, 8f * k)
        path.cubicTo(15f * k, -1.5f * k, 25f * k, 17.5f * k, 36f * k, 8f * k)
        scale(.3f + .7f * on, 1f) { drawPath(path, color, on, Stroke(6f * k, cap = StrokeCap.Round)) }
    }
}

// a panel that lies like snow: its upper edge rises and falls a little, for the dock at the foot of the screen
@Immutable
data class SnowShape(val seed: Int = 1, val rise: Dp = 12.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val steps = (size.width / 4.dp.toPx()).toInt().coerceIn(1, 1000)
        Outline.Generic(Path().apply {
            moveTo(0f, size.height)
            for (i in 0..steps) { val x = size.width * i / steps; lineTo(x, rise.toPx() * (1 - 10f / 12f * LightsLand.edge(x / this@with.density, seed))) }
            lineTo(size.width, size.height)
            close()
        })
    }
}

@Composable
private fun FollowSong(state: LightsState, pulse: LightsPulse, song: Int, place: Float, playing: Boolean, prefs: LightsPrefs) {
    SideEffect {
        if (pulse.song == song && pulse.place == place && pulse.playing == playing && pulse.prefs == prefs) return@SideEffect
        pulse.song = song; pulse.place = place; pulse.playing = playing; pulse.prefs = prefs
        state.nudge()
    }
}

// what to draw with, to be asked while drawing
@Composable
private fun drawnScheme(state: LightsState): () -> LightsScheme {
    val dark = MaterialTheme.colorScheme.onBackground.luminance() > .5f
    val plain = plainScheme(state, dark)
    return remember(state, plain) { { state.scheme?.takeIf { it.dark == plain.dark } ?: plain } }
}

private const val WIDE = 600f

internal val grain: Brush by lazy { ShaderBrush(ImageShader(grainImage(), TileMode.Repeated, TileMode.Repeated)) }
