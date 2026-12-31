package com.aurora.music.playback.engine

import kotlin.math.*

enum class ResamplerQuality(val label: String) {
    STANDARD("standard filter"), HIGH("high-quality linear-phase filter"), MINIMUM_PHASE("high-quality minimum-phase filter")
}

// the filter for one ratio of rates. nothing changes it, so every converter of that ratio shares one
internal class ResamplerKernel private constructor(val up: Int, val down: Int, quality: ResamplerQuality?) {
    private val shape: Shape = min(1.0, up.toDouble() / down).let { ratio ->
        when (quality) {
            ResamplerQuality.STANDARD -> StandardShape(ratio)
            ResamplerQuality.HIGH -> KaiserShape(ratio, STEEP)
            ResamplerQuality.MINIMUM_PHASE -> MinimumPhaseShape(ratio)
            null -> KaiserShape(ratio, WIDE)
        }
    }
    val ahead = ceil(shape.after).toInt()
    val behind = ceil(shape.before).toInt()
    val taps = behind + ahead + 1
    /** one row for every position the output can have between two source frames, or null where there are too many. */
    val exact: Array<DoubleArray>? = if (up.toLong() * taps > EXACT_VALUES || up > EXACT_ROWS) null else rows(up, 0, up)
    // one row more on each side for the cubic between them
    private val sparse: Array<DoubleArray>? = if (exact == null) rows(SPARSE, -1, SPARSE + 3) else null

    fun between(phase: Int, target: DoubleArray) {
        val rows = checkNotNull(sparse)
        val position = phase.toDouble() / up * SPARSE
        val index = position.toInt()
        val x = position - index
        val a = -x * (x - 1) * (x - 2) / 6; val b = (x + 1) * (x - 1) * (x - 2) / 2
        val c = -(x + 1) * x * (x - 2) / 2; val d = (x + 1) * x * (x - 1) / 6
        val p = rows[index]; val q = rows[index + 1]; val r = rows[index + 2]; val s = rows[index + 3]
        for (tap in target.indices) target[tap] = a * p[tap] + b * q[tap] + c * r[tap] + d * s[tap]
    }

    private fun rows(phases: Int, first: Int, count: Int): Array<DoubleArray> {
        val made = arrayOfNulls<DoubleArray>(count)
        for (i in 0 until count) {
            val mirror = phases - i
            // the filter is even, so the later half of the rows is the first one backwards
            val twin = if (shape.even && first == 0 && mirror in 1 until i) made[mirror] else null
            made[i] = if (twin != null) DoubleArray(taps) { if (it == 0) 0.0 else twin[taps - it] } else DoubleArray(taps) { tap ->
                shape.at(tap - behind - (first + i).toDouble() / phases)
            }.also { row -> val gain = row.sum(); for (tap in row.indices) row[tap] /= gain }
        }
        return Array(count) { checkNotNull(made[it]) }
    }

    // the weight of a source frame that lies x frames after the output frame
    private abstract class Shape(val before: Double, val after: Double, val even: Boolean) { abstract fun at(x: Double): Double }

    private class StandardShape(ratio: Double) : Shape(ceil(32.0 / (ratio * .94)), ceil(32.0 / (ratio * .94)), true) {
        private val cutoff = ratio * .94
        override fun at(x: Double): Double {
            val edge = x / after
            return if (abs(edge) >= 1.0) 0.0 else sinc(cutoff * x) * (.42 + .5 * cos(PI * edge) + .08 * cos(2 * PI * edge))
        }
    }

    private class KaiserShape(private val ratio: Double, private val filter: Kaiser) : Shape(filter.radius / ratio, filter.radius / ratio, true) {
        override fun at(x: Double) = filter.at(x * ratio)
    }

    private class MinimumPhaseShape(private val ratio: Double) : Shape((2 * STEEP.radius - minimum.delay) / ratio, minimum.delay / ratio, false) {
        override fun at(x: Double) = minimum.at(minimum.delay - x * ratio)
    }

    // open up to pass and closed from stop on, both against half of the lower rate
    private class Kaiser(pass: Double, stop: Double) {
        val radius = (ATTENUATION - 7.95) / (14.36 * (stop - pass))
        private val cutoff = (pass + stop) / 2
        fun at(x: Double): Double {
            val edge = x / radius
            return if (abs(edge) >= 1.0) 0.0 else sinc(cutoff * x) * bessel(BETA * BETA / 4 * (1 - edge * edge)) / top
        }
    }

    // the steep filter with all of its ringing moved behind the sound, on a grid of GRID points per frame of the lower rate
    private class MinimumPhase {
        private val points: DoubleArray
        val delay: Double

        init {
            val half = ceil(STEEP.radius * GRID).toInt()
            var size = 2
            while (size < half * 8) size *= 2
            val fft = PrecisionFft(size)
            val real = DoubleArray(size); val imaginary = DoubleArray(size)
            for (i in -half..half) real[i and (size - 1)] = STEEP.at(i.toDouble() / GRID)
            fft.transform(real, imaginary, false)
            val whole = real[0]
            // a floor far under the stop band, as a true zero has no logarithm
            for (i in 0 until size) { val level = real[i] / whole; real[i] = ln(level * level + 1e-18) / 2; imaginary[i] = 0.0 }
            fft.transform(real, imaginary, true)
            for (i in 1 until size / 2) real[i] *= 2.0
            real.fill(0.0, size / 2 + 1, size); imaginary.fill(0.0)
            fft.transform(real, imaginary, false)
            for (i in 0 until size) {
                val level = exp(real[i])
                real[i] = level * cos(imaginary[i]); imaginary[i] = level * sin(imaginary[i])
            }
            fft.transform(real, imaginary, true)
            points = DoubleArray((2 * STEEP.radius * GRID).toInt()) { real[it] }
            // low notes come out where they went in
            var sum = 0.0; var moment = 0.0
            for (i in points.indices) { sum += points[i]; moment += points[i] * i }
            delay = moment / sum / GRID
        }

        fun at(time: Double): Double {
            val position = time * GRID
            val index = floor(position).toInt()
            val x = position - index
            var value = 0.0
            for (i in -2..3) {
                val point = points.getOrElse(index + i) { 0.0 }
                var weight = 1.0
                for (j in -2..3) if (j != i) weight *= (x - j) / (i - j)
                value += point * weight
            }
            return value
        }
    }

    companion object {
        private const val ATTENUATION = 150.0
        private const val BETA = .1102 * (ATTENUATION - 8.7)
        private const val GRID = 64
        private const val SPARSE = 128
        private const val EXACT_ROWS = 1280
        private const val EXACT_VALUES = 600_000L
        private const val KEPT = 6
        private val bessel = DoubleArray(48).also { terms -> terms[0] = 1.0; for (k in 1 until terms.size) terms[k] = terms[k - 1] / (k.toDouble() * k) }
        private val top = bessel(BETA * BETA / 4)
        // flat to 20 khz and closed at 22.05 khz when the lower rate is 44.1 khz
        private val STEEP = Kaiser(20.0 / 22.05, 1.0)
        // between twice the lower rate and a much higher one, where only copies of the music have to go
        private val WIDE = Kaiser(.5, 1.5)
        private val minimum by lazy { MinimumPhase() }
        private val kept = object : LinkedHashMap<Triple<Int, Int, ResamplerQuality?>, ResamplerKernel>(8, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<Int, Int, ResamplerQuality?>, ResamplerKernel>) = size > KEPT
        }

        /** the filters from one rate to the other. Far apart they are two, as the steep one is much cheaper at twice the lower rate. */
        fun chain(sourceRate: Int, targetRate: Int, quality: ResamplerQuality): List<ResamplerKernel> = when {
            quality == ResamplerQuality.STANDARD || maxOf(sourceRate, targetRate) < 3 * minOf(sourceRate, targetRate) -> listOf(of(sourceRate, targetRate, quality))
            sourceRate < targetRate -> listOf(of(1, 2, quality), of(sourceRate * 2, targetRate, null))
            else -> listOf(of(sourceRate, targetRate * 2, null), of(2, 1, quality))
        }

        private fun of(sourceRate: Int, targetRate: Int, quality: ResamplerQuality?): ResamplerKernel {
            val shared = commonRate(sourceRate, targetRate)
            val key = Triple(targetRate / shared, sourceRate / shared, quality)
            return synchronized(kept) { kept.getOrPut(key) { ResamplerKernel(key.first, key.second, quality) } }
        }

        fun commonRate(first: Int, second: Int): Int {
            var a = first; var b = second
            while (b != 0) { val next = a % b; a = b; b = next }
            return a
        }

        private fun sinc(x: Double): Double = if (abs(x) < 1e-14) 1.0 else sin(PI * x) / (PI * x)

        // i0 of twice the root of x
        private fun bessel(x: Double): Double {
            var sum = 0.0
            for (k in bessel.indices.reversed()) sum = sum * x + bessel[k]
            return sum
        }
    }
}
