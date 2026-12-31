package com.aurora.music.lights

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// one picture's rays in the caller's pixels, filled anew for every frame without allocating
class LightsRays {
    // draw 0 until count in this order; each ray stands on (x, hem) and ends at (topX, top)
    var count = 0; internal set
    var x = NONE; private set
    var hem = NONE; private set
    var topX = NONE; private set
    var top = NONE; private set
    var width = NONE; private set
    // 0..1: how bright, and how much of that the second ray has
    var light = NONE; private set
    var second = NONE; private set
    // the line along the hem; played is the point the song has reached, or 0
    var lineCount = 0; internal set
    var played = 0; internal set
    var lineX = NONE; private set
    var lineY = NONE; private set

    internal fun clear() { count = 0; lineCount = 0; played = 0 }

    internal fun room(rays: Int, line: Int) {
        if (x.size < rays) {
            x = FloatArray(rays); hem = FloatArray(rays); topX = FloatArray(rays); top = FloatArray(rays); width = FloatArray(rays); light = FloatArray(rays); second = FloatArray(rays)
        }
        if (lineX.size < line) { lineX = FloatArray(line); lineY = FloatArray(line) }
    }

    internal fun ray(atX: Float, atHem: Float, tall: Float, wide: Float, bright: Float, other: Float, lean: Float = 0f) {
        if (!(bright >= .004f)) return
        val i = count++
        x[i] = atX; hem[i] = atHem; topX[i] = atX + lean * tall; top[i] = atHem - tall; width[i] = wide; light[i] = min(1f, bright); second[i] = other
    }

    internal fun point(atX: Float, atY: Float) { lineX[lineCount] = atX; lineY[lineCount++] = atY }

    private companion object { val NONE = FloatArray(0) }
}

// unit is the pixels in one dp, everything else is in pixels
object LightsCurtain {
    // no picture has more rays than this, wider ones get wider rays
    const val MOST_RAYS = 2000
    private const val FRONT = 1300
    private const val BACK = 700
    private const val SEEK = 1200
    private const val TURN = PI * 2

    // the curtain in the sky; hem: the middle of its lower edge, tall: how high its rays are on the whole
    fun sky(out: LightsRays, width: Float, hem: Float, tall: Float, unit: Float, seed: Int, prefs: LightsPrefs, clock: LightsClock, dark: Boolean, back: Boolean = true) {
        out.clear()
        if (!(width >= 1f && tall >= 1f && unit > 0f) || !(width + tall + abs(hem)).isFinite() || !unit.isFinite()) return
        val w = width / unit
        val h = tall / unit * prefs.safeHeight
        val y = hem / unit
        val near = if (w < 412) 1.9f + .6f * ((w - 140) / 272).coerceIn(-.5f, 1f) else 2.5f + min(6f, 2.1f * (w - 412) / 636)
        val far = if (w < 412) 1.6f else 1.6f + min(3f, (w - 412) / 636)
        val step = 1.15f * (w / 412).coerceIn(.52f, 1f)
        out.room(FRONT + BACK, FRONT + 2)
        if (back) ribbon(out, w, y - h * .2f, h * .8f, unit, seed + 7, far, 1.6f, BACK, (if (dark) .2f else .16f) * prefs.safeBrightness, prefs.shape, clock, .7, false)
        ribbon(out, w, y, h, unit, seed, near, step, FRONT, (if (dark) .66f else .78f) * prefs.safeBrightness, prefs.shape, clock, 1.0, true)
    }

    private fun ribbon(out: LightsRays, w: Float, y: Float, h: Float, unit: Float, seed: Int, folds: Float, fine: Float, most: Int, gain: Float, shape: Int, clock: LightsClock, pace: Double, front: Boolean) {
        val straight = shape == LightsShape.VEIL || shape == LightsShape.PILLARS
        val wide = if (straight) 1.06f else 1.24f
        val step = max(if (shape == LightsShape.VEIL) fine * 1.8f else fine, w * wide / most)
        val n = (w * wide / step).roundToInt().coerceIn(1, most)
        val ray = 4.6f * (step / fine) * if (shape == LightsShape.VEIL) 1.9f else 1f
        val t = clock.phase * pace
        val s1 = LightsNoise.at(seed) * TURN
        val s2 = LightsNoise.at(seed + 5) * TURN
        var last = Float.NaN
        for (i in 0 until n) {
            val u = i / n.toFloat()
            val f1 = TURN * folds * u + s1 + t * .05
            val f2 = TURN * folds * 2.35 * u + s2 - t * .08
            val f3 = TURN * .8 * u + s2 + t * .025
            val fold = if (!straight) w * (.19f / folds * sin(f1).toFloat() + .05f / folds * sin(f2).toFloat()) else 0f
            val x = w * ((u - .5f) * wide + .5f) + fold
            val hem = y + h * (.085f * cos(f1 + .7).toFloat() + .035f * cos(f2 + .5).toFloat() + .075f * sin(f3).toFloat())
            val dense = if (last.isNaN()) 1f else (abs(x - last) / step * 2.1f + .1f).coerceIn(0f, 1f)
            last = x
            if (front) out.point(x * unit, hem * unit)
            val along = i * step.toDouble()
            val slow = LightsNoise.noise(along / 120 + t * .05, seed + 3)
            val bunch = LightsNoise.noise(along / 27 - t * .16, seed + 2)
            val thin = LightsNoise.noise(along / 4.2 + t * .35, seed + 1)
            val level = if (front) clock.levels[i * LightsClock.BANDS / n] else 0f
            val lean = (x / w - .5f) * .16f
            val ends = ease(0f, .05f, u) * ease(0f, .05f, 1 - u)
            val loud = (.86f + .4f * level) * gain * ends
            when (shape) {
                LightsShape.VEIL -> out.ray(x * unit, hem * unit, h * (.62f + .34f * bunch) * (.72f + .5f * slow) * (1 + .16f * level) * unit, ray * unit,
                    loud * (.34f + .12f * thin) * (.45f + .6f * bunch) * (.5f + .8f * slow), clock.second(x.toDouble()), lean)
                LightsShape.PILLARS -> {
                    val beam = beam(x + 2000.0 + t * .6, seed)
                    if (beam > 0f) out.ray(x * unit, hem * unit, h * (.6f + .95f * tall(x + 2000.0 + t * .6, seed)) * (.72f + .4f * beam) * (1 + .16f * level) * unit, ray * unit,
                        loud * beam * (.55f + .45f * thin) * (.5f + .8f * slow), clock.second(x.toDouble()), lean)
                }
                else -> out.ray(x * unit, hem * unit, h * (.42f + .5f * bunch + .28f * thin) * (.72f + .5f * slow) * (1 + .16f * level) * unit, ray * unit,
                    loud * dense * (.2f + .8f * thin * thin) * (.3f + .9f * bunch) * (.45f + .85f * slow), clock.second(x.toDouble()), lean)
            }
        }
    }

    // separate beams: one in each stretch of 46 dp, with its own place, width and height
    private fun beam(x: Double, seed: Int): Float {
        val k = (x / 46).toInt()
        val half = 8 + 9 * LightsNoise.at(k * 3 + seed * 57 + 1)
        val middle = 46 * k + half + (46 - 2 * half) * LightsNoise.at(k * 3 + seed * 57)
        val off = abs(x - middle).toFloat() / half
        return if (off >= 1f) 0f else (1 - off * off).let { it * it } * (.35f + .65f * LightsNoise.at(k * 3 + seed * 57 + 2))
    }

    private fun tall(x: Double, seed: Int): Float = LightsNoise.at((x / 46).toInt() * 5 + seed * 57 + 900)

    // the curtain as a seek bar: left and width are the line's, dip how far its hem swings, ray how wide one ray is
    fun seek(out: LightsRays, song: LightsSong, left: Float, width: Float, hem: Float, tall: Float, dip: Float, ray: Float, unit: Float, prefs: LightsPrefs, clock: LightsClock, dark: Boolean, progress: Float = clock.progress) {
        out.clear()
        if (!(width >= 1f && tall >= 1f && unit > 0f && ray > 0f) || !(width + tall + abs(hem) + abs(left) + abs(dip) + ray).isFinite() || !unit.isFinite()) return
        val at = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val w = width / unit
        val h = tall * prefs.safeHeight
        val gain = (if (dark) .95f else 1.1f) * prefs.safeBrightness
        val fine = if (prefs.shape == LightsShape.VEIL) 1.6f else if (w < 600) .8f else 1.1f
        val step = max(fine, w / SEEK)
        val n = (w / step).roundToInt().coerceIn(1, SEEK)
        val wide = ray * (step / fine) * if (prefs.shape == LightsShape.VEIL) 2.4f else 1f
        val seed = song.seed
        val t = clock.phase
        out.room(SEEK + 3, SEEK + 4)
        for (i in 0..n) {
            val u = i / n.toFloat()
            val from = (at - u) * w
            val lit = (from / 2 + .5f).coerceIn(0f, 1f)
            val close = if (from >= -1) exp(-from * from / 900) else 0f
            val spill = if (from < 0) .25f * exp(-from * from / 2000) else 0f
            val level = clock.levels[(LightsNoise.noise(u * 11.0, seed) * (LightsClock.BANDS - .01f)).toInt()]
            val along = i * step.toDouble()
            val thin = LightsNoise.noise(along / 3.4 + t * .22, seed + 1)
            val bunch = LightsNoise.noise(along / 19 - t * .1, seed + 2)
            val x = left + width * song.x(u)
            val body = when (prefs.shape) {
                LightsShape.VEIL -> (.42f + .1f * thin) * (.6f + .5f * bunch)
                LightsShape.PILLARS -> beam(along * 1.6 + 2000, seed) * (.8f + .5f * thin)
                else -> (.16f + .84f * thin * thin) * (.5f + .7f * bunch)
            }
            val bright = (body * (.82f + .45f * level) * (GHOST + spill + (1 - GHOST - spill) * lit) + lit * close * (.3f + .5f * clock.flare)) * gain
            val high = h * (.2f + .72f * song.loudness(u)) * (.6f + .3f * thin + .42f * bunch) * (1 + .2f * level + .25f * close)
            out.ray(x, hem + dip * song.dip(u) + unit, min(h * 1.12f, high), wide, bright, clock.second((x / unit).toDouble()))
        }
        val x = left + width * song.x(at)
        val y = hem + dip * song.dip(at)
        val strong = min(1f, prefs.safeBrightness)
        val other = clock.second((x / unit).toDouble())
        out.ray(x, y, h * (.8f + .3f * song.loudness(at) + .15f * clock.flare), ray * 1.9f, strong, other)
        out.ray(x, y, h * .7f, ray * 1.1f, .9f * strong, other)
        line(out, song, left, width, hem, dip, w, at)
    }

    private const val GHOST = .25f

    // points every 2 dp, and one exactly where the song is
    private fun line(out: LightsRays, song: LightsSong, left: Float, width: Float, hem: Float, dip: Float, w: Float, at: Float) {
        val n = (w / 2).roundToInt().coerceIn(1, SEEK)
        var passed = false
        for (i in 0..n) {
            val u = i / n.toFloat()
            if (!passed && u >= at) {
                passed = true
                out.played = out.lineCount
                out.point(left + width * song.x(at), hem + dip * song.dip(at))
                if (u == at) continue
            }
            out.point(left + width * song.x(u), hem + dip * song.dip(u))
        }
    }

    // the front of a sky mirrored in calm water below shore; hem is then the upper end and top the lower one
    fun reflect(out: LightsRays, sky: LightsRays, shore: Float, unit: Float, clock: LightsClock) {
        out.clear()
        if (sky.count == 0 || !shore.isFinite() || !(unit > 0f)) return
        out.room(sky.x.size, 0)
        for (i in 0 until sky.count) {
            val hem = shore + max(0f, shore - sky.hem[i]) * .3f
            val sway = 2.2f * unit * sin(sky.x[i] / unit * .09 + clock.phase * .5).toFloat()
            out.ray(sky.x[i] + sway, hem, min(-1f, -(sky.hem[i] - sky.top[i]) * .42f), sky.width[i] * 1.5f, sky.light[i] * .3f, sky.second[i], 0f)
        }
    }
}
