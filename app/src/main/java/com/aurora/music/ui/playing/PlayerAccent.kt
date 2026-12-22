package com.aurora.music.ui.playing

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.aurora.music.ui.theme.readableAccent

/**
 * The cover's colour for whatever is switched on in the player. A cover without much colour of its own
 * can't tell on from off by hue, so there on has to be clearly stronger than the ink of what is off.
 */
internal fun playerAccent(cover: Color, scheme: ColorScheme, dark: Boolean): Color {
    if (cover.spread >= 0.4f && contrast(cover, scheme.background) >= 3f) return cover
    val accent = readableAccent(cover, dark)
    if (accent.spread >= 0.12f) return accent
    val ink = if (dark) Color.White else Color.Black
    val enough = 1.7f * contrast(scheme.onSurfaceVariant, scheme.background)
    return (0..20).firstNotNullOfOrNull { step -> lerp(accent, ink, step / 20f).takeIf { contrast(it, scheme.background) >= enough } } ?: ink
}

/** The cover as it is, for a wash behind the controls; the paper theme has none. */
internal val ColorScheme.cover: Color get() = surfaceTint.takeIf { it.alpha > 0f } ?: primary

/** For controls over a picture or a video, which is dark in every theme. */
internal fun ColorScheme.overPicture(): ColorScheme {
    val dark = copy(background = Color.Black, onSurface = Color.White, onBackground = Color.White, onSurfaceVariant = Color(0xFFC7C7C7))
    val accent = playerAccent(cover, dark, dark = true)
    return if (accent == primary) this else copy(primary = accent, onPrimary = if (accent.luminance() > 0.179f) Color.Black else Color.White)
}

private val Color.spread: Float get() = maxOf(red, green, blue) - minOf(red, green, blue)

internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance() + 0.05f
    val y = b.luminance() + 0.05f
    return maxOf(x, y) / minOf(x, y)
}
