package com.aurora.music.ui.rating

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.HeartBroken
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.ThemeStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.LocalUiPrefs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val STARS = 5
private const val STEP = 170
private const val POP = 480
private const val LOVE = STARS * STEP + 260
private const val END = LOVE + POP
private val Overshoot = CubicBezierEasing(0.34f, 1.7f, 0.64f, 1f)

// the what's new card: a song gets its five stars, then a love
@Composable
internal fun RatingPreview() {
    val colors = MaterialTheme.colorScheme
    val glow = when (LocalUiPrefs.current.themeStyle) { ThemeStyle.PAPER -> 0f; ThemeStyle.RETRO -> 0.10f; else -> 0.20f }
    val clock = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(shown) { if (shown) clock.animateTo(END.toFloat(), tween(END, 250, LinearEasing)) }
    fun lit(start: Int): () -> Float = { ((clock.value - start) / POP).coerceIn(0f, 1f) }

    // the pager can build a page before it slides in, so the stars wait until half of it is on screen
    Box(Modifier.fillMaxSize().onGloballyPositioned { if (it.boundsInRoot().width >= it.size.width / 2f) shown = true }
        .background(Brush.radialGradient(listOf(colors.primary.copy(alpha = glow), Color.Transparent))),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 328.dp).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SunsetCover()
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("Golden Hour", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Mira Vale", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(STARS) { i -> PoppingIcon(Icons.Filled.Star, Icons.Filled.StarBorder, Modifier.weight(1f).aspectRatio(1f), lit(i * STEP)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val love = lit(LOVE)
                Feeling(R.string.rating_love, FontWeight.SemiBold, love) { PoppingIcon(Icons.Filled.Favorite, Icons.Filled.FavoriteBorder, Modifier.size(20.dp), love, colors.onSurface) }
                Feeling(R.string.rating_hate) { Icon(Icons.Filled.HeartBroken, null, Modifier.size(20.dp), tint = colors.onSurface) }
            }
        }
    }
}

@Composable
private fun SunsetCover() {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(64.dp).clip(MaterialTheme.shapes.medium)) {
        drawRect(Brush.linearGradient(listOf(lerp(accent, Color.White, 0.5f), accent)))
        drawCircle(lerp(accent, Color.Black, 0.72f), size.width * 0.27f, Offset(size.width / 2f, size.height * 0.52f))
        val horizon = size.height * 0.66f
        drawRect(lerp(accent, Color.Black, 0.38f), Offset(0f, horizon), Size(size.width, size.height - horizon))
    }
}

@Composable
private fun RowScope.Feeling(name: Int, weight: FontWeight = FontWeight.Medium, lit: () -> Float = { 0f }, icon: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - lit() }.border(1.dp, colors.onSurfaceVariant.copy(alpha = 0.35f), shape))
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = lit() }.background(colors.primary.copy(alpha = 0.14f), shape)
            .border(1.5.dp, colors.primary, shape))
        Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            icon()
            Text(appString(name), style = MaterialTheme.typography.titleSmall, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// [lit] runs 0..1 while the filled icon springs in and throws a ring and sparks
@Composable
private fun PoppingIcon(filled: ImageVector, outline: ImageVector, modifier: Modifier, lit: () -> Float, unlit: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.drawBehind {
        val t = lit()
        if (t <= 0f || t >= 1f) return@drawBehind
        val fade = colors.primary.copy(alpha = (1f - t) * 0.8f)
        val reach = size.width * (0.26f + 0.29f * Overshoot.transform(t).coerceAtMost(1f))
        drawCircle(fade, reach, style = Stroke(3.dp.toPx() * (1f - t)))
        repeat(STARS) { i ->
            val angle = (2 * PI * (i + 0.5) / STARS - PI / 2).toFloat()
            drawCircle(fade, 2.dp.toPx() * (1f - t), center + Offset(cos(angle), sin(angle)) * (reach * 1.25f))
        }
    }) {
        Icon(outline, null, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - lit() }, tint = unlit)
        Icon(filled, null, Modifier.fillMaxSize().graphicsLayer {
            val t = lit()
            val scale = 0.3f + 0.7f * Overshoot.transform(t)
            alpha = (t * 4f).coerceAtMost(1f)
            scaleX = scale
            scaleY = scale
        }, tint = colors.primary)
    }
}
