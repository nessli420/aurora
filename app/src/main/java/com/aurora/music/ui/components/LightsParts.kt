package com.aurora.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.zIndex
import com.aurora.music.data.ProfileAppearance
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.lights.LightsHeader
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.isLightsTheme

// how a curtain that seeks sits in its page: [side] is the page's margin it runs over, [soft] fades its ends where they aren't the screen's
internal class LightsPlace(val height: Dp, val side: Dp = 0.dp, val soft: Boolean = false) {
    // the knob needs room at both ends
    val inset: Dp get() = side.coerceAtLeast(10.dp)
}

// wider than its place by [side] at both ends, for pictures that run to the edge of a padded page
internal fun Modifier.bleed(side: Dp): Modifier = if (side == 0.dp) this else layout { measurable, room ->
    val extra = side.roundToPx()
    val width = room.maxWidth + 2 * extra
    val placed = measurable.measure(room.copy(minWidth = width, maxWidth = width))
    layout(room.maxWidth, placed.height) { placed.place(-extra, 0) }
}

private val RayRise = 60.dp
private val SnowTail = 96.dp

// fades a picture's ends into the page; the layer is larger than the place by what the picture draws [over] and [under] it
private fun Modifier.softEnds(over: Dp = 0.dp, under: Dp = 0.dp): Modifier = layout { measurable, room ->
    val top = over.roundToPx()
    val more = top + under.roundToPx()
    val placed = measurable.measure(room.offset(vertical = more))
    layout(placed.width, placed.height - more) { placed.place(0, -top) }
}.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val end = (32.dp.toPx() / size.width).coerceAtMost(.5f)
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, end to Color.Black, 1f - end to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}.padding(top = over, bottom = under)

// the song runs the way the reader reads
@Composable
internal fun Modifier.readingWay(): Modifier = if (LocalLayoutDirection.current == LayoutDirection.Rtl) graphicsLayer { scaleX = -1f } else this

@Composable
internal fun Modifier.curtainPlace(place: LightsPlace): Modifier = bleed(place.side).then(if (place.soft) Modifier.softEnds(over = RayRise) else Modifier).readingWay()

// under what stands above it, since the rays rise that far
@Composable
internal fun Modifier.underTitles(): Modifier = if (isLightsTheme()) zIndex(-1f) else this

// the accent as text anywhere on the sky
@Composable
internal fun skyAccent(): Color {
    val colors = MaterialTheme.colorScheme
    return LocalLights.current.scheme?.takeIf { it.dark == colors.onBackground.luminance() > .5f }?.let { Color(it.accentOnSky) } ?: colors.secondary
}

// a page's lit top; [least] is its height on a phone, a wide one is as high as the desktop's. beside a rail its ends fade into the page
@Composable
internal fun LitTop(modifier: Modifier = Modifier, least: Dp = 276.dp, seed: Int? = null, curtain: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val soft = LocalWindowLayout.current.useNavigationRail
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val height = if (maxWidth >= 600.dp && least >= 276.dp) 352.dp else least
        LightsHeader(Modifier.matchParentSize().then(if (soft) Modifier.softEnds(under = SnowTail) else Modifier), height, seed, curtain)
        Box(Modifier.fillMaxWidth().heightIn(min = height), content = content)
    }
}

// home's folds, or only sky and land when its lights are switched off
@Composable
internal fun HomeTop(modifier: Modifier = Modifier, least: Dp = 276.dp, content: @Composable BoxScope.() -> Unit) =
    LitTop(modifier, least, curtain = LocalUiPrefs.current.lights.onHome, content = content)

// the open sky between a page's buttons and its first words; the folds hang lower in a tall top
internal val OpenSky = 76.dp
internal val TallSky = 104.dp

// "good evening, alex" with the comma the language writes; a profile nobody named isn't greeted by its stand-in
internal fun named(greeting: String, name: String): String = if (name.isBlank() || name == ProfileAppearance().name) greeting else greeting + when (AppStrings.locale.language) {
    "ar", "ur" -> "، "
    "zh" -> "，"
    "ja" -> "、"
    else -> ", "
} + name.trim()

@Composable
internal fun AuroraMark(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface, size: Dp = 30.dp) {
    val path = remember { PathParser().parsePathString(AURORA_MARK).toPath() }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 64f
        scale(k, k, androidx.compose.ui.geometry.Offset.Zero) { drawPath(path, color, style = Stroke(8f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}
