package com.aurora.music.playback.engine

import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqChannel
import com.aurora.music.data.RackEqPhase
import com.aurora.music.data.RackNodeKind
import kotlin.math.*

/** what this stage runs as; without a choice it is the classic recursive filter. */
val ProcessingRackNode.phase: RackEqPhase get() = eqPhase?.takeIf { kind == RackNodeKind.EQ } ?: RackEqPhase.MINIMUM

/** one equalizer stage as an impulse. Frame [latencyFrames] is time zero. */
internal class PhasedEqDesign(val impulse: DoubleArray, val latencyFrames: Int) {
    val spectra by lazy { ConvolutionSpectra(impulse, impulse, ProductionSerialRack.OUTPUT_FRAMES) }
    /** for a stage on one side only: the other side is delayed instead. */
    val leftOnly by lazy { ConvolutionSpectra(impulse, NOTHING, ProductionSerialRack.OUTPUT_FRAMES) }
    val rightOnly by lazy { ConvolutionSpectra(NOTHING, impulse, ProductionSerialRack.OUTPUT_FRAMES) }

    /** real, imaginary and their derivatives by frequency, seen from time zero. */
    fun evaluate(omega: Double, output: DoubleArray) {
        val stepReal = cos(omega); val stepImaginary = -sin(omega)
        var turnReal = cos(omega * latencyFrames); var turnImaginary = sin(omega * latencyFrames)
        var real = 0.0; var imaginary = 0.0; var weightedReal = 0.0; var weightedImaginary = 0.0
        for (n in impulse.indices) {
            val r = impulse[n] * turnReal; val i = impulse[n] * turnImaginary; val time = n - latencyFrames
            real += r; imaginary += i; weightedReal += time * r; weightedImaginary += time * i
            val next = turnReal * stepReal - turnImaginary * stepImaginary
            turnImaginary = turnReal * stepImaginary + turnImaginary * stepReal; turnReal = next
        }
        output[0] = real; output[1] = imaginary; output[2] = weightedImaginary; output[3] = -weightedReal
    }

    // many frequencies at once, for the headroom
    private val table by lazy {
        val size = impulse.size * 4
        val real = DoubleArray(size); val imaginary = DoubleArray(size)
        for (n in impulse.indices) real[(n - latencyFrames + size) % size] = impulse[n]
        PrecisionFft(size).transform(real, imaginary, false)
        real.copyOf(size / 2 + 1) to imaginary.copyOf(size / 2 + 1)
    }
    fun near(omega: Double, output: DoubleArray) {
        val (real, imaginary) = table
        val place = (omega / PI * (real.size - 1)).coerceIn(0.0, real.size - 1.0)
        val bin = min(place.toInt(), real.size - 2); val mix = place - bin
        output[0] = real[bin] * (1 - mix) + real[bin + 1] * mix
        output[1] = imaginary[bin] * (1 - mix) + imaginary[bin + 1] * mix
    }

    private companion object { val NOTHING = DoubleArray(1) }
}

/**
 * The exact magnitude of the recursive filters with another phase. Linear has none at all: everything is delayed alike and
 * nothing smears, but a strong narrow bass filter rings before the sound as well as after it. Mixed keeps the natural phase in
 * the bass, where that is heard first, and is linear in the treble, so a much shorter delay is enough.
 */
internal object PhasedEq {
    /** below the first frequency mixed phase is minimum phase, above the second it is linear. */
    private const val MIXED_FROM_HZ = 150.0
    private const val MIXED_TO_HZ = 600.0
    private const val TABLE = 4
    private const val KEPT_FRAMES = 262_144L * 2

    private data class Key(val filters: List<BiquadCoefficients>, val phase: RackEqPhase, val rate: Int)
    private val kept = LinkedHashMap<Key, PhasedEqDesign>(8, .75f, true)

    /** about a third of a second, so a bass filter has the time to ring out. */
    fun frames(rate: Int): Int = (16_384.0 * 2.0.pow(round(log2(rate / 48_000.0)))).toInt().coerceIn(2048, PrecisionConvolver.MAX_IR_FRAMES)

    fun latencyFrames(phase: RackEqPhase, rate: Int): Int = when (phase) {
        RackEqPhase.MINIMUM -> 0
        RackEqPhase.MIXED -> frames(rate) / 8
        RackEqPhase.LINEAR -> frames(rate) / 2
    }
    fun latencyMs(phase: RackEqPhase, rate: Int): Double = latencyFrames(phase, rate) * 1000.0 / rate

    fun design(filters: Array<BiquadCoefficients>, phase: RackEqPhase, rate: Int): PhasedEqDesign {
        val key = Key(filters.filter { it != BiquadCoefficients.IDENTITY }, phase, rate)
        synchronized(kept) { kept[key] }?.let { return it }
        val made = PhasedEqDesign(impulse(key.filters, phase, rate), latencyFrames(phase, rate))
        synchronized(kept) {
            kept[key] = made
            while (kept.size > 1 && kept.values.sumOf { it.impulse.size.toLong() } > KEPT_FRAMES) kept.remove(kept.keys.first())
        }
        return made
    }

    private fun impulse(filters: List<BiquadCoefficients>, phase: RackEqPhase, rate: Int): DoubleArray {
        val frames = frames(rate); val delay = latencyFrames(phase, rate)
        val size = frames * TABLE
        val real = DoubleArray(size); val imaginary = DoubleArray(size)
        val sections = filters.map(::Section)
        val sign = if (sections.count { it.inverted } % 2 == 0) 1.0 else -1.0
        for (bin in 0..size / 2) {
            val w = 2 * PI * bin / size
            val sine = sin(w / 2); val p1 = sine * sine; val cosine = 1 - 2 * p1; val sineW = sin(w)
            var power = 1.0; var angle = 0.0
            val natural = if (phase == RackEqPhase.LINEAR) 0.0 else naturalShare(bin.toDouble() * rate / size)
            for (section in sections) {
                power *= section.power(p1)
                if (natural > 0) angle += section.phase(cosine, sineW)
            }
            val magnitude = sign * sqrt(power)
            real[bin] = magnitude * cos(angle * natural); imaginary[bin] = magnitude * sin(angle * natural)
            if (bin in 1 until size / 2) { real[size - bin] = real[bin]; imaginary[size - bin] = -imaginary[bin] }
        }
        imaginary[0] = 0.0; imaginary[size / 2] = 0.0
        PrecisionFft(size).transform(real, imaginary, true)
        val flat = if (phase == RackEqPhase.LINEAR) .75 else .5
        return DoubleArray(frames) { n ->
            val x = if (n < delay) (delay - n).toDouble() / delay else (n - delay).toDouble() / (frames - delay)
            val window = if (x <= flat) 1.0 else .5 + .5 * cos(PI * (x - flat) / (1 - flat))
            real[(n - delay + size) % size] * window
        }
    }

    private fun naturalShare(hz: Double): Double {
        val x = (ln(max(hz, 1e-9) / MIXED_FROM_HZ) / ln(MIXED_TO_HZ / MIXED_FROM_HZ)).coerceIn(0.0, 1.0)
        return 1 - x * x * (3 - 2 * x)
    }

    // squares and angles that stay exact for a bass filter at a high rate, and need no unwrapping
    private class Section(c: BiquadCoefficients) {
        val inverted = (c.b0 + c.b1 + c.b2).let { if (abs(it) > 1e-12) it < 0 else c.b0 < 0 }
        private val b = (if (inverted) -1.0 else 1.0).let { doubleArrayOf(c.b0 * it, c.b1 * it, c.b2 * it) }
        private val a = doubleArrayOf(1.0, c.a1, c.a2)
        private val top = squares(b); private val bottom = squares(a)
        private fun squares(p: DoubleArray) = doubleArrayOf((p[0] + p[1] + p[2]).pow(2), (p[0] - p[1] + p[2]).pow(2), -4 * p[0] * p[2])
        private fun value(s: DoubleArray, p1: Double) = max(0.0, s[0] * (1 - p1) + s[1] * p1 + s[2] * 4 * p1 * (1 - p1))
        fun power(p1: Double) = value(top, p1) / value(bottom, p1)
        private fun angle(p: DoubleArray, cosine: Double, sine: Double) = atan2((p[0] - p[2]) * sine, p[1] + (p[0] + p[2]) * cosine)
        fun phase(cosine: Double, sine: Double) = angle(b, cosine, sine) - angle(a, cosine, sine)
    }
}

/** runs only in the graph, which hands out whole blocks. */
internal class PhasedEqNode(spec: ProcessingRackNode, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    private val channel = spec.eqChannel
    private val design = PhasedEq.design(ProductionEqCoefficients.build(spec.audio, rate), spec.phase, rate)
    private val convolution = PrecisionConvolver(when (channel) {
        RackEqChannel.BOTH -> design.spectra
        RackEqChannel.LEFT -> design.leftOnly
        RackEqChannel.RIGHT -> design.rightOnly
    })
    private val untouched = if (channel == RackEqChannel.LEFT) 1 else 0
    private val history = DoubleArray(if (channel == RackEqChannel.BOTH) 0 else design.latencyFrames)
    private val delayed = DoubleArray(if (channel == RackEqChannel.BOTH) 0 else ProductionSerialRack.OUTPUT_FRAMES)
    private var position = 0
    private var cold = true
    override val latencyFrames = if (bypass || wet == 0.0) 0 else design.latencyFrames
    override val tailFrames = if (bypass || wet == 0.0) 0 else design.impulse.size - 1
    override val warmupFrames get() = if (cold) tailFrames else 0
    override fun affectsChannel(channel: Int) = this.channel == RackEqChannel.BOTH || channel != untouched

    override fun process(block: AudioBlock) {
        check(block.frameCount == ProductionSerialRack.OUTPUT_FRAMES)
        for (i in delayed.indices) {
            delayed[i] = history[position]; history[position] = block.samples[i * 2 + untouched]
            if (++position == history.size) position = 0
        }
        check(convolution.queueInput(block.samples, 0, block.frameCount) == block.frameCount)
        check(convolution.readOutput(block.samples, 0, block.frameCount) == block.frameCount)
        for (i in delayed.indices) block.samples[i * 2 + untouched] = delayed[i]
    }
    override fun reset() { convolution.reset(); history.fill(0.0); position = 0; cold = true }
    override fun copyState(previous: Node) {
        if (previous !is PhasedEqNode || previous.design !== design || previous.channel != channel) return
        if (!convolution.copyStateFrom(previous.convolution)) return
        previous.history.copyInto(history); position = previous.position; cold = false
    }
}
