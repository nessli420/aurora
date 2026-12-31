package com.aurora.music.ui.lights

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import com.aurora.music.lights.LightsRays
import com.aurora.music.lights.LightsScheme
import kotlin.math.abs

internal fun grainImage(): ImageBitmap = Bitmap.createBitmap(RayTexture.grain(), RayTexture.GRAIN, RayTexture.GRAIN, Bitmap.Config.ARGB_8888).asImageBitmap()

// draws all rays of a picture in one call, each a stretched piece of a small texture; only on the main thread
internal class RayPainter(val scheme: LightsScheme) {
    private val images = arrayOfNulls<Bitmap>(2)
    private val paints = arrayOfNulls<Paint>(2)

    fun draw(canvas: Canvas, rays: LightsRays) {
        if (rays.count == 0) return
        val low = if (RayMesh.tallest(rays) < RayTexture.LOW_UNDER) 1 else 0
        val image = images[low] ?: RayTexture.pixels(scheme, low == 1).let { Bitmap.createBitmap(it, RayTexture.WIDTH, it.size / RayTexture.WIDTH, Bitmap.Config.ARGB_8888) }.also { images[low] = it }
        val paint = paints[low] ?: Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (scheme.dark) if (Build.VERSION.SDK_INT >= 29) blendMode = BlendMode.PLUS else xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
            if (Build.VERSION.SDK_INT >= 29) shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }.also { paints[low] = it }
        val native = canvas.nativeCanvas
        if (Build.VERSION.SDK_INT >= 29) {
            val mesh = RayMesh.fill(rays, image.height.toFloat())
            native.drawVertices(android.graphics.Canvas.VertexMode.TRIANGLES, mesh.quads * 8, mesh.places, 0, mesh.texture, 0, mesh.colors, 0, mesh.indices, 0, mesh.quads * 6, paint)
        } else for (i in 0 until rays.count) {
            // graphics cards before android 10 can't take the mesh
            val second = rays.second[i]
            val tall = rays.hem[i] - rays.top[i]
            if (tall == 0f) continue
            native.save()
            native.translate(rays.x[i], rays.hem[i])
            native.skew((rays.x[i] - rays.topX[i]) / tall, 0f)
            // a mirrored ray hangs down
            if (tall < 0) native.scale(1f, -1f)
            val half = rays.width[i] / 2 * RayTexture.SPREAD
            piece.set(-half, -abs(tall), half, 0f)
            for (n in 0..1) {
                val alpha = (rays.light[i] * (if (n == 0) 1 - second else second) * RayTexture.FAINT * 255 + .5f).toInt()
                if (alpha == 0) continue
                from.set(n * RayTexture.WIDTH / 2, 0, (n + 1) * RayTexture.WIDTH / 2, image.height)
                paint.alpha = alpha
                native.drawBitmap(image, from, piece, paint)
            }
            native.restore()
        }
    }

    private companion object {
        val piece = RectF()
        val from = Rect()
    }
}
