package com.aurora.music.ui.lights

import com.aurora.music.lights.LightsRays
import com.aurora.music.lights.LightsScheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

// both rays side by side with soft edges, the hem at the bottom; the low one is for small pictures, where a tall one would flicker
internal object RayTexture {
    const val WIDTH = 32
    const val HIGH = LightsScheme.RAY_STEPS
    const val LOW = 64
    const val LOW_UNDER = 140f
    const val GRAIN = 128
    // the soft outline looks thinner than it is, so rays are drawn wider and a little fainter
    const val SPREAD = 1.3f
    const val FAINT = .9f

    fun pixels(scheme: LightsScheme, low: Boolean): IntArray {
        val rows = if (low) LOW else HIGH
        val half = WIDTH / 2
        return IntArray(WIDTH * rows) { i ->
            val argb = row(if (i % WIDTH < half) scheme.main else scheme.second, rows - 1 - i / WIDTH, HIGH / rows)
            val alpha = (argb ushr 24) * across((i % half) / (half - 1f))
            (argb and 0xFFFFFF) or ((alpha + .5f).toInt() shl 24)
        }
    }

    // the mean of a few steps, weighted by how much of each is seen
    private fun row(ramp: IntArray, at: Int, steps: Int): Int {
        if (steps == 1) return ramp[at]
        var a = 0; var r = 0; var g = 0; var b = 0
        for (i in at * steps until (at + 1) * steps) { val c = ramp[i]; val k = c ushr 24; a += k; r += (c shr 16 and 255) * k; g += (c shr 8 and 255) * k; b += (c and 255) * k }
        return if (a == 0) 0 else (a / steps shl 24) or (r / a shl 16) or (g / a shl 8) or (b / a)
    }

    // rays of this outline add up to an even light, so a row of them shows no comb
    private fun across(x: Float): Float = sin(PI * x).toFloat().let { it * it }

    // a square of faint light and dark specks, which hides the steps in a long gradient
    fun grain(): IntArray = java.util.Random(7).let { r -> IntArray(GRAIN * GRAIN) { (if (r.nextBoolean()) 0xFFFFFF else 0) or (r.nextInt(4) shl 24) } }
}

// the corners of all rays, filled again for each picture. skia on the desktop takes whole arrays, so there is one set for each 256 pieces and its end stays empty
internal class RayMesh private constructor(val quads: Int) {
    val places = FloatArray(quads * 8)
    val texture = FloatArray(quads * 8)
    val colors = IntArray(quads * 4)
    val indices = ShortArray(quads * 6) { i -> (i / 6 * 4 + CORNERS[i % 6]).toShort() }
    private var used = 0

    private fun piece(rays: LightsRays, i: Int, from: Float, to: Float, high: Float, alpha: Float) {
        val argb = ((alpha * RayTexture.FAINT * 255 + .5f).toInt() shl 24) or 0xFFFFFF
        if (argb ushr 24 == 0) return
        val q = used++
        val half = rays.width[i] / 2 * RayTexture.SPREAD
        val x = rays.x[i]; val topX = rays.topX[i]; val hem = rays.hem[i]; val top = rays.top[i]
        val p = q * 8
        places[p] = x - half; places[p + 1] = hem; places[p + 2] = x + half; places[p + 3] = hem
        places[p + 4] = topX + half; places[p + 5] = top; places[p + 6] = topX - half; places[p + 7] = top
        texture[p] = from; texture[p + 1] = high; texture[p + 2] = to; texture[p + 3] = high
        texture[p + 4] = to; texture[p + 5] = 0f; texture[p + 6] = from; texture[p + 7] = 0f
        for (k in 0..3) colors[q * 4 + k] = argb
    }

    private fun load(rays: LightsRays, high: Float) {
        val before = used
        used = 0
        val half = RayTexture.WIDTH / 2f
        for (i in 0 until rays.count) {
            val second = rays.second[i]
            if (second < .98f) piece(rays, i, .5f, half - .5f, high, rays.light[i] * (1 - second))
            if (second > .02f) piece(rays, i, half + .5f, RayTexture.WIDTH - .5f, high, rays.light[i] * second)
        }
        if (used < before) places.fill(0f, used * 8, before * 8)
    }

    companion object {
        private val CORNERS = intArrayOf(0, 1, 2, 0, 2, 3)
        private const val STEP = 256
        private val sizes = arrayOfNulls<RayMesh>(17)

        fun fill(rays: LightsRays, high: Float): RayMesh {
            var n = 0
            for (i in 0 until rays.count) { if (rays.second[i] < .98f) n++; if (rays.second[i] > .02f) n++ }
            val at = (n + STEP - 1) / STEP
            return (sizes[at] ?: RayMesh(at.coerceAtLeast(1) * STEP).also { sizes[at] = it }).apply { load(rays, high) }
        }

        fun tallest(rays: LightsRays): Float {
            var most = 0f
            for (i in 0 until rays.count) most = maxOf(most, abs(rays.hem[i] - rays.top[i]))
            return most
        }
    }
}
