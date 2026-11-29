package com.aurora.music.ui.screens.detail

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal fun Modifier.detailHeaderGlow(accent: Color): Modifier = drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawBehind {}
    val radius = size.height / 2f
    val stretch = size.width / size.height
    val glow = Brush.radialGradient(
        0f to accent.copy(alpha = 0.31f),
        0.4f to accent.copy(alpha = 0.26f),
        0.76f to accent.copy(alpha = 0.10f),
        1f to accent.copy(alpha = 0f),
        center = Offset(size.width / 2f, radius), radius = radius,
    )
    onDrawBehind {
        scale(scaleX = stretch, scaleY = 1f) { drawCircle(glow, radius) }
    }
}

// Mask just the banner art and its contrast scrim so translucent themes show through
// and navigation buttons and text keep their full opacity.
internal fun Modifier.detailArtworkFade(): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    if (size.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
    val side = (20.dp.toPx() / size.width).coerceAtMost(0.15f)
    val top = (18.dp.toPx() / size.height).coerceAtMost(0.12f)
    val clear = Color.Transparent
    val soft = Color.White.copy(alpha = 0.08f)
    val horizontal = Brush.horizontalGradient(
        0f to clear, side * 0.25f to soft, side to Color.White,
        1f - side to Color.White, 1f - side * 0.25f to soft, 1f to clear,
    )
    val vertical = Brush.verticalGradient(
        0f to clear, top * 0.25f to soft, top to Color.White, 0.30f to Color.White, 0.42f to Color.White.copy(alpha = 0.9f),
        0.74f to Color.White.copy(alpha = 0.28f), 1f to clear,
    )
    onDrawWithContent {
        drawContent()
        drawRect(horizontal, blendMode = BlendMode.DstIn)
        drawRect(vertical, blendMode = BlendMode.DstIn)
    }
}
