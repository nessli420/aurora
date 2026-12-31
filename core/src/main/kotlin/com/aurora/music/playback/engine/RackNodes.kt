package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.ImpulseResponse
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

private const val OUTPUT_FRAMES = ProductionSerialRack.OUTPUT_FRAMES

internal abstract class Node(val id: String, val kind: RackNodeKind, val bypass: Boolean, val wet: Double) {
    var volume = 1.0
    /** the volume as step / maximum where the phone turns that into another gain, otherwise not a number. */
    var volumeFraction = Double.NaN
    /** the level in dB SPL that a full scale sine is known to have now, otherwise not a number. */
    var fullScaleDb = Double.NaN
    open val latencyFrames = 0
    open val tailFrames = 0
    open val ringFrames = 0
    open val warmupFrames: Int get() = 0
    open val supportsInputTailHandover = true
    /** the graph mixes the dry sound in, unless a stage does that itself. */
    open val blends: Boolean get() = wet < 1.0
    @Volatile var peak = 0.0
    open fun meter() = RackNodeMeter(id, peak, 0.0, emptyList())
    fun measure(block: AudioBlock) {
        var maximum = 0.0
        for (i in 0 until block.sampleCount) maximum = maxOf(maximum, kotlin.math.abs(block.samples[i]))
        peak = maximum
    }
    abstract fun process(block: AudioBlock)
    abstract fun reset()
    open fun copyState(previous: Node) = Unit
    open fun affectsChannel(channel: Int): Boolean = true
}

internal class EffectsNode(id: String, kind: RackNodeKind, bypass: Boolean, wet: Double,
    format: AudioStreamFormat, params: DspParams, keepsLength: Boolean = false) : Node(id, kind, bypass, wet) {
    private val coefficients = PrecisionDspCoeffBuilder.build(params, format.sampleRate)
    private val kernel = PrecisionEffectsKernel(format)
    private val limiter = if (params.limiterEnabled && !bypass && wet > 0.0) LookaheadLimiter(format.sampleRate, params.limiterCeilingDb.toDouble()) else null
    @Volatile private var reduction = 0.0
    override val latencyFrames = limiter?.latencyFrames ?: 0
    override val tailFrames = latencyFrames + if (bypass || wet == 0.0 || keepsLength) 0 else maxOf(coefficients.delayL, coefficients.delayR)
    override val ringFrames = ringFrames(coefficients.used.map(coefficients::filter), format.sampleRate)
    override val supportsInputTailHandover = coefficients.satDrive == 0.0 && !coefficients.compEnabled && limiter == null
    override fun process(block: AudioBlock) {
        kernel.process(block, coefficients, kind == RackNodeKind.LEGACY_DSP)
        reduction = kernel.reductionDb
        limiter?.let { it.process(block.samples, block.frameCount); reduction = minOf(reduction, it.reductionDb) }
    }
    override fun meter() = RackNodeMeter(id, peak, reduction, emptyList())
    override fun reset() { kernel.reset(); limiter?.reset(); reduction = 0.0 }
    override fun copyState(previous: Node) {
        if (previous !is EffectsNode) return
        kernel.copyStateFrom(previous.kernel)
        previous.limiter?.let { limiter?.copyStateFrom(it) }
    }
    fun copyLegacyState(previous: PrecisionEffectsKernel) = kernel.copyStateFrom(previous)
}

internal class LimiterNode(id: String, bypass: Boolean, wet: Double, rate: Int, ceilingDb: Double) : Node(id, RackNodeKind.LIMITER, bypass, wet) {
    private val limiter = LookaheadLimiter(rate, ceilingDb)
    @Volatile private var reduction = 0.0
    override val latencyFrames = if (bypass || wet == 0.0) 0 else limiter.latencyFrames
    override val tailFrames = latencyFrames
    override val supportsInputTailHandover = false
    override fun process(block: AudioBlock) { limiter.process(block.samples, block.frameCount); reduction = limiter.reductionDb }
    override fun meter() = RackNodeMeter(id, peak, reduction, emptyList())
    override fun reset() { limiter.reset(); reduction = 0.0 }
    override fun copyState(previous: Node) { if (previous is LimiterNode) limiter.copyStateFrom(previous.limiter) }
}

internal class EqNode(spec: ProcessingRackNode, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    private val channel = spec.eqChannel
    override fun affectsChannel(channel: Int): Boolean = this.channel == RackEqChannel.BOTH ||
        channel == if (this.channel == RackEqChannel.LEFT) 0 else 1
    private val bands: Array<BiquadCoefficients>
    private val kinds = ProductionEqCoefficients.kinds(spec.audio, rate)
    private val x1: DoubleArray; private val x2: DoubleArray
    private val y1: DoubleArray; private val y2: DoubleArray
    init {
        bands = ProductionEqCoefficients.build(spec.audio, rate)
        x1 = DoubleArray(bands.size * 2); x2 = DoubleArray(bands.size * 2)
        y1 = DoubleArray(bands.size * 2); y2 = DoubleArray(bands.size * 2)
    }
    override val ringFrames = ringFrames(bands.asList(), rate)
    override fun process(block: AudioBlock) {
        var sample = 0
        while (sample < block.sampleCount) {
            if (!affectsChannel(sample and 1)) { sample++; continue }
            var value = block.samples[sample]
            var band = 0
            while (band < bands.size) {
                val state = band * 2 + (sample and 1); val c = bands[band++]
                val next = c.b0 * value + c.b1 * x1[state] + c.b2 * x2[state] - c.a1 * y1[state] - c.a2 * y2[state]
                x2[state] = x1[state]; x1[state] = value; y2[state] = y1[state]; y1[state] = next
                value = next
            }
            block.samples[sample++] = value
        }
        settle(x1); settle(x2); settle(y1); settle(y2)
    }
    override fun reset() { x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0) }
    override fun copyState(previous: Node) {
        if (previous !is EqNode || previous.channel != channel) return
        val shared = minOf(bands.size, previous.bands.size)
        val behind = previous.bands.size - bands.size
        var first = 0; var last = 0
        // what stayed the same finds itself first, then what was only turned
        while (first < shared && bands[first] == previous.bands[first]) first++
        while (last < shared - first && bands[bands.size - 1 - last] == previous.bands[previous.bands.size - 1 - last]) last++
        while (first < shared - last && kinds[first] == previous.kinds[first]) first++
        while (last < shared - first && kinds[bands.size - 1 - last] == previous.kinds[previous.bands.size - 1 - last]) last++
        for (band in bands.indices) when {
            band < first -> take(previous, band, band)
            band >= bands.size - last -> take(previous, band + behind, band)
            // a band that just came starts from what plays instead of from silence
            else -> for (state in band * 2..band * 2 + 1) {
                x1[state] = if (band == 0) previous.x1.getOrElse(state) { 0.0 } else y1[state - 2]
                x2[state] = if (band == 0) previous.x2.getOrElse(state) { 0.0 } else y2[state - 2]
                y1[state] = x1[state]; y2[state] = x2[state]
            }
        }
    }
    private fun take(previous: EqNode, from: Int, to: Int) {
        for (channel in 0..1) {
            val old = from * 2 + channel; val new = to * 2 + channel
            x1[new] = previous.x1[old]; x2[new] = previous.x2[old]; y1[new] = previous.y1[old]; y2[new] = previous.y2[old]
        }
    }
}

/** until the slowest pole is 80 db down, at most a second. */
private fun ringFrames(filters: List<BiquadCoefficients>, rate: Int): Int {
    val radius = filters.maxOfOrNull { c ->
        val root = c.a1 * c.a1 / 4 - c.a2
        if (root < 0) sqrt(c.a2) else abs(c.a1) / 2 + sqrt(root)
    } ?: 0.0
    return if (radius <= 0.0) 0 else min(rate.toDouble(), ln(1e-4) / ln(min(radius, 1 - 1e-12))).toInt()
}

internal class PassiveNode(spec: ProcessingRackNode) : Node(spec.id, spec.kind, true, 0.0) {
    override fun process(block: AudioBlock) = Unit
    override fun reset() = Unit
}

internal class AdvancedNode(spec: ProcessingRackNode, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    override val supportsInputTailHandover = spec.kind in listOf(RackNodeKind.UTILITY, RackNodeKind.SPACE)
    private val kernel: AdvancedRackKernel = when (spec.kind) {
        RackNodeKind.DYNAMIC_EQ -> DynamicEqKernel(spec.dynamic ?: RackDynamicEq(), rate)
        RackNodeKind.MULTIBAND -> MultibandKernel(spec.multiband ?: RackMultiband(), rate, wet)
        RackNodeKind.LOUDNESS -> (spec.loudness ?: RackLoudness.STORED).let { if (it.curve == RackLoudnessCurve.ISO_226) EqualLoudnessKernel(it, rate) else RelativeLoudnessKernel(it, rate) }
        RackNodeKind.DYNAMICS -> DynamicsEffectKernel(spec.dynamics ?: RackDynamicsEffect(), rate)
        RackNodeKind.TONE -> ToneKernel(spec.tone ?: RackTone.STORED, rate)
        RackNodeKind.SPACE -> SpaceKernel(spec.space ?: RackSpace(), rate)
        RackNodeKind.MODULATION -> ModulationKernel(spec.modulation ?: RackModulation(), rate)
        else -> UtilityKernel(spec.utility ?: RackUtility(), rate)
    }
    // the two shelves were always tuned to step / maximum, stored ones keep their sound with it
    private val byFraction = kernel is RelativeLoudnessKernel
    override val latencyFrames = if (bypass || wet == 0.0) 0 else kernel.latencyFrames
    override val tailFrames = if (bypass || wet == 0.0) 0 else kernel.tailFrames
    @Volatile private var reduction = 0.0
    private val bandChanges = DoubleArray(3)
    override val blends: Boolean get() = wet < 1.0 && kind != RackNodeKind.MULTIBAND
    override fun process(block: AudioBlock) {
        kernel.fullScaleDb = fullScaleDb
        kernel.process(block, if (byFraction && volumeFraction.isFinite()) volumeFraction else volume); reduction = kernel.reductionDb
        if (kind == RackNodeKind.MULTIBAND) for (i in 0..2) bandChanges[i] = kernel.bandReductionDb(i)
    }
    override fun meter() = RackNodeMeter(id, peak, reduction, if (kind == RackNodeKind.MULTIBAND) bandChanges.toList() else emptyList())
    override fun reset() { kernel.reset(); reduction = 0.0; bandChanges.fill(0.0) }
    override fun copyState(previous: Node) { if (previous is AdvancedNode) kernel.copyStateFrom(previous.kernel) }
}

internal class SyncConvolutionNode(spec: ProcessingRackNode, private val impulse: ImpulseResponse, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    private val convolution = impulse.createConvolver(rate, OUTPUT_FRAMES)
    private val makeup = 10.0.pow(spec.audio.dspConvMakeupDb / 20.0)
    override val latencyFrames = impulse.alignmentFramesAt(rate)
    override val tailFrames = convolution.tailFrames
    override fun process(block: AudioBlock) {
        check(block.frameCount == OUTPUT_FRAMES)
        check(convolution.queueInput(block.samples, 0, OUTPUT_FRAMES) == OUTPUT_FRAMES)
        check(convolution.readOutput(block.samples, 0, OUTPUT_FRAMES) == OUTPUT_FRAMES)
        if (makeup != 1.0) for (i in 0 until block.sampleCount) block.samples[i] *= makeup
    }
    override fun reset() = convolution.reset()
    override fun copyState(previous: Node) {
        if (previous is SyncConvolutionNode && previous.impulse === impulse) convolution.copyStateFrom(previous.convolution)
    }
}

internal class OversampledNode(spec: ProcessingRackNode, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    override val supportsInputTailHandover = spec.audio.dspSaturation == 0f
    private val kernel = OversampledSaturator(spec.oversampling ?: 1, spec.audio.dspSaturation.toDouble(), rate)
    override val latencyFrames = if (bypass || wet == 0.0) 0 else kernel.latencyFrames
    override val tailFrames = if (bypass || wet == 0.0) 0 else kernel.tailFrames
    override fun process(block: AudioBlock) = kernel.process(block)
    override fun reset() = kernel.reset()
    override fun copyState(previous: Node) { if (previous is OversampledNode) kernel.copyStateFrom(previous.kernel) }
}

internal class AlignmentNode(spec: ProcessingRackNode, rate: Int) : Node(spec.id, spec.kind, spec.bypass, spec.wet.toDouble()) {
    override val latencyFrames = if (bypass || wet == 0.0) 0 else ((spec.utility ?: RackUtility()).delayMs * rate / 1000).toInt()
    override val tailFrames = latencyFrames
    private val delay = FrameDelay(latencyFrames)
    override fun process(block: AudioBlock) = delay.process(block.samples, block.frameCount)
    override fun reset() = delay.reset()
    override fun copyState(previous: Node) { if (previous is AlignmentNode) delay.copyStateFrom(previous.delay) }
}

internal class FrameDelay(private val frames: Int) {
    private val history = DoubleArray(frames * 2)
    private var position = 0
    fun process(samples: DoubleArray, count: Int) {
        if (frames == 0) return
        for (i in 0 until count * 2) {
            val previous = history[position]; history[position] = samples[i]; samples[i] = previous
            if (++position == history.size) position = 0
        }
    }
    fun reset() { history.fill(0.0); position = 0 }
    fun copyStateFrom(previous: FrameDelay) {
        if (previous.frames == frames) { previous.history.copyInto(history); position = previous.position }
    }
}
