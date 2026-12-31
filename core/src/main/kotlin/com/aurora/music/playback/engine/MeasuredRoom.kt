package com.aurora.music.playback.engine

import com.aurora.music.playback.ImpulseResponse
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// a measured room without its direct sound (the model supplies that). it starts one block late, which makes up for the block latency
class MeasuredRoom private constructor(paths: List<DoubleArray>, val energy: Double) {
    // a recording with one source hears both speakers from there, one with two keeps them apart
    private val sources = if (paths.size == 4) 2 else 1
    private val mono = paths.size == 1
    private val convolver = if (sources == 2) PrecisionConvolver(paths[0], paths[3], BLOCK, paths[1], paths[2])
        else PrecisionConvolver(paths[0], DoubleArray(1), BLOCK, if (mono) null else paths[1])
    private val feed = DoubleArray(BLOCK * 2)
    val frames = paths.first().size + BLOCK
    /** makes it as loud as the modelled rooms. */
    val level = 1 / sqrt(energy)

    // one block in, and out comes what the room plays during the next one
    fun process(input: DoubleArray, output: DoubleArray) {
        if (sources == 1) for (i in 0 until BLOCK) feed[i * 2] = (input[i * 2] + input[i * 2 + 1]) * 0.5
        convolver.queueInput(if (sources == 1) feed else input, 0, BLOCK)
        convolver.readOutput(output, 0, BLOCK)
        if (mono) for (i in 0 until BLOCK) output[i * 2 + 1] = output[i * 2]
    }

    fun reset() = convolver.reset()

    companion object {
        const val BLOCK = 128
        private const val DIRECT_SEC = 0.0025
        private const val INAUDIBLE = 1e-4

        fun prepare(impulse: ImpulseResponse, rate: Int): MeasuredRoom {
            val from = impulse.sampleRate
            val paths = impulse.matrixChannels()
            val (direct, peak) = peakOf(paths, 0)
            require(peak > 0) { "Impulse response is silent" }
            val (_, loudest) = peakOf(paths, direct + (max(DIRECT_SEC, BLOCK.toDouble() / rate) * from).toInt() + 1)
            require(loudest > 0) { "Impulse response has no room after its direct sound" }
            // only what will be heard is resampled. the start stays on a frame that both rates share, so nothing moves by a fraction of one
            val padding = BandlimitedResampler.impulsePadding(from, rate)
            val start = if (padding == 0) direct else max(0, direct / padding - 2) * padding
            val end = paths.maxOf { path -> path.indexOfLast { abs(it) > loudest * INAUDIBLE } } + 1
            val longest = (PrecisionConvolver.MAX_IR_FRAMES.toLong() * from / rate).toInt() - 2 * padding - 1
            require(longest > 0) { "Impulse response is too long at the selected rate." }
            val length = min(end - start, longest)
            // a room that is too long for this rate dies away a little sooner
            val fadeOut = if (end - start > longest) length / 5 else 0
            val room = paths.map { path ->
                BandlimitedResampler.resampleImpulse(DoubleArray(length) { i ->
                    path.getOrElse(start + i) { 0.0 } * if (length - i < fadeOut) (length - i).toDouble() / fadeOut else 1.0
                }, from, rate)
            }
            val at = peakOf(room, 0).first
            val quiet = max(BLOCK, (DIRECT_SEC * rate).toInt()) - BLOCK
            val fade = (0.001 * rate).toInt().coerceAtLeast(1)
            fun trim(path: DoubleArray): DoubleArray {
                val n = path.size - at - BLOCK
                require(n > 0) { "Impulse response has no room after its direct sound" }
                return DoubleArray(n) { i -> path[at + BLOCK + i] * ((i - quiet).toDouble() / fade).coerceIn(0.0, 1.0) }
            }
            val trimmed = room.map(::trim)
            // what one side hears of the same music from all sources
            val energy = trimmed.sumOf { musicEnergy(it, rate) } / minOf(2, trimmed.size)
            require(energy > 0) { "Impulse response has no room after its direct sound" }
            return MeasuredRoom(trimmed, energy)
        }

        private fun peakOf(paths: List<DoubleArray>, from: Int): Pair<Int, Double> {
            var at = 0; var peak = 0.0
            for (path in paths) for (i in from until path.size) if (abs(path[i]) > peak) { peak = abs(path[i]); at = i }
            return at to peak
        }

        // what a warm, music-like signal draws from the room, in white-noise terms, so the room plays as loud as the modelled one
        private fun musicEnergy(ch: DoubleArray, rate: Int): Double {
            val k = 1 - exp(-2 * PI * 1000.0 / rate)
            var y = 0.0; var sum = 0.0
            for (x in ch) { y += k * (x - y); sum += y * y }
            return sum * (2 - k) / k
        }
    }
}
