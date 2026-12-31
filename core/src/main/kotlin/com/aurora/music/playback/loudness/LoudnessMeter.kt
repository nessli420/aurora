package com.aurora.music.playback.loudness

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/** Loudness after itu-r bs.1770-4 and ebu tech 3341/3342, channels in wave order. Not safe for more than one thread. */
class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    private val weights = weights(channels)
    private val filters = Array(channels) { KWeighting(sampleRate) }
    private val peaks = Array(channels) { TruePeak(sampleRate) }
    private val stepFrames = (sampleRate / 10).coerceAtLeast(1)
    private val sums = DoubleArray(channels)
    private var frames = 0
    // energies of the last 100 ms steps
    private val steps = DoubleArray(SHORT_STEPS)
    private var stepCount = 0L
    private val blocks = Energies()
    private val shortBlocks = Energies()

    init { require(sampleRate in 8_000..768_000 && channels in 1..32) }

    /** energies of the 400 ms blocks, for [integrated] over more than one track. */
    val blockEnergies: DoubleArray get() = blocks.toArray()
    val truePeak: Double get() = peaks.maxOf { it.peak }
    val truePeakDb: Double? get() = truePeak.takeIf { it > 0 }?.let { 20 * log10(it) }
    val momentary: Double? get() = if (stepCount < BLOCK_STEPS) null else lufs(last(BLOCK_STEPS))
    val shortTerm: Double? get() = if (stepCount < SHORT_STEPS) null else lufs(last(SHORT_STEPS))
    val integrated: Double? get() = integrated(listOf(blockEnergies))
    val range: Double? get() = range(shortBlocks.toArray())

    fun add(samples: DoubleArray, frameCount: Int, offset: Int = 0) {
        var at = offset * channels
        for (i in 0 until frameCount) {
            for (channel in 0 until channels) {
                val value = samples[at++].let { if (it.isFinite()) it else 0.0 }
                peaks[channel].add(value)
                if (weights[channel] != 0.0) { val heard = filters[channel].process(value); sums[channel] += heard * heard }
            }
            if (++frames == stepFrames) finishStep()
        }
    }

    private fun finishStep() {
        var energy = 0.0
        for (channel in 0 until channels) { energy += weights[channel] * sums[channel]; sums[channel] = 0.0 }
        steps[(stepCount++ % SHORT_STEPS).toInt()] = energy / frames
        frames = 0
        if (stepCount >= BLOCK_STEPS) blocks.add(last(BLOCK_STEPS))
        if (stepCount >= SHORT_STEPS) shortBlocks.add(last(SHORT_STEPS))
    }

    private fun last(count: Int): Double {
        var sum = 0.0
        for (i in 1..count) sum += steps[((stepCount - i) % SHORT_STEPS).toInt()]
        return sum / count
    }

    fun reset() {
        filters.forEach { it.reset() }; peaks.forEach { it.reset() }
        sums.fill(0.0); frames = 0; stepCount = 0; blocks.clear(); shortBlocks.clear()
    }

    private class Energies {
        private var values = DoubleArray(1024)
        private var size = 0
        fun add(value: Double) { if (size == values.size) values = values.copyOf(size * 2); values[size++] = value }
        fun toArray() = values.copyOf(size)
        fun clear() { size = 0 }
    }

    companion object {
        const val REFERENCE_LUFS = -18.0
        private const val BLOCK_STEPS = 4
        private const val SHORT_STEPS = 30
        private const val ABSOLUTE_GATE = -70.0

        fun lufs(energy: Double): Double? = if (energy > 0) -0.691 + 10 * log10(energy) else null
        private fun energy(lufs: Double) = 10.0.pow((lufs + 0.691) / 10)

        /** null when it is all silence. */
        fun integrated(tracks: List<DoubleArray>): Double? {
            val gate = energy(ABSOLUTE_GATE)
            val first = mean(tracks, gate) ?: return null
            return mean(tracks, maxOf(gate, first / 10))?.let(::lufs)
        }

        private fun mean(tracks: List<DoubleArray>, above: Double): Double? {
            var sum = 0.0; var count = 0L
            for (track in tracks) for (value in track) if (value > above) { sum += value; count++ }
            return if (count == 0L) null else sum / count
        }

        fun range(shortTerm: DoubleArray): Double? {
            val gate = energy(ABSOLUTE_GATE)
            val first = mean(listOf(shortTerm), gate) ?: return null
            val heard = shortTerm.filter { it > maxOf(gate, first / 100) }.sorted()
            if (heard.size < 2) return null
            fun at(part: Double) = 10 * log10(heard[Math.round((heard.size - 1) * part).toInt()])
            return at(.95) - at(.10)
        }

        /** The low frequency channel doesn't count, and what comes from the sides counts more. */
        internal fun weights(channels: Int): DoubleArray = when (channels) {
            4 -> doubleArrayOf(1.0, 1.0, SIDE, SIDE)
            5 -> doubleArrayOf(1.0, 1.0, 1.0, SIDE, SIDE)
            6 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, SIDE, SIDE)
            7 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.0, SIDE, SIDE)
            8 -> doubleArrayOf(1.0, 1.0, 1.0, 0.0, 1.0, 1.0, SIDE, SIDE)
            else -> DoubleArray(channels) { 1.0 }
        }
        private const val SIDE = 1.41
    }
}

internal class KWeighting(rate: Int) {
    private var b0 = 0.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private var c1 = 0.0; private var c2 = 0.0
    private var s1 = 0.0; private var s2 = 0.0; private var t1 = 0.0; private var t2 = 0.0

    init { configure(rate) }

    fun configure(rate: Int) {
        // the 48 khz table of the standard, worked out for every rate
        val q = 0.7071752369554196; val k = tan(PI * 1681.974450955533 / rate); val a0 = 1 + k / q + k * k
        val high = 10.0.pow(3.999843853973347 / 20); val band = high.pow(0.4996667741545416)
        b0 = (high + band * k / q + k * k) / a0; b1 = 2 * (k * k - high) / a0; b2 = (high - band * k / q + k * k) / a0
        a1 = 2 * (k * k - 1) / a0; a2 = (1 - k / q + k * k) / a0
        val lowQ = 0.5003270373238773; val low = tan(PI * 38.13547087602444 / rate); val low0 = 1 + low / lowQ + low * low
        c1 = 2 * (low * low - 1) / low0; c2 = (1 - low / lowQ + low * low) / low0
        reset()
    }

    fun process(input: Double): Double {
        val shelf = b0 * input + s1
        s1 = b1 * input - a1 * shelf + s2
        s2 = b2 * input - a2 * shelf
        val out = shelf + t1
        t1 = -2 * shelf - c1 * out + t2
        t2 = shelf - c2 * out
        if (abs(out) < 1e-30) { t1 = tiny(t1); t2 = tiny(t2); s1 = tiny(s1); s2 = tiny(s2) }
        return out
    }
    private fun tiny(value: Double) = if (abs(value) < 1e-30) 0.0 else value
    fun reset() { s1 = 0.0; s2 = 0.0; t1 = 0.0; t2 = 0.0 }
}

/** The top between the samples, four times as many of them, or two above 96 kHz. */
internal class TruePeak(rate: Int) {
    private var taps = taps(rate)
    private val history = DoubleArray(HALF * 4)
    private var position = 0
    // samples until the history is whole, for a sound that did not begin here
    private var blind = 0
    var peak = 0.0; private set

    fun configure(rate: Int) { taps = taps(rate) }

    fun add(value: Double) {
        val level = abs(value)
        if (level > peak) peak = level
        val phases = taps ?: return
        history[position] = value; history[position + HALF * 2] = value
        position = (position + 1) % (HALF * 2)
        if (blind > 0 && --blind > 0) return
        for (phase in phases) {
            var sum = 0.0
            for (i in phase.indices) sum += phase[i] * history[position + i]
            val between = abs(sum)
            if (between > peak) peak = between
        }
    }
    fun reset() { history.fill(0.0); position = 0; peak = 0.0; blind = 0 }
    fun forget() { peak = 0.0 }
    /** What follows comes from somewhere else, and nothing lies between it and the sample before. */
    fun jump() { blind = HALF * 2 }

    private companion object {
        fun taps(rate: Int) = if (rate > 192_000) null else if (rate > 96_000) DOUBLE else FOURFOLD
        const val HALF = 12
        val FOURFOLD = phases(4)
        val DOUBLE = phases(2)
        fun phases(factor: Int) = Array(factor - 1) { p ->
            val shift = (p + 1.0) / factor
            val taps = DoubleArray(HALF * 2) { i ->
                val x = i - (HALF - 1) - shift
                val w = x / HALF
                sin(PI * x) / (PI * x) * (.42 + .5 * cos(PI * w) + .08 * cos(2 * PI * w))
            }
            val sum = taps.sum()
            DoubleArray(taps.size) { taps[it] / sum }
        }
    }
}
