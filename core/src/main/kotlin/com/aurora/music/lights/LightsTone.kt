package com.aurora.music.lights

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// a colour in oklch: lightness 0..1, chroma, hue in degrees
internal data class Tone(val l: Double, val c: Double, val h: Double) {
    val a: Double get() = c * cos(h * PI / 180)
    val b: Double get() = c * sin(h * PI / 180)
    fun argb(cut: Boolean = false): Int = oklab(l, a, b, cut)

    companion object {
        fun of(argb: Int): Tone {
            val r = linear(argb shr 16 and 255); val g = linear(argb shr 8 and 255); val b = linear(argb and 255)
            val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
            val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
            val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
            return lab(.2104542553 * l + .793617785 * m - .0040720468 * s, 1.9779984951 * l - 2.428592205 * m + .4505937099 * s,
                .0259040371 * l + .7827717662 * m - .808675766 * s)
        }

        fun lab(l: Double, a: Double, b: Double) = Tone(l, hypot(a, b), turn(atan2(b, a) * 180 / PI))
    }
}

internal fun turn(h: Double): Double = ((h % 360) + 360) % 360

// the short way round from one hue to another, -180..180
internal fun arc(a: Double, b: Double): Double = turn(b - a + 180) - 180

internal fun mix(a: Double, b: Double, k: Double): Double = a + (b - a) * k

internal fun ease(from: Double, to: Double, v: Double): Double = ((v - from) / (to - from)).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

internal fun blend(a: Int, b: Int, k: Double): Int {
    var out = 0
    for (shift in 24 downTo 0 step 8) out = out or (mix((a ushr shift and 255).toDouble(), (b ushr shift and 255).toDouble(), k).roundToInt() shl shift)
    return out
}

// what srgb can't show loses chroma and keeps lightness and hue; cut clips each channel instead, as a browser does
internal fun oklab(l: Double, a: Double, b: Double, cut: Boolean = false): Int {
    if (cut || fits(l, a, b, 1.0)) return pack(l, a, b, 1.0)
    var low = 0.0
    var high = 1.0
    repeat(16) { val mid = (low + high) / 2; if (fits(l, a, b, mid)) low = mid else high = mid }
    return pack(l, a, b, low)
}

private fun red(l: Double, m: Double, s: Double) = 4.0767416621 * l - 3.3077115913 * m + .2309699292 * s
private fun green(l: Double, m: Double, s: Double) = -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s
private fun blue(l: Double, m: Double, s: Double) = -.0041960863 * l - .7034186147 * m + 1.707614701 * s

private inline fun <T> cones(l: Double, a: Double, b: Double, k: Double, use: (Double, Double, Double) -> T): T {
    val x = l + (.3963377774 * a + .2158037573 * b) * k
    val y = l - (.1055613458 * a + .0638541728 * b) * k
    val z = l - (.0894841775 * a + 1.291485548 * b) * k
    return use(x * x * x, y * y * y, z * z * z)
}

private fun fits(l: Double, a: Double, b: Double, k: Double) = cones(l, a, b, k) { x, y, z -> inside(red(x, y, z)) && inside(green(x, y, z)) && inside(blue(x, y, z)) }
private fun inside(v: Double) = v > -.0005 && v < 1.0005

private fun pack(l: Double, a: Double, b: Double, k: Double): Int =
    cones(l, a, b, k) { x, y, z -> (255 shl 24) or (channel(red(x, y, z)) shl 16) or (channel(green(x, y, z)) shl 8) or channel(blue(x, y, z)) }

private fun channel(v: Double): Int {
    val x = v.coerceIn(0.0, 1.0)
    return ((if (x <= .0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - .055) * 255).roundToInt()
}

private fun linear(v: Int): Double = (v / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }

private fun luminance(argb: Int) = .2126 * linear(argb shr 16 and 255) + .7152 * linear(argb shr 8 and 255) + .0722 * linear(argb and 255)

internal fun contrast(a: Int, b: Int): Double {
    val x = luminance(a) + .05
    val y = luminance(b) + .05
    return if (x > y) x / y else y / x
}

// the tone itself where it can be read on every ground, else the nearest lighter or darker one that can
internal fun Tone.readable(lighter: Boolean, grounds: IntArray, atLeast: Double = 4.5, cut: Boolean = false): Int {
    var l = this.l
    while (true) {
        val argb = copy(l = l).argb(cut)
        if (grounds.all { contrast(argb, it) >= atLeast }) return argb
        if (lighter && l >= 1 || !lighter && l <= 0) return if (lighter) -1 else 255 shl 24
        l = (l + if (lighter) .005 else -.005).coerceIn(0.0, 1.0)
    }
}

internal fun hueGap(a: Double, b: Double) = abs(arc(a, b))
