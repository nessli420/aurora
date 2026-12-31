package com.aurora.music.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.aurora.music.data.AccentMode
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.ui.lights.LightsState
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.lights.rememberLightsScheme
import com.aurora.music.ui.playing.cover
import com.aurora.music.ui.playing.playerAccent
import com.aurora.music.util.rememberDominantTarget

// Android glass draws its effects in individual components; its Material palette is already opaque.
@Composable
internal fun solidColors(): ColorScheme = MaterialTheme.colorScheme

private val DarkColors = darkColorScheme(
    primary = AuroraRose,
    onPrimary = Color.White,
    primaryContainer = AuroraRoseDeep,
    onPrimaryContainer = Color.White,
    secondary = AuroraCoral,
    onSecondary = Color(0xFF2A0E06),
    tertiary = AuroraMagenta,
    onTertiary = Color.White,
    background = DarkBackground,
    onBackground = TextPrimaryDark,
    surface = DarkSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = DarkSurfaceElevated,
    onSurfaceVariant = TextSecondaryDark,
    // sheets take the low roles; left unset they fall back to material's grey-violet
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceElevated,
    surfaceContainerHigh = DarkSurfaceHigh,
    surfaceContainerHighest = DarkSurfaceHigh,
    outline = DarkOutline,
    outlineVariant = DarkOutline,
    // snackbars use the inverse roles
    inverseSurface = TextPrimaryDark,
    inverseOnSurface = DarkBackground,
    error = Color(0xFFFF5470),
)

private val LightColors = lightColorScheme(
    primary = AuroraRoseDeep,
    onPrimary = Color.White,
    primaryContainer = AuroraBlush,
    onPrimaryContainer = TextPrimaryLight,
    secondary = AuroraCoral,
    onSecondary = Color.White,
    tertiary = AuroraMagenta,
    background = LightBackground,
    onBackground = TextPrimaryLight,
    surface = LightSurface,
    onSurface = TextPrimaryLight,
    surfaceVariant = LightSurfaceElevated,
    onSurfaceVariant = TextSecondaryLight,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurfaceElevated,
    surfaceContainerHigh = LightSurfaceElevated,
    outline = LightOutline,
    inverseSurface = TextPrimaryLight,
    inverseOnSurface = LightBackground,
    error = Color(0xFFD11A4B),
)

val LocalUiPrefs = compositionLocalOf { UiPrefs() }

// white as long as it keeps a contrast of 3:1
internal fun onAccent(seed: Color): Color = if (seed.luminance() > 0.3f) Color(0xFF1A1016) else Color.White

private fun ColorScheme.withAccent(seed: Color, dark: Boolean): ColorScheme {
    val on = onAccent(seed)
    return copy(
        primary = seed,
        onPrimary = on,
        primaryContainer = if (dark) lerp(seed, Color.Black, 0.45f) else lerp(seed, Color.White, 0.6f),
        onPrimaryContainer = if (dark) Color.White else lerp(seed, Color.Black, 0.6f),
        secondary = seed,
        onSecondary = on,
        tertiary = if (dark) lerp(seed, Color.White, 0.22f) else lerp(seed, Color.Black, 0.18f),
        onTertiary = on,
        // the snackbar action sits on the inverse surface, so it takes the accent shifted towards that surface's ink
        inversePrimary = if (dark) lerp(seed, Color.Black, 0.3f) else lerp(seed, Color.White, 0.3f),
    )
}

private fun ColorScheme.toAmoled(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF0B0B0B),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0B),
    surfaceContainer = Color(0xFF0B0B0B),
    surfaceContainerHigh = Color(0xFF151515),
    surfaceContainerHighest = Color(0xFF1E1E1E),
)

/** One artwork palette shared by the fullscreen player, queue and player-owned sheets. */
@Composable
fun rememberPlayerColorScheme(artworkUrl: String, fallback: Color): ColorScheme {
    val prefs = LocalUiPrefs.current
    val appColors = MaterialTheme.colorScheme
    if (prefs.themeStyle == ThemeStyle.LIGHTS) return lightsPlayerColors(artworkUrl, appColors)
    // retro, aero and paper own their complete palette, including the player
    if (prefs.themeStyle != ThemeStyle.AURORA && prefs.themeStyle != ThemeStyle.GLASS) return appColors

    val accent by rememberDominantTarget(artworkUrl, fallback)
    val dark = appColors.background.luminance() < 0.5f
    if (prefs.themeStyle == ThemeStyle.GLASS) return remember(accent, dark, prefs.themeMode) {
        styleColorScheme(ThemeStyle.GLASS, dark, playerAccent(accent, styleColorScheme(ThemeStyle.GLASS, dark), dark)).copy(surfaceTint = accent)
            .let { if (prefs.themeMode == ThemeMode.AMOLED) it.toAmoled() else it }
    }
    // a fresh ColorScheme has no equals so rebuilding it every pass defeats skipping under the player
    return remember(accent, dark, prefs.themeMode) { playerColorScheme(accent, dark, prefs.themeMode == ThemeMode.AMOLED) }
}

// for a player that lies on the cover: white on dark in every theme, menus and sheets included
@Composable
internal fun rememberCoverColorScheme(): ColorScheme {
    val cover = MaterialTheme.colorScheme.cover
    return remember(cover) {
        playerColorScheme(cover, dark = true, amoled = false)
            .copy(onSurface = Color.White, onBackground = Color.White, onSurfaceVariant = Color.White.copy(alpha = .76f))
    }
}

private fun playerColorScheme(accent: Color, dark: Boolean, amoled: Boolean): ColorScheme {
    val plain = if (dark) DarkColors else LightColors
    val base = plain.withAccent(playerAccent(accent, plain, dark), dark)
    // Choose the higher-contrast foreground for artwork colors of any brightness.
    fun foreground(color: Color) = if (color.luminance() > 0.179f) Color.Black else Color.White
    val colors = base.copy(
        onPrimary = foreground(base.primary),
        onPrimaryContainer = foreground(base.primaryContainer),
        onSecondary = foreground(base.secondary),
        secondaryContainer = base.primaryContainer,
        onSecondaryContainer = foreground(base.primaryContainer),
        onTertiary = foreground(base.tertiary),
        tertiaryContainer = base.primaryContainer,
        onTertiaryContainer = foreground(base.primaryContainer),
        surfaceTint = accent,
        inversePrimary = accent,
    )
    return if (amoled) colors.toAmoled() else colors
}

@Composable
fun UiPrefs.useDarkTheme(): Boolean {
    val systemDark = isSystemInDarkTheme()
    // paper only comes in light, like the website's paper edition
    if (themeStyle == ThemeStyle.PAPER) return false
    return when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
        else -> systemDark
    }
}

internal fun UiPrefs.accentSeed(context: android.content.Context, dark: Boolean): Color = when {
    accentMode == AccentMode.MATERIAL_YOU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
        (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
    accentMode == AccentMode.CUSTOM -> Color(accentColor.toInt())
    else -> AccentPresets.getOrElse(accentPreset) { AccentPresets[0] }.seed
}

@Composable
fun AuroraTheme(
    uiPrefs: UiPrefs = UiPrefs(),
    content: @Composable () -> Unit,
) {
    val useDark = uiPrefs.useDarkTheme()
    val amoled = uiPrefs.themeMode == ThemeMode.AMOLED && uiPrefs.themeStyle != ThemeStyle.PAPER
    val context = LocalContext.current
    val lights = remember { LightsState() }
    val northern = if (uiPrefs.themeStyle == ThemeStyle.LIGHTS) rememberLightsScheme(lights, uiPrefs.lights, useDark, amoled) else null

    // a fresh ColorScheme has no equals, so rebuilding it on any prefs change would invalidate the whole tree
    val colors = remember(useDark, amoled, uiPrefs.themeStyle, uiPrefs.accentMode, uiPrefs.accentColor, uiPrefs.accentPreset, northern) {
        if (northern != null) return@remember northern.colorScheme()
        val materialYou = uiPrefs.accentMode == AccentMode.MATERIAL_YOU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val scheme = when {
            // liquid glass keeps its own surfaces and takes the chosen accent
            uiPrefs.themeStyle == ThemeStyle.GLASS -> styleColorScheme(ThemeStyle.GLASS, useDark, uiPrefs.accentSeed(context, useDark))
            uiPrefs.themeStyle != ThemeStyle.AURORA -> styleColorScheme(uiPrefs.themeStyle, useDark)
            materialYou -> if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            else -> (if (useDark) DarkColors else LightColors).withAccent(uiPrefs.accentSeed(context, useDark), useDark)
        }
        if (amoled) scheme.toAmoled() else scheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !useDark
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !useDark
        }
    }
    MaterialTheme(
        colorScheme = colors,
        typography = auroraTypography(uiPrefs.fontScale, uiPrefs.themeStyle, uiPrefs.typeface),
        shapes = auroraShapes(uiPrefs.cornerStyle, uiPrefs.themeStyle),
    ) {
        // content renders outside any m3 surface so set default content color else text falls back to black
        CompositionLocalProvider(
            LocalContentColor provides colors.onBackground,
            LocalUiPrefs provides uiPrefs,
            LocalLights provides lights,
            content = content,
        )
    }
}
