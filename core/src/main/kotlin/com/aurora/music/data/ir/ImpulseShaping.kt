package com.aurora.music.data.ir

import com.aurora.music.playback.engine.RealFft
import kotlin.math.*

/** what a prepared copy gets besides its trim. All paths are treated alike, so they still belong together. */
internal object ImpulseShaping {
    private const val FADE_IN_SEC = 0.001
    private const val FADE_OUT_SEC = 0.01
    private const val DIRECT = 0.1
    private const val ARRIVED = 0.2

    /** takes the edge off where [trimmed] was cut out of [source] from [start] on. The direct sound is left alone. */
    fun soften(source: List<DoubleArray>, trimmed: List<DoubleArray>, start: Int, rate: Int) {
        val size = trimmed.first().size; val length = source.first().size
        var peak = 0.0; var place = 0
        for (path in source) for (i in path.indices) if (abs(path[i]) > peak) { peak = abs(path[i]); place = i }
        if (peak == 0.0) return
        // without the direct sound the whole cut is in the middle of the room
        val direct = (place - start).takeIf { it in 0 until size }
        if (start > 0) {
            val onset = if (direct == null) size else (0..direct).first { i -> trimmed.any { abs(it[i]) >= peak * DIRECT } }
            val frames = minOf((rate * FADE_IN_SEC).roundToInt(), size / 4, onset)
            for (path in trimmed) for (i in 0 until frames) path[i] *= rise(i, frames)
        }
        if (start + size < length) {
            val frames = minOf((rate * FADE_OUT_SEC).roundToInt(), size / 4, if (direct == null) size else size - 1 - direct)
            for (path in trimmed) for (i in 0 until frames) path[size - 1 - i] *= rise(i, frames)
        }
    }

    private fun rise(i: Int, frames: Int) = 0.5 - 0.5 * cos(PI * (i + 0.5) / frames)

    /** minimum phase for every path, each as much later than the first one as it was before, to the nearest frame. */
    fun minimumPhase(paths: List<DoubleArray>, rate: Int): List<DoubleArray> {
        val converted = paths.map(MinimumPhaseImpulse::convert)
        val arrivals = paths.indices.map { arrival(paths[it], converted[it], rate) }
        val first = arrivals.filterNotNull().minOrNull() ?: return converted
        return converted.mapIndexed { index, path ->
            val delay = (arrivals[index] ?: first) - first
            DoubleArray(path.size) { if (it < delay) 0.0 else path[it - delay] }
        }
    }

    // where the converted path fits the original best, near its first arrival
    private fun arrival(path: DoubleArray, converted: DoubleArray, rate: Int): Int? {
        val peak = path.maxOf(::abs)
        if (peak == 0.0) return null
        val first = path.indexOfFirst { abs(it) >= peak * ARRIVED }
        val around = rate / 1000
        val length = min(path.size, rate / 50)
        return (max(0, first - around)..min(path.size - 1, first + around)).maxBy { delay ->
            var sum = 0.0
            for (i in 0 until min(length, path.size - delay)) sum += path[delay + i] * converted[i]
            abs(sum)
        }
    }

    /** the most that a steady tone can gain at either output, with both inputs playing it when all four [paths] are there. */
    fun loudestTone(paths: List<DoubleArray>): Double {
        val frames = paths.maxOf { it.size }
        var size = 32_768
        while (size < frames * 2 && size < 1_048_576) size *= 2
        val fft = RealFft(size)
        val bits = Integer.numberOfTrailingZeros(size)
        fun magnitudes(path: DoubleArray, into: DoubleArray) {
            val real = DoubleArray(size) { path.getOrElse(it * 2) { 0.0 } }; val imaginary = DoubleArray(size) { path.getOrElse(it * 2 + 1) { 0.0 } }
            fft.spectrum(real, imaginary)
            into[0] += abs(real[0]) / 2; into[size] += abs(imaginary[0]) / 2
            for (i in 1 until size) into[Integer.reverse(i) ushr (32 - bits)] += sqrt(real[i] * real[i] + imaginary[i] * imaginary[i]) / 2
        }
        val outputs = if (paths.size == 4) listOf(listOf(paths[0], paths[2]), listOf(paths[1], paths[3])) else paths.map(::listOf)
        return outputs.maxOf { heard ->
            val sum = DoubleArray(size + 1)
            for (path in heard) magnitudes(path, sum)
            var most = max(sum[0], sum[size])
            for (bin in 1 until size) {
                val before = sum[bin - 1]; val here = sum[bin]; val after = sum[bin + 1]
                if (here < most * 0.7 || here < before || here < after) continue
                val bend = before - 2 * here + after
                // the top lies between the bins
                most = max(most, if (bend < 0) here - (before - after).pow(2) / (8 * bend) else here)
            }
            most
        }
    }
}
