package com.aurora.music.playback.engine

import kotlin.math.*

/** the filter over past rounding errors that leaves the least audible noise at a sample rate. */
internal object NoiseCurve {
    const val ORDER = 9
    // from here on there is room for the noise above what is heard
    const val ULTRASONIC_RATE = 64_000
    private const val HEARD_HZ = 20_000.0
    private const val BINS = 1024
    // the quietest tone that is heard, iso 226 and iso 389-7, in dB spl
    private val hertz = doubleArrayOf(20.0, 50.0, 100.0, 250.0, 500.0, 1_000.0, 1_600.0, 2_500.0, 3_150.0, 4_000.0, 5_000.0, 6_300.0, 8_000.0,
        10_000.0, 12_500.0, 14_000.0, 16_000.0, 18_000.0)
    private val levels = doubleArrayOf(78.5, 44.0, 26.5, 11.4, 4.4, 2.4, 1.7, -4.2, -6.0, -5.4, -1.5, 6.0, 12.6, 13.9, 12.3, 18.4, 40.2, 70.4)
    private val kept = HashMap<Int, DoubleArray>()

    fun of(sampleRate: Int): DoubleArray = synchronized(kept) { kept.getOrPut(sampleRate) { design(sampleRate) } }

    // linear prediction: of all filters of this length it leaves the least weighted noise, and it is always stable
    private fun design(sampleRate: Int): DoubleArray {
        val correlation = DoubleArray(ORDER + 1)
        // a deeper weight clears more noise and adds more of it elsewhere, this keeps the sum near 13 dB
        val depth = if (sampleRate < ULTRASONIC_RATE) 40.0 else 35 + 17 * log2(sampleRate / 96_000.0)
        for (bin in 0 until BINS) {
            val angle = PI * (bin + .5) / BINS
            val frequency = angle / PI * sampleRate / 2
            val down = if (sampleRate >= ULTRASONIC_RATE) if (frequency <= HEARD_HZ) 0.0 else depth
                else min(threshold(frequency) - levels.min(), depth)
            val weight = 10.0.pow(-down / 10)
            for (lag in 0..ORDER) correlation[lag] += weight * cos(lag * angle)
        }
        val filter = DoubleArray(ORDER)
        var left = correlation[0]
        for (order in 0 until ORDER) {
            var sum = correlation[order + 1]
            for (i in 0 until order) sum += filter[i] * correlation[order - i]
            val step = -sum / left
            val before = filter.copyOf()
            for (i in 0 until order) filter[i] += step * before[order - 1 - i]
            filter[order] = step
            left *= 1 - step * step
        }
        return filter
    }

    private fun threshold(frequency: Double): Double {
        val next = hertz.indexOfFirst { it >= frequency }
        if (next < 0) return levels.last()
        if (next == 0) return levels.first()
        val part = ln(frequency / hertz[next - 1]) / ln(hertz[next] / hertz[next - 1])
        return levels[next - 1] + (levels[next] - levels[next - 1]) * part
    }
}
