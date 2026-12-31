package com.aurora.music.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsColors
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsScheme
import com.aurora.music.lights.skyStops
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.lights.grain
import com.aurora.music.ui.lights.lightsTarget
import com.aurora.music.ui.lights.plainScheme

@Composable
@ReadOnlyComposable
fun isLightsTheme(): Boolean = LocalUiPrefs.current.themeStyle == ThemeStyle.LIGHTS

private fun Color.against(other: Color): Float = (maxOf(luminance(), other.luminance()) + .05f) / (minOf(luminance(), other.luminance()) + .05f)

// the roles of the northern lights. secondary is the accent as text, readable on the ground and all containers
internal fun LightsScheme.colorScheme(): ColorScheme {
    val text = Color(accentText)
    val fill = Color(accent)
    val high = Color(containerHigh)
    // the app also writes with primary, so a fill too close to the ground and the panels gives way to the text tone
    val primary = if (fill.against(Color(ground)) >= 4.5f && fill.against(Color(containerLow)) >= 4.5f) fill else text
    val onPrimary = Color(onAccent).let { if (primary.against(it) >= 4.5f) it else if (primary.luminance() > .179f) Color.Black else Color.White }
    val onText = Color(onAccent).let { if (text.against(it) >= 4.5f) it else if (text.luminance() > .179f) Color.Black else Color.White }
    val ink = Color(ink)
    val room = Color(ground)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = Color(accentContainer), onPrimaryContainer = Color(onAccentContainer),
        secondary = text, onSecondary = onText,
        secondaryContainer = Color(accentContainer), onSecondaryContainer = Color(onAccentContainer),
        // green and teal stay in the sky, so gradients from primary to tertiary read as one tone
        tertiary = text, onTertiary = onText,
        tertiaryContainer = Color(accentContainer), onTertiaryContainer = Color(onAccentContainer),
        background = room, onBackground = ink,
        surface = Color(containerLow), onSurface = ink,
        surfaceVariant = Color(container), onSurfaceVariant = Color(inkSoft),
        surfaceContainerLowest = room, surfaceContainerLow = Color(containerLow),
        surfaceContainer = Color(container), surfaceContainerHigh = high, surfaceContainerHighest = lerp(high, ink, .05f),
        surfaceBright = high, surfaceDim = room, surfaceTint = primary,
        outline = Color(outline), outlineVariant = Color(line),
        inverseSurface = ink, inverseOnSurface = room,
        inversePrimary = lerp(fill, if (dark) Color.Black else Color.White, if (dark) .35f else .45f),
        // further from the rose than material's own, so a warning isn't taken for an accent
        error = if (dark) Color(0xFFFF7A5C) else Color(0xFFA8320F), onError = if (dark) Color(0xFF2A0B02) else Color.White,
    )
}

// for previews of the theme outside of it
internal fun lightsPreviewColors(dark: Boolean): ColorScheme = LightsColors.palette(LightsPalette.AURORA, dark).colorScheme()

// the player follows its own cover where the app's colours don't already come from it
@Composable
internal fun lightsPlayerColors(artworkUrl: String, appColors: ColorScheme): ColorScheme {
    val prefs = LocalUiPrefs.current
    if (prefs.lights.colorSource != LightsColorSource.COVER || artworkUrl == LocalLights.current.cover) return appColors
    val dark = appColors.onBackground.luminance() > .5f
    val scheme = lightsTarget(prefs.lights, artworkUrl, dark, prefs.themeMode == ThemeMode.AMOLED)
    return remember(scheme) { scheme.colorScheme() }
}

// a breath of sky over the top of every page, the rest is plain ground. the curtain belongs to the pages' headers
internal fun Density.lightsBackdrop(scheme: LightsScheme, ground: Color): DrawScope.() -> Unit {
    val deep = 260.dp.toPx()
    val sky = scheme.sky
    val stops = scheme.skyStops
    val brush = Brush.verticalGradient(*Array(sky.size) { stops[it] to lerp(Color(sky[it]), ground, (.35f + .65f * stops[it]).coerceAtMost(1f)) }, endY = deep)
    // a see-through window keeps what is behind it
    return { if (ground.alpha == 1f) Size(size.width, minOf(deep, size.height)).let { drawRect(brush, size = it); drawRect(grain, size = it) } }
}

@Composable
internal fun rememberBackdropLights(): LightsScheme {
    val dark = MaterialTheme.colorScheme.onBackground.luminance() > .5f
    val lights = LocalLights.current
    return lights.scheme?.takeIf { it.dark == dark } ?: plainScheme(lights, dark)
}
