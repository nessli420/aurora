package com.aurora.music.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate

private val LoaderEasing = CubicBezierEasing(0.6f, 0f, 0.4f, 1f)

@Composable
fun LottieLoader(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val progress = rememberLoopProgress(3000)
    Canvas(modifier) {
        artboard { unit ->
            val frame = progress.value * 90f
            for (dot in 0 until 3) {
                val pulse = pulse(frame - dot * 10f, LoaderEasing)
                drawCircle(
                    color = color.copy(alpha = color.alpha * (0.3f + 0.7f * pulse)),
                    radius = 13f * (0.8f + 0.4f * pulse) * unit,
                    center = Offset((60f + 40f * dot) * unit, 100f * unit),
                )
            }
        }
    }
}

private fun pulse(frame: Float, easing: Easing): Float = when {
    frame <= 0f || frame >= 30f -> 0f
    frame < 15f -> easing.transform(frame / 15f)
    else -> 1f - easing.transform((frame - 15f) / 15f)
}

private inline fun DrawScope.artboard(draw: DrawScope.(unit: Float) -> Unit) {
    val unit = size.minDimension / 200f
    translate((size.width - 200f * unit) / 2f, (size.height - 200f * unit) / 2f) { draw(unit) }
}

@Composable
private fun rememberLoopProgress(durationMillis: Int): State<Float> {
    val progress = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(durationMillis) {
        val start = progress.floatValue
        val origin = withInfiniteAnimationFrameMillis { it }
        // every frame repaints the whole window, so a small looping icon runs at a capped rate
        while (true) {
            withInfiniteAnimationFrameMillis { progress.floatValue = (start + (it - origin).toFloat() / durationMillis) % 1f }
            delay(33)
        }
    }
    return progress
}
