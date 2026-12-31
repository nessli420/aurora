package com.aurora.music.util

import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import com.aurora.music.lights.coverTones
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val dominantColors = LruCache<String, Int>(256)

@Composable
fun rememberDominantColor(url: String, fallback: Color): State<Color> =
    animateColorAsState(rememberDominantTarget(url, fallback).value, tween(450), label = "dominant")

// the resolved colour without the tween, so palette-driven schemes change once per cover
@Composable
fun rememberDominantTarget(url: String, fallback: Color): State<Color> {
    val context = LocalContext.current
    val resolved = remember { mutableStateOf(url.takeIf { it.isNotBlank() }?.let { dominantColors.get(it) }?.let(::Color) ?: fallback) }

    LaunchedEffect(url, fallback) {
        if (url.isBlank()) {
            resolved.value = fallback
            return@LaunchedEffect
        }
        dominantColors.get(url)?.let {
            resolved.value = Color(it)
            return@LaunchedEffect
        }
        val color = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .allowHardware(false)
                    .size(160)
                    .build()
                val result = context.imageLoader.execute(request)
                val bitmap = (result as? SuccessResult)?.drawable
                    ?.let { it as? BitmapDrawable }?.bitmap ?: return@runCatching null
                val palette = Palette.from(bitmap).clearFilters().generate()
                val rgb = palette.vibrantSwatch?.rgb
                    ?: palette.lightVibrantSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
                    ?: palette.mutedSwatch?.rgb
                rgb?.let { boost(Color(it)) }
            }.getOrNull()
        }
        if (color != null) dominantColors.put(url, color.toArgb())
        resolved.value = color ?: fallback
    }
    return resolved
}

private val toneCache = LruCache<String, IntArray>(128)

// up to eight tones of a cover for the northern lights; the last cover's stay until the next is read
@Composable
fun rememberCoverTones(url: String): State<IntArray> {
    val context = LocalContext.current
    val tones = remember { mutableStateOf(url.takeIf { it.isNotBlank() }?.let { toneCache.get(it) } ?: IntArray(0)) }
    LaunchedEffect(url) {
        if (url.isBlank()) return@LaunchedEffect
        tones.value = toneCache.get(url) ?: withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context).data(url).allowHardware(false).size(96).build()
                val bitmap = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@runCatching null
                val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
                coverTones(pixels).also { toneCache.put(url, it) }
            }.getOrNull()
        } ?: IntArray(0)
    }
    return tones
}

private fun boost(c: Color): Color {
    val lum = c.luminance()
    return when {
        lum < 0.12f -> lerp(c, Color.White, 0.30f)
        lum > 0.85f -> lerp(c, Color.Black, 0.22f)
        else -> c
    }
}

private fun lerp(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = 1f,
)
