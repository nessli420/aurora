package com.aurora.music.ui.explore

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.aurora.music.explore.ExploreMapLayout
import com.aurora.music.explore.ExplorePage
import com.aurora.music.explore.MapArtist
import com.aurora.music.explore.MapSpot
import com.aurora.music.explore.Reach
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.accentArgbFor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How big the map's pieces are; [name] holds two lines, so bigger text makes the cells bigger and names never run into each other. */
internal class MapSizes(val portrait: Dp, val cellWidth: Dp, val name: Dp) {
    val cellHeight: Dp get() = portrait + NameGap + name
}

private val NameGap = 4.dp

@Composable
internal fun mapSizes(wide: Boolean): MapSizes {
    val name = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toDp() * 2 }
    val room = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
    return if (wide) MapSizes(60.dp, 100.dp * room, name) else MapSizes(50.dp, 80.dp * room, name)
}

/** Who the map shows on a surface of this size. */
internal fun mapArtists(page: ExplorePage, reach: Reach, width: Dp, height: Dp, sizes: MapSizes): List<MapArtist> =
    page.artists(reach, ExploreMapLayout.capacity(width.value, height.value, sizes.cellWidth.value, sizes.cellHeight.value))

/**
 * The artists you play as a coast, with everyone next to them out at sea. A line goes to each artist from whoever leads there;
 * the picked one's lines stand out. [all] is everyone the page has, so that nobody moves when one of them is sent away.
 */
@Composable
internal fun TasteMap(artists: List<MapArtist>, all: List<MapArtist>, reach: Reach, picked: String?, sizes: MapSizes, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val width = maxWidth
        val height = maxHeight
        val spots = remember(artists, all, reach, width, height, sizes.cellWidth, sizes.cellHeight) {
            ExploreMapLayout.place(artists, reach, width.value, height.value, sizes.cellWidth.value, sizes.cellHeight.value, all)
        }
        fun MapSpot.at() = with(density) { Offset(x.dp.toPx(), y.dp.toPx()) }
        val places = remember { HashMap<String, Animatable<Offset, AnimationVector2D>>() }
        spots.forEach { (key, spot) -> places.getOrPut(key) { Animatable(spot.at(), Offset.VectorConverter) } }
        val sized = remember { arrayOf(width to height) }
        LaunchedEffect(spots) {
            // a window that is being resized takes the map along; another reach lets everyone walk to their new place
            val resized = sized[0] != width to height
            sized[0] = width to height
            places.keys.retainAll(spots.keys)
            spots.forEach { (key, spot) ->
                val place = places.getValue(key)
                launch { if (resized) place.snapTo(spot.at()) else place.animateTo(spot.at(), spring(dampingRatio = 1f, stiffness = Spring.StiffnessLow)) }
            }
        }
        // the map draws itself outward once, not on every way back to the page
        var drawn by rememberSaveable { mutableStateOf(false) }
        val first = remember { !drawn }
        SideEffect { drawn = true }

        var hovered by remember { mutableStateOf<String?>(null) }
        val focus = hovered?.takeIf { it in spots } ?: picked
        val shown = artists.filter { it.key in spots }
        val lit = remember(shown, focus) { linesOf(shown, focus) }
        val quiet = remember(shown) { shown.filter { it.ring > 0 }.flatMap { a -> a.near.filter { it in spots }.take(2).map { it to a.key } } }
        val names = remember { mutableStateMapOf<String, IntSize>() }
        Sea(shown, places, names, quiet, lit, sizes, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            shown.forEachIndexed { i, artist ->
                key(artist.key) {
                    Node(artist, picked = artist.key == picked, linked = lit.any { it.first == artist.key || it.second == artist.key }, sizes = sizes,
                        appearAfter = if (first) artist.ring * 110L + i * 12L else 0L,
                        onNamed = { size -> names[artist.key] = size }, onHover = { over -> if (over) hovered = artist.key else if (hovered == artist.key) hovered = null },
                        onClick = { onPick(artist.key) },
                        modifier = Modifier.absoluteOffset {
                            val at = places[artist.key]?.value ?: Offset.Zero
                            IntOffset((at.x - sizes.cellWidth.toPx() / 2).roundToInt(), (at.y - sizes.cellHeight.toPx() / 2).roundToInt())
                        })
                }
            }
        }
    }
}

// from an artist of yours to everyone they lead to, and from anyone else to whoever led there
private fun linesOf(shown: List<MapArtist>, focus: String?): List<Pair<String, String>> {
    val artist = shown.firstOrNull { it.key == focus } ?: return emptyList()
    val keys = shown.mapTo(HashSet()) { it.key }
    return artist.near.filter { it in keys }.map { it to artist.key } + shown.filter { focus in it.near }.map { artist.key to it.key }
}

@Composable
private fun Sea(shown: List<MapArtist>, places: Map<String, Animatable<Offset, AnimationVector2D>>, names: Map<String, IntSize>, quiet: List<Pair<String, String>>, lit: List<Pair<String, String>>,
                sizes: MapSizes, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val home = remember(shown) { shown.filter { it.ring == 0 }.map { it.key } }
    val coast = remember { Path() }
    val shape = remember { Coast() }
    Canvas(modifier) {
        // the picture sits above the name, so the middle of a picture is above the middle of its cell
        val lift = (sizes.cellHeight / 2 - sizes.portrait / 2).toPx()
        fun at(key: String): Offset? = places[key]?.value?.let { Offset(it.x, it.y - lift) }
        val land = home.mapNotNull(::at)
        if (land.isNotEmpty()) {
            val shore = sizes.portrait.toPx() * 0.92f
            shape.draw(coast, land, shore, 0.10f)
            drawPath(coast, colors.primary.copy(alpha = 0.10f))
            drawPath(coast, colors.primary.copy(alpha = 0.55f), style = Stroke(1.5.dp.toPx()))
            // the water gets deeper the further out it is
            for ((i, out) in DEPTHS.withIndex()) {
                shape.draw(coast, land, shore + out.dp.toPx(), 0.08f - i * 0.015f)
                drawPath(coast, colors.primary.copy(alpha = 0.22f - i * 0.055f), style = Stroke(1.dp.toPx()))
            }
        }
        val picture = sizes.portrait.toPx() / 2
        val air = 3.dp.toPx()
        // where a line comes out from behind a picture and the name under it
        fun gap(key: String, x: Float, y: Float): Float {
            val name = names[key] ?: return picture
            if (y <= 0f) return picture
            val half = name.width / 2 + air
            val top = picture + NameGap.toPx()
            if (abs(x) * top / y > half) return picture
            return maxOf(picture, minOf((top + name.height + air) / y, if (x == 0f) Float.MAX_VALUE else half / abs(x)))
        }
        fun line(from: String, to: String, color: Color, width: Float) {
            val a = at(from) ?: return
            val b = at(to) ?: return
            val length = hypot(b.x - a.x, b.y - a.y)
            if (length == 0f) return
            val step = Offset((b.x - a.x) / length, (b.y - a.y) / length)
            val start = gap(from, step.x, step.y)
            val end = gap(to, -step.x, -step.y)
            if (start + end < length) drawLine(color, a + step * start, b - step * end, width, StrokeCap.Round)
        }
        quiet.forEach { (from, to) -> line(from, to, colors.onSurface.copy(alpha = 0.16f), 1.dp.toPx()) }
        lit.forEach { (from, to) -> line(from, to, colors.primary, 2.dp.toPx()) }
    }
}

private val DEPTHS = listOf(16, 38, 68, 106)

// goes around every place at a distance, uneven in the way of a coast
private class Coast {
    private val xs = FloatArray(POINTS)
    private val ys = FloatArray(POINTS)
    private val walked = FloatArray(POINTS + 1)
    private val edge = FloatArray(STEPS * 2)

    fun draw(path: Path, places: List<Offset>, shore: Float, uneven: Float) {
        for (i in 0 until POINTS) {
            val angle = 2 * PI * i / POINTS
            val x = cos(angle).toFloat()
            val y = sin(angle).toFloat()
            val out = places.maxBy { it.x * x + it.y * y }
            xs[i] = out.x + x * shore
            ys[i] = out.y + y * shore
        }
        for (i in 0 until POINTS) walked[i + 1] = walked[i] + hypot(xs[(i + 1) % POINTS] - xs[i], ys[(i + 1) % POINTS] - ys[i])
        val length = walked[POINTS]
        var at = 0
        for (step in 0 until STEPS) {
            val target = length * step / STEPS
            while (at < POINTS - 1 && walked[at + 1] < target) at++
            val next = (at + 1) % POINTS
            val span = (walked[at + 1] - walked[at]).coerceAtLeast(0.001f)
            val t = ((target - walked[at]) / span).coerceIn(0f, 1f)
            val x = xs[at] + (xs[next] - xs[at]) * t
            val y = ys[at] + (ys[next] - ys[at]) * t
            val dx = xs[next] - xs[at]
            val dy = ys[next] - ys[at]
            val along = hypot(dx, dy).coerceAtLeast(0.001f)
            val turn = 2 * PI * step / STEPS
            val push = shore * uneven * (0.6 * sin(turn * 5 + 0.8) + 0.4 * sin(turn * 11 + 2.1) + 0.3 * sin(turn * 17)).toFloat()
            edge[step * 2] = x + dy / along * push
            edge[step * 2 + 1] = y - dx / along * push
        }
        path.rewind()
        fun x(i: Int) = edge[(i % STEPS) * 2]
        fun y(i: Int) = edge[(i % STEPS) * 2 + 1]
        path.moveTo((x(0) + x(1)) / 2, (y(0) + y(1)) / 2)
        for (i in 1..STEPS) path.quadraticTo(x(i), y(i), (x(i) + x(i + 1)) / 2, (y(i) + y(i + 1)) / 2)
        path.close()
    }

    private companion object {
        const val POINTS = 120
        const val STEPS = 72
    }
}

@Composable
private fun Node(artist: MapArtist, picked: Boolean, linked: Boolean, sizes: MapSizes, appearAfter: Long, onNamed: (IntSize) -> Unit, onHover: (Boolean) -> Unit, onClick: () -> Unit, modifier: Modifier) {
    val appeared = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(appearAfter)
        appeared.animateTo(1f, Motion.enter())
    }
    val interaction = remember { MutableInteractionSource() }
    val over by interaction.collectIsHoveredAsState()
    LaunchedEffect(over) { onHover(over) }
    val home = artist.ring == 0
    // the more you play someone the bigger they are; everyone else is one size
    val size = sizes.portrait * (if (home) 0.80f + 0.20f * artist.strength.coerceIn(0f, 1f) else 0.76f)
    val grown by animateFloatAsState(if (picked) 1.08f else 1f, Motion.state(), label = "picked")
    val label = artistLine(artist)
    Column(modifier.size(sizes.cellWidth, sizes.cellHeight).graphicsLayer {
        alpha = appeared.value
        val scale = 0.94f + 0.06f * appeared.value
        scaleX = scale
        scaleY = scale
    }.semantics(mergeDescendants = true) {
        contentDescription = if (label == null) artist.name else "${artist.name}, $label"
        selected = picked
    }.hoverable(interaction).pointerHoverIcon(PointerIcon.Hand).pressClickable(role = Role.Button, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(sizes.portrait), contentAlignment = Alignment.Center) {
            Portrait(artist, Modifier.size(size).graphicsLayer { scaleX = grown; scaleY = grown },
                ring = when { picked -> 3.dp to MaterialTheme.colorScheme.primary; home -> 2.dp to MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                    else -> 1.dp to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f) })
        }
        // a name is read over the coast and the lines, so the ground shines through around its letters
        val halo = with(LocalDensity.current) { Shadow(MaterialTheme.colorScheme.background, blurRadius = 4.dp.toPx()) }
        Text(artist.name, style = MaterialTheme.typography.labelMedium.copy(shadow = halo), fontWeight = if (home || picked) FontWeight.Bold else FontWeight.Medium,
            color = if (home || picked || linked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = NameGap, start = 2.dp, end = 2.dp).onSizeChanged(onNamed))
    }
}

/** An artist's picture, or their initial while there is none. */
@Composable
internal fun Portrait(artist: MapArtist, modifier: Modifier, ring: Pair<Dp, Color>? = null) {
    val shape = paperSquare(CircleShape)
    Box(modifier.paperClip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).then(if (ring != null) Modifier.border(ring.first, ring.second, shape) else Modifier),
        contentAlignment = Alignment.Center) {
        val accent = remember(artist.key) { Color(accentArgbFor(artist.key).toInt()) }
        if (artist.picture.isBlank()) Text(artist.name.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Artwork(artist.picture, accent, Modifier.fillMaxSize().padding(ring?.first ?: 0.dp).paperClip(CircleShape).graphicsLayer { alpha = if (artist.picture.isBlank()) 0.35f else 1f }, corner = 0.dp)
    }
}

/** The map before anyone is on it: the coast, and circles where the artists will be. */
@Composable
internal fun MapPlaceholder(modifier: Modifier) {
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val line = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    Canvas(modifier) {
        val middle = Offset(size.width / 2, size.height / 2)
        for (i in 1..3) drawOval(line, Offset(middle.x * (1 - i * 0.31f), middle.y * (1 - i * 0.31f)), androidx.compose.ui.geometry.Size(size.width * i * 0.31f, size.height * i * 0.31f), style = Stroke(1.dp.toPx()))
        PLACEHOLDERS.forEach { (angle, away) ->
            drawCircle(fill, 24.dp.toPx(), Offset(middle.x + cos(angle).toFloat() * middle.x * away, middle.y + sin(angle).toFloat() * middle.y * away))
        }
    }
}

private val PLACEHOLDERS = listOf(0.3 to 0.24f, 2.4 to 0.26f, 4.3 to 0.28f, 1.2 to 0.62f, 3.1 to 0.64f, 5.2 to 0.66f, 0.1 to 0.7f)
