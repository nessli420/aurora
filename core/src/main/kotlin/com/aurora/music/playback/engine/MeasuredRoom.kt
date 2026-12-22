package com.aurora.music.playback.engine

import com.aurora.music.playback.ImpulseResponse
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

// a measured room response in place of the modelled reflections and tail; its direct sound is cut (the model supplies that).
// each part starts one of its own blocks after the peak, so the block latency lands every reflection where it was measured,
// and only the first reflections pay for the short blocks
class MeasuredRoom private constructor(left: DoubleArray, right: DoubleArray, val energy: Double) {
    private val early = PrecisionConvolver(left.copyOf(min(left.size, LATE_START)), right.copyOf(min(right.size, LATE_START)), BLOCK)
    private val late = if (left.size <= LATE_START) null
        else PrecisionConvolver(left.copyOfRange(LATE_START, left.size), right.copyOfRange(LATE_START, right.size), LATE_BLOCK)
    private val lateIn = DoubleArray(LATE_BLOCK * 2)
    private val lateOut = DoubleArray(LATE_BLOCK * 2)
    private var latePos = 0
    val frames = left.size + BLOCK

    // one block in, and out comes what the room plays during the next one
    fun process(input: DoubleArray, output: DoubleArray) {
        early.queueInput(input, 0, BLOCK)
        early.readOutput(output, 0, BLOCK)
        if (late == null) return
        System.arraycopy(input, 0, lateIn, latePos * 2, BLOCK * 2)
        latePos += BLOCK
        if (latePos == LATE_BLOCK) {
            late.queueInput(lateIn, 0, LATE_BLOCK)
            late.readOutput(lateOut, 0, LATE_BLOCK)
            latePos = 0
        }
        for (i in 0 until BLOCK * 2) output[i] += lateOut[latePos * 2 + i]
    }

    fun reset() {
        early.reset(); late?.reset()
        lateOut.fill(0.0); latePos = 0
    }

    companion object {
        const val BLOCK = 128
        private const val LATE_BLOCK = 2048
        private const val LATE_START = LATE_BLOCK - BLOCK
        private const val DIRECT_SEC = 0.0025
        private const val INAUDIBLE = 1e-4

        fun prepare(impulse: ImpulseResponse, rate: Int): MeasuredRoom {
            val from = impulse.sampleRate
            val paths = impulse.matrixChannels().let { listOf(it.first(), it.last()) }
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
            val l = trim(room[0]); val r = trim(room[1])
            val energy = (musicEnergy(l, rate) + musicEnergy(r, rate)) / 2
            require(energy > 0) { "Impulse response has no room after its direct sound" }
            return MeasuredRoom(l, r, energy)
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
