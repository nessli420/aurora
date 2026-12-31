package com.aurora.music.playback.engine

import kotlin.math.*

class BandlimitedResampler(val sourceRate: Int, val targetRate: Int, private val channels: Int = 2,
    val quality: ResamplerQuality = ResamplerQuality.HIGH) {
    // the source rate is already scaled by the playback speed here, so it can lie below any file's
    init { require(sourceRate in 2_000..768_000 && targetRate in 8_000..768_000 && channels in 1..4) }
    private val stages = ResamplerKernel.chain(sourceRate, targetRate, quality).map { Stage(it, channels) }
    private val first = stages.first()
    private val last = stages.last()
    private val between = if (first === last) null else DoubleArray(BETWEEN * channels)
    private var received = 0L
    private var produced = 0L
    private var ended = false
    private var targetFrames = Long.MAX_VALUE
    /** how far the next frame reads ahead of its own place, in source frames. */
    val lookaheadFrames: Int = if (first === last) first.kernel.ahead
        else first.kernel.ahead + ceil(last.kernel.ahead.toDouble() * first.kernel.down / first.kernel.up).toInt()
    val bufferedFrames: Long get() = received - floor(produced.toDouble() * sourceRate / targetRate).toLong()
    val isEnded: Boolean get() = ended && produced >= targetFrames
    val canAcceptFrames: Int get() = first.room

    fun queueInput(input: DoubleArray, offsetFrames: Int, frames: Int): Int {
        check(!ended)
        require(offsetFrames >= 0 && frames >= 0 && (offsetFrames.toLong() + frames) * channels <= input.size)
        return first.queue(input, offsetFrames, frames).also { received += it }
    }

    fun readOutput(output: DoubleArray, offsetFrames: Int, maxFrames: Int): Int {
        require(offsetFrames >= 0 && maxFrames >= 0 && (offsetFrames.toLong() + maxFrames) * channels <= output.size)
        var count = 0
        while (true) {
            count += last.read(output, offsetFrames + count, minOf((maxFrames - count).toLong(), targetFrames - produced - count).toInt())
            if (between == null || count == maxFrames || count + produced == targetFrames) break
            val moved = first.read(between, 0, minOf(BETWEEN, last.room))
            if (moved == 0) break
            last.queue(between, 0, moved)
        }
        produced += count
        return count
    }

    fun queueEndOfInput() {
        if (ended) return
        ended = true
        targetFrames = (received * targetRate.toDouble() / sourceRate).roundToLong()
        first.ended = true // and goes on with silence for as long as the last one asks for more
    }

    fun reset() {
        stages.forEach { it.reset() }
        received = 0; produced = 0; ended = false; targetFrames = Long.MAX_VALUE
    }

    private class Stage(val kernel: ResamplerKernel, private val channels: Int) {
        private val mixed = if (kernel.exact == null) DoubleArray(kernel.taps) else null
        private val capacity = Integer.highestOneBit(kernel.taps + 8_191) * 2 // a power of two, so that a mask wraps it
        private val samples = Array(channels) { DoubleArray(capacity) }
        private var received = 0L
        // the next output frame lies at whole + phase / kernel.up input frames
        private var whole = 0L
        private var phase = 0
        var ended = false
        val room: Int get() = (capacity - (received - (whole - kernel.behind).coerceAtLeast(0))).coerceIn(0, capacity.toLong()).toInt()

        fun queue(input: DoubleArray, offsetFrames: Int, frames: Int): Int {
            val count = minOf(frames, room)
            for (channel in 0 until channels) {
                val target = samples[channel]
                for (frame in 0 until count) {
                    val value = input[(offsetFrames + frame) * channels + channel]
                    target[(received + frame).toInt() and (capacity - 1)] = if (value.isFinite()) value else 0.0
                }
            }
            received += count
            return count
        }

        fun read(output: DoubleArray, offsetFrames: Int, maxFrames: Int): Int {
            val exact = kernel.exact
            val step = kernel.down / kernel.up; val part = kernel.down % kernel.up
            var count = 0
            while (count < maxFrames) {
                if (!ended && whole + kernel.ahead >= received) break
                val row = if (exact != null) exact[phase] else mixed!!.also { kernel.between(phase, it) }
                val start = whole - kernel.behind
                // taps before the first or past the last sample read silence
                val firstTap = maxOf(0L, -start).toInt()
                val length = (minOf(kernel.taps.toLong(), received - start) - firstTap).coerceAtLeast(0).toInt()
                val from = (start + firstTap).toInt() and (capacity - 1)
                val run = minOf(length, capacity - from)
                for (channel in 0 until channels) {
                    val source = samples[channel]
                    var value = weigh(row, firstTap, source, from, run)
                    if (run < length) value += weigh(row, firstTap + run, source, 0, length - run)
                    output[(offsetFrames + count) * channels + channel] = value
                }
                whole += step; phase += part
                if (phase >= kernel.up) { phase -= kernel.up; whole++ }
                count++
            }
            return count
        }

        // four sums side by side, as each addition has to wait for the one before it
        private fun weigh(row: DoubleArray, tap: Int, source: DoubleArray, from: Int, count: Int): Double {
            var a = 0.0; var b = 0.0; var c = 0.0; var d = 0.0
            var i = 0
            while (i < count - 3) {
                a += row[tap + i] * source[from + i]
                b += row[tap + i + 1] * source[from + i + 1]
                c += row[tap + i + 2] * source[from + i + 2]
                d += row[tap + i + 3] * source[from + i + 3]
                i += 4
            }
            while (i < count) { a += row[tap + i] * source[from + i]; i++ }
            return a + b + (c + d)
        }

        fun reset() {
            samples.forEach { it.fill(0.0) }
            received = 0; whole = 0; phase = 0; ended = false
        }
    }

    companion object {
        private const val BETWEEN = 1024

        fun resample(source: DoubleArray, sourceRate: Int, targetRate: Int,
            quality: ResamplerQuality = ResamplerQuality.HIGH): DoubleArray {
            require(sourceRate in 8_000..768_000 && targetRate in 8_000..768_000 && source.isNotEmpty() && source.all(Double::isFinite))
            if (sourceRate == targetRate) return source.copyOf()
            val length = (source.size * targetRate.toDouble() / sourceRate).roundToLong().coerceAtLeast(1)
            require(length <= 4_194_304) { "Resampled audio exceeds the preparation limit." }
            val converter = BandlimitedResampler(sourceRate, targetRate, 1, quality)
            val result = DoubleArray(length.toInt())
            var input = 0; var output = 0
            while (input < source.size) {
                input += converter.queueInput(source, input, minOf(1024, source.size - input))
                output += converter.readOutput(result, output, result.size - output)
            }
            converter.queueEndOfInput()
            output += converter.readOutput(result, output, result.size - output)
            check(output == result.size || result.size == 1 && output == 0)
            return result
        }

        fun resampleImpulse(source: DoubleArray, sourceRate: Int, targetRate: Int): DoubleArray {
            require(sourceRate in 8_000..768_000 && targetRate in 8_000..768_000) { "Unsupported impulse sample rate." }
            require(source.isNotEmpty()) { "Impulse response is empty." }
            require(source.all(Double::isFinite)) { "Impulse response contains non-finite samples." }
            if (sourceRate == targetRate) return source.copyOf().also {
                require(it.size <= PrecisionConvolver.MAX_IR_FRAMES) { "Impulse response is too long at the selected rate." }
            }
            val padding = impulsePadding(sourceRate, targetRate)
            require(impulseFrames(source.size, sourceRate, targetRate) <= PrecisionConvolver.MAX_IR_FRAMES) { "Impulse response is too long at the selected rate." }
            val padded = DoubleArray(source.size + 2 * padding)
            source.copyInto(padded, padding)
            val result = resample(padded, sourceRate, targetRate, ResamplerQuality.STANDARD)
            require(result.size <= PrecisionConvolver.MAX_IR_FRAMES) { "Impulse response is too long at the selected rate." }
            if (sourceRate != targetRate) {
                val gain = sourceRate.toDouble() / targetRate
                for (i in result.indices) result[i] *= gain
            }
            return result
        }

        /** the length [resampleImpulse] gives an impulse, padding included. */
        fun impulseFrames(frames: Int, sourceRate: Int, targetRate: Int): Long =
            ((frames + 2L * impulsePadding(sourceRate, targetRate)) * targetRate.toDouble() / sourceRate).roundToLong()

        fun impulsePadding(sourceRate: Int, targetRate: Int): Int {
            if (sourceRate == targetRate) return 0
            val period = sourceRate / ResamplerKernel.commonRate(sourceRate, targetRate)
            val radius = ceil(32.0 / (minOf(1.0, targetRate.toDouble() / sourceRate) * 0.94)).toInt()
            return ((radius + period - 1) / period) * period
        }

        fun impulseDelayFrames(sourceRate: Int, targetRate: Int): Int =
            (impulsePadding(sourceRate, targetRate) * targetRate.toDouble() / sourceRate).roundToInt()
    }
}
