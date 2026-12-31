package com.aurora.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.lights.LightsHeader
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.lights.LocalLightsShown
import com.aurora.music.ui.lights.SnowShape
import com.aurora.music.ui.lights.lightsTarget
import com.aurora.music.ui.theme.LocalGlass
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.auroraBackdrop
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.util.MotionTokens

// what the window draws under everything else: the sky of the page on screen, which runs on behind the title bar, and the ground of the sidebar
@Stable
internal class LightsStage {
    var side by mutableStateOf(0.dp)
    // a see-through panel beside the page takes no sky behind it, its words would be lost in the rays
    var end by mutableStateOf(0.dp)
    // where the pages begin, below the title bar
    var top by mutableIntStateOf(0)
    // the open player lies over all of it
    var covered by mutableStateOf(false)
    // that player is dark in the morning too
    var night by mutableStateOf(false)
    internal val skies = mutableStateListOf<LightsSky>()
}

internal val LocalLightsStage = staticCompositionLocalOf<LightsStage?> { null }

// the sky behind the first item of a page's list
@Stable
internal class LightsSky(val list: LazyListState, val seed: Int?, val curtain: Boolean, val staged: Boolean) {
    var height by mutableIntStateOf(0)
    fun scrolled(): Int = if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset else height * 2
}

// null outside the northern lights theme. seed gives a page folds of its own, null is home's
@Composable
internal fun rememberLightsSky(list: LazyListState, seed: Int?, curtain: Boolean = true): LightsSky? {
    if (!isLightsTheme()) return null
    val stage = LocalLightsStage.current
    val sky = remember(list, seed, curtain, stage) { LightsSky(list, seed, curtain, stage != null) }
    DisposableEffect(stage, sky) {
        stage?.skies?.add(sky)
        onDispose { stage?.skies?.remove(sky) }
    }
    return sky
}

// the list's first item; in a pane, which has no window behind it, it brings its own sky
@Composable
internal fun LightsTop(sky: LightsSky, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (sky.staged) Box(modifier.onSizeChanged { sky.height = it.height }, content = content)
    else LightsHeader(modifier, height = 0.dp, seed = sky.seed, curtain = sky.curtain, content = content)
}

// the head of home in the layouts that keep their own: as it is, on the land under a little sky
@Composable
internal fun LightsHead(sky: LightsSky?, more: Dp = 0.dp, content: @Composable () -> Unit) {
    if (sky == null) return content()
    val window = LocalWindowLayout.current.heightDp.dp
    LightsTop(sky, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = (window * 0.25f).coerceIn(150.dp, 232.dp) + more).padding(bottom = 40.dp), Arrangement.Bottom) { content() }
    }
}

// the top of the night sky, also while the app is light
@Composable
internal fun nightSkyTop(): Color {
    val lights = LocalLights.current
    val night = lightsTarget(LocalUiPrefs.current.lights, lights.cover, dark = true, amoled = false)
    return Color((lights.scheme?.takeIf { it.dark } ?: night).skyTop)
}

@Composable
internal fun LightsBackground(stage: LightsStage, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    // the open player leaves only the strip of the title bar, which then carries on its sky
    val lights = LocalLights.current
    val out = animateFloatAsState(if (stage.covered) 0f else 1f, Motion.state(MotionTokens.STANDARD), label = "lightsOut")
    Box(modifier.fillMaxSize().auroraBackdrop()) {
        CompositionLocalProvider(LocalLightsShown provides { !stage.covered }) {
            val sky = stage.skies.lastOrNull { it.height > 0 }
            if (sky != null) key(sky) {
                val shown = remember { Animatable(0f) }
                LaunchedEffect(sky) { shown.animateTo(1f, Motion.enter()) }
                val tall = with(density) { (stage.top + sky.height).toDp() }
                Box(Modifier.fillMaxSize().padding(start = stage.side, end = stage.end).graphicsLayer {
                    // the last of a sky that scrolls away melts into the page
                    val left = (stage.top + sky.height - sky.scrolled()).toDp()
                    alpha = shown.value * out.value * ((left - 84.dp) / 130.dp).coerceIn(0f, 1f)
                }) {
                    LightsHeader(Modifier.offset { IntOffset(0, -sky.scrolled()) }, height = tall, seed = sky.seed, curtain = sky.curtain)
                }
            }
        }
        // raised like the snow, and one with the ground before the dock begins
        if (stage.side > 0.dp) Spacer(Modifier.fillMaxHeight().width(stage.side).graphicsLayer { alpha = out.value }.drawBehind {
            val foot = (size.height - 160.dp.toPx()).coerceAtLeast(1f)
            drawRect(Brush.verticalGradient(listOf(colors.surfaceContainerLow, colors.background), startY = (foot - 100.dp.toPx()).coerceAtLeast(0f), endY = foot))
        })
        val night = nightSkyTop()
        Spacer(Modifier.fillMaxSize().drawBehind {
            val top = if (stage.night) night else lights.scheme?.skyTop?.let(::Color) ?: return@drawBehind
            if (out.value < 1f) drawRect(top, size = Size(size.width, stage.top.toFloat()), alpha = 1f - out.value)
        })
    }
}

// a name in the sky is as large as its length allows
@Composable
internal fun lightsTitle(text: String, room: Dp = Dp.Infinity): TextStyle = MaterialTheme.typography.displayLarge.let { base ->
    val by = (1f + 0.4f * ((34 - text.length) / 16f).coerceIn(0f, 1f)).coerceAtMost((room.value / (text.length.coerceAtLeast(1) * base.fontSize.value * 0.56f)).coerceAtLeast(0.8f))
    base.copy(fontSize = base.fontSize * by, lineHeight = base.lineHeight * by, letterSpacing = if (base.letterSpacing.isSpecified) base.letterSpacing * by else base.letterSpacing)
}

internal val LightsFade = 28.dp

// the foot of the window: the ground, which the page above fades into, and the hill that carries the keys
@Composable
internal fun Modifier.lightsFoot(hill: Dp? = null): Modifier {
    val colors = MaterialTheme.colorScheme
    val glass = LocalGlass.current
    val fill = if (glass) colors.surfaceContainerHigh else colors.surfaceContainerLow
    val shape = remember { SnowShape(2) }
    return drawWithCache {
        val tall = hill?.toPx() ?: size.height
        val snow = shape.createOutline(Size(size.width, tall), layoutDirection, this)
        onDrawBehind {
            if (!glass) {
                val fade = LightsFade.toPx()
                drawRect(Brush.verticalGradient(listOf(colors.background.copy(alpha = 0f), colors.background), startY = -fade, endY = 0f), Offset(0f, -fade), Size(size.width, fade))
                drawRect(colors.background)
            }
            translate(top = size.height - tall) { drawOutline(snow, fill) }
        }
    }
}
