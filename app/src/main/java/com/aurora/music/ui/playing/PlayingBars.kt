package com.aurora.music.ui.playing

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.aurora.music.ui.theme.isPaperTheme
import kotlin.math.PI
import kotlin.math.sin

private val restingHeights = floatArrayOf(0.25f, 0.55f, 0.85f, 0.65f, 0.35f)
private val beatsPerLoop = intArrayOf(2, 3, 2, 3, 2)

@Composable
internal fun PlayingBars(color: Color, modifier: Modifier = Modifier, animated: Boolean = false) {
    val square = isPaperTheme()
    val phase = if (animated) rememberInfiniteTransition(label = "Playing bars").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1350, easing = LinearEasing)),
        label = "Beat",
    ) else null
    Canvas(modifier) {
        val gap = size.width * 0.075f
        val width = (size.width - gap * (restingHeights.size - 1)) / restingHeights.size
        val radius = if (square) CornerRadius.Zero else CornerRadius(width / 2)
        val time = phase?.value
        for (index in restingHeights.indices) {
            val rest = restingHeights[index]
            val height = size.height * if (time == null) rest else {
                val angle = (beatsPerLoop[index] * time + rest) * (2 * PI).toFloat()
                0.58f + 0.40f * sin(angle)
            }
            drawRoundRect(color, Offset(index * (width + gap), (size.height - height) / 2), Size(width, height), radius)
        }
    }
}
