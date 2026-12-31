package com.aurora.music.playback.engine

import kotlin.math.*

/**
 * Second-order filters that follow the analogue curve up to the top of the band instead of being squeezed towards half the
 * sample rate. Numerator and denominator are both found by weighted least squares on the squared magnitude, which is linear in
 * sin2 and cos2 of half the frequency; the squares are then split into the stable, minimum phase polynomials.
 */
internal object MatchedFilter {
    private const val PEAK = 0; private const val LOW_SHELF = 1; private const val HIGH_SHELF = 2
    private const val LOW_PASS = 3; private const val HIGH_PASS = 4; private const val BAND_PASS = 5; private const val NOTCH = 6
    /** share of half the sample rate that is matched: 20 khz at 44.1 khz. */
    private const val TOP = .907
    private const val GOOD_ENOUGH_DB = .01
    private const val ROUNDS = 6
    private const val FLOOR = 1e-6
    private val HOLDS = doubleArrayOf(0.0, 1e-3, 1e-2, 1e-1)

    private data class Key(val type: Int, val hz: Double, val gainDb: Double, val q: Double, val rate: Int)
    private val kept = object : LinkedHashMap<Key, BiquadCoefficients>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, BiquadCoefficients>?) = size > 1024
    }

    /** [compatible] is the bilinear filter, kept where it is just as close or where nothing better is found. */
    fun design(type: Int, frequencyHz: Double, gainDb: Double, q: Double, sampleRate: Int, compatible: BiquadCoefficients): BiquadCoefficients {
        if (type !in PEAK..NOTCH) return compatible
        val key = Key(type, frequencyHz, gainDb, q, sampleRate)
        synchronized(kept) { kept[key] }?.let { return it }
        val made = best(type, 2 * PI * frequencyHz / sampleRate, 10.0.pow(gainDb / 40), q, compatible)
        synchronized(kept) { kept[key] = made }
        return made
    }

    private fun best(type: Int, w0: Double, a: Double, q: Double, compatible: BiquadCoefficients): BiquadCoefficients {
        val grid = grid(w0, q)
        val target = DoubleArray(grid.size) { analogue(type, a, q, grid[it] / w0) }
        // a resonance above the band may stay what it is on paper
        val ceiling = 1.4 * max(1.0, max(target.max(), doubleArrayOf(1 / sqrt(a), 1.0, sqrt(a)).maxOf { around ->
            (-8..8).maxOf { x -> (around * exp(x / (8 * max(q, .5)))).let { if (it * w0 < 1.2 * PI) analogue(type, a, q, it) else 0.0 } } }))
        var error = error(compatible, grid, target, ceiling)
        if (error < GOOD_ENOUGH_DB) return compatible
        var result = compatible
        // a cut is the exact inverse of a boost, and one of the two is always the easier one to fit
        val inverse = when (type) { PEAK, LOW_SHELF -> a < 1; HIGH_SHELF -> a > 1; else -> false }
        for (hold in HOLDS) for (turned in listOf(inverse, !inverse)) {
            if (type > HIGH_SHELF && turned || error < if (hold == 0.0) .1 else .5) continue
            val from = if (turned) 1 / a else a
            fit(type, w0, from, q, grid, if (turned) DoubleArray(target.size) { 1 / target[it] } else target, hold) { b, d ->
                val candidate = if (turned) biquad(d, b) else biquad(b, d)
                if (candidate != null) {
                    val next = error(candidate, grid, target, ceiling)
                    if (next < error) { error = next; result = candidate }
                }
            }
        }
        return result
    }

    private fun fit(type: Int, w0: Double, a: Double, q: Double, w: DoubleArray, h: DoubleArray, hold: Double, found: (DoubleArray, DoubleArray) -> Unit) {
        val shelfOrLow = type <= LOW_PASS
        val dc = if (shelfOrLow) analogue(type, a, q, 0.0) else 0.0
        val floor = h.max() * 1e-5
        val columns = when (type) { HIGH_PASS, NOTCH -> 3; else -> 4 }
        val matrix = Array(columns) { DoubleArray(w.size + 2) }
        val y = DoubleArray(w.size + 2)
        val zero = cos(w0)
        val start = squares(poles(type, a, q, w0))
        var denominator = start
        repeat(ROUNDS) {
            for (i in w.indices) {
                val p1 = sin(w[i] / 2).pow(2); val p0 = 1 - p1; val p2 = 4 * p0 * p1
                val weight = 1 / ((denominator[0] * p0 + denominator[1] * p1 + denominator[2] * p2) * max(h[i], floor))
                matrix[0][i] = (dc - h[i]) * p0 * weight
                matrix[1][i] = -h[i] * p2 * weight
                when (type) {
                    HIGH_PASS -> matrix[2][i] = p1 * p1 * weight
                    NOTCH -> matrix[2][i] = (cos(w[i]) - zero).pow(2) * weight
                    else -> { matrix[2][i] = p1 * weight; matrix[3][i] = p2 * weight }
                }
                y[i] = h[i] * p1 * weight
            }
            // where a pole and a zero can cancel each other the fit has no single answer, so it stays near the start
            for (k in 0..1) {
                val row = w.size + k
                matrix[k][row] = 0.0
                matrix[k][row] = hold * sqrt(matrix[k].sumOf { it * it })
                y[row] = matrix[k][row] * (if (k == 0) start[0] else start[2]) / start[1]
            }
            val x = solve(matrix, y) ?: return
            denominator = doubleArrayOf(x[0], 1.0, x[1])
            val d = split(x[0], 1.0, x[1]) ?: return
            val b = when (type) {
                HIGH_PASS -> if (x[2] > 0) sqrt(x[2]).let { doubleArrayOf(it / 4, -it / 2, it / 4) } else null
                NOTCH -> if (x[2] > 0) sqrt(x[2]).let { doubleArrayOf(it / 2, -it * zero, it / 2) } else null
                // what little is missing at half the sample rate is nothing
                else -> split(dc * x[0], max(0.0, x[2]), x[3])
            }
            if (b != null) found(b, d)
        }
    }

    /** dense over the whole band and around the filter, where a high q hides between two points. */
    private fun grid(w0: Double, q: Double): DoubleArray {
        val top = PI * TOP
        val points = sortedSetOf<Double>()
        for (i in 1..48) { points += top * i / 48; points += top * 300.0.pow((i - 48) / 48.0) }
        for (x in doubleArrayOf(.25, .5, .75, 1.35, 1.75, 2.5, 4.0)) points += w0 * x
        for (x in -6..6) points += w0 * exp(x / (4 * max(q, .5)))
        return points.filter { it > 0 && it <= top }.toDoubleArray()
    }

    /** squared magnitude of the analogue prototype at [x] times its frequency. */
    fun analogue(type: Int, a: Double, q: Double, x: Double): Double {
        val x2 = x * x; val r = sqrt(a)
        fun square(real: Double, imaginary: Double) = real * real + imaginary * imaginary
        return when (type) {
            PEAK -> square(1 - x2, x * a / q) / square(1 - x2, x / (a * q))
            LOW_SHELF -> a * a * square(a - x2, x * r / q) / square(1 - a * x2, x * r / q)
            HIGH_SHELF -> a * a * square(1 - a * x2, x * r / q) / square(a - x2, x * r / q)
            LOW_PASS -> 1 / square(1 - x2, x / q)
            HIGH_PASS -> x2 * x2 / square(1 - x2, x / q)
            BAND_PASS -> square(0.0, x / q) / square(1 - x2, x / q)
            else -> square(1 - x2, 0.0) / square(1 - x2, x / q)
        }
    }

    /** the analogue poles carried over by impulse invariance, only the start of the fit. */
    private fun poles(type: Int, a: Double, q: Double, w0: Double): DoubleArray {
        val (own, damping) = when (type) {
            PEAK -> 1.0 to 1 / (2 * a * q)
            LOW_SHELF -> 1 / sqrt(a) to 1 / (2 * q)
            HIGH_SHELF -> sqrt(a) to 1 / (2 * q)
            else -> 1.0 to 1 / (2 * q)
        }
        val w = w0 * own; val e = exp(-damping * w)
        val a1 = if (damping <= 1) -2 * e * cos(min(sqrt(1 - damping * damping) * w, PI))
            else -(exp((sqrt(damping * damping - 1) - damping) * w) + exp((-sqrt(damping * damping - 1) - damping) * w))
        return doubleArrayOf(1.0, a1, e * e)
    }

    private fun squares(c: DoubleArray) = doubleArrayOf((c[0] + c[1] + c[2]).pow(2), (c[0] - c[1] + c[2]).pow(2), -4 * c[0] * c[2])

    /** the polynomial with its zeros inside the unit circle whose squared magnitude is c0 cos2 + c1 sin2 + 4 c2 sin2 cos2. */
    private fun split(c0: Double, c1: Double, c2: Double): DoubleArray? {
        if (!(c0 >= 0 && c1 >= 0)) return null
        val r0 = sqrt(c0); val r1 = sqrt(c1); val w = (r0 + r1) / 2
        val root = w * w + c2
        // two equal zeros end up a rounding error below zero
        if (!(root >= -1e-9 * w * w)) return null
        val first = (w + sqrt(max(0.0, root))) / 2
        return if (first > 0) doubleArrayOf(first, (r0 - r1) / 2, -c2 / (4 * first)) else null
    }

    private fun biquad(b: DoubleArray, a: DoubleArray): BiquadCoefficients? {
        val scale = 1 / a[0]
        val a1 = a[1] * scale; val a2 = a[2] * scale
        val values = doubleArrayOf(b[0] * scale, b[1] * scale, b[2] * scale, a1, a2)
        // the same distance to the edge in relative terms as a bilinear filter of 1 hz at 768 khz with a q of 1000
        if (values.any { !it.isFinite() } || abs(a2) >= 1 - 1e-9 || 1 + a1 + a2 <= 0 || 1 - a1 + a2 <= 0) return null
        return BiquadCoefficients(values[0], values[1], values[2], a1, a2)
    }

    /** worst distance in db; far below the top a filter need not follow, and above the band it must not stick out. */
    private fun error(c: BiquadCoefficients, w: DoubleArray, target: DoubleArray, ceiling: Double): Double {
        val b = squares(doubleArrayOf(c.b0, c.b1, c.b2)); val a = squares(doubleArrayOf(1.0, c.a1, c.a2))
        fun magnitude(w: Double): Double {
            val p1 = sin(w / 2).pow(2); val p0 = 1 - p1; val p2 = 4 * p0 * p1
            return max(0.0, b[0] * p0 + b[1] * p1 + b[2] * p2) / (a[0] * p0 + a[1] * p1 + a[2] * p2)
        }
        val floor = FLOOR * max(1.0, target.max())
        var worst = 0.0
        for (i in w.indices) worst = max(worst, abs(10 * log10(max(magnitude(w[i]), floor) / max(target[i], floor))))
        val resonance = if (c.a2 > 0) acos((-c.a1 / (2 * sqrt(c.a2))).coerceIn(-1.0, 1.0)) else 0.0
        if (magnitude(resonance) > ceiling) return Double.POSITIVE_INFINITY
        for (i in 1..8) if (magnitude(PI * (TOP + (1 - TOP) * i / 8)) > ceiling) return Double.POSITIVE_INFINITY
        return worst
    }

    /** least squares by orthogonal columns, each one scaled first. */
    private fun solve(columns: Array<DoubleArray>, y: DoubleArray): DoubleArray? {
        val n = columns.size
        val scale = DoubleArray(n) { sqrt(columns[it].sumOf { v -> v * v }) }
        if (scale.any { !(it > 0) || !it.isFinite() }) return null
        val q = Array(n) { c -> DoubleArray(y.size) { columns[c][it] / scale[c] } }
        val r = Array(n) { DoubleArray(n) }; val z = DoubleArray(n); val rest = y.copyOf()
        for (c in 0 until n) {
            val norm = sqrt(q[c].sumOf { it * it })
            if (!(norm > 1e-13)) return null
            r[c][c] = norm
            for (i in y.indices) q[c][i] /= norm
            for (next in c + 1 until n) {
                var dot = 0.0
                for (i in y.indices) dot += q[c][i] * q[next][i]
                r[c][next] = dot
                for (i in y.indices) q[next][i] -= dot * q[c][i]
            }
            var dot = 0.0
            for (i in y.indices) dot += q[c][i] * rest[i]
            z[c] = dot
            for (i in y.indices) rest[i] -= dot * q[c][i]
        }
        for (c in n - 1 downTo 0) {
            for (next in c + 1 until n) z[c] -= r[c][next] * z[next]
            z[c] /= r[c][c]
        }
        return DoubleArray(n) { z[it] / scale[it] }.takeIf { it.all(Double::isFinite) }
    }
}
