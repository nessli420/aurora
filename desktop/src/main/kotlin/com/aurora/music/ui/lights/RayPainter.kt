package com.aurora.music.ui.lights

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.aurora.music.lights.LightsRays
import com.aurora.music.lights.LightsScheme
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.VertexMode

private fun raster(pixels: IntArray, width: Int): Image {
    val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asIntBuffer().put(pixels) }.array()
    return Image.makeRaster(ImageInfo(width, pixels.size / width, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), bytes, width * 4)
}

internal fun grainImage(): ImageBitmap = raster(RayTexture.grain(), RayTexture.GRAIN).toComposeImageBitmap()

// draws all rays of a picture in one call, each a stretched piece of a small texture; only on the main thread
internal class RayPainter(val scheme: LightsScheme) {
    private val paints = arrayOfNulls<Paint>(2)

    fun draw(canvas: Canvas, rays: LightsRays) {
        if (rays.count == 0) return
        val low = if (RayMesh.tallest(rays) < RayTexture.LOW_UNDER) 1 else 0
        val paint = paints[low] ?: Paint().apply {
            shader = raster(RayTexture.pixels(scheme, low == 1), RayTexture.WIDTH).makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR)
            if (scheme.dark) blendMode = BlendMode.PLUS
        }.also { paints[low] = it }
        val mesh = RayMesh.fill(rays, (if (low == 1) RayTexture.LOW else RayTexture.HIGH).toFloat())
        canvas.nativeCanvas.drawVertices(VertexMode.TRIANGLES, mesh.places, mesh.colors, mesh.texture, mesh.indices, BlendMode.MODULATE, paint)
    }
}
