package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.DspBand
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.ImpulseResponse
import kotlin.math.pow

data class RackNodeMeter(val id: String, val peak: Double, val changeDb: Double, val bandChangesDb: List<Double>)

class ProductionSerialRack private constructor(
    val format: AudioStreamFormat,
    val description: String,
    val explicitRack: Boolean,
    private val nodes: Array<Node>,
    private val convolutionIndex: Int,
    private val convolution: PrecisionConvolver?,
    private val convolutionWet: Double,
    private val convolutionMakeup: Double,
    val convolutionUnavailableReason: String? = null,
    val headroom: RackHeadroom? = null,
    private val graph: ParallelSchedule? = null,
    private val front: CorrectionStage? = null,
) {
    private val stage = AudioBlock(format, INPUT_FRAMES)
    private val output = AudioBlock(format, OUTPUT_FRAMES)
    private val dry = SampleFifo(OUTPUT_FRAMES + INPUT_FRAMES)
    private val wetScratch = DoubleArray(OUTPUT_FRAMES * 2)
    private var stagePosition = 0
    private var stageCount = 0
    private var outputReady = false
    private var ended = false
    private var convolutionTimeUs = AUDIO_TIME_UNSET
    private var convolutionFrame = AUDIO_TIME_UNSET
    var relativeVolume: Double = 1.0
        set(value) { field = value.coerceIn(0.0, 1.0); graph?.relativeVolume = field }
    var volumeFraction: Double = Double.NaN
        set(value) { field = value.coerceIn(0.0, 1.0); graph?.volumeFraction = field }
    var fullScaleDb: Double = Double.NaN
        set(value) { field = value; graph?.fullScaleDb = value }
    val latencyFrames: Int get() = graph?.latencyFrames ?: 0
    val tailFrames: Int get() = graph?.tailFrames ?: convolution?.tailFrames ?: 0
    /** how long the recursive filters may ring on, which no tail counts. */
    val ringFrames: Int get() = nodes.maxOfOrNull { if (it.bypass || it.wet == 0.0) 0 else it.ringFrames } ?: 0
    /** what a stage without a history needs before its output is worth hearing. */
    val warmupFrames: Int get() = nodes.sumOf { if (it.bypass || it.wet == 0.0) 0 else it.warmupFrames }
    val supportsInputTailHandover: Boolean get() = graph?.supportsInputTailHandover ?:
        nodes.all { it.bypass || it.wet == 0.0 || it.supportsInputTailHandover }
    val processingChangesSamples: Boolean get() = front != null || graph?.processingChangesSamples ?:
        (nodes.any { !it.bypass && it.wet > 0.0 } || convolution != null || (headroom?.gain ?: 1.0) != 1.0)
    /** what the correction in front does, null without one. */
    val correction: String? get() = front?.description
    fun meterSnapshot(): List<RackNodeMeter> = nodes.map { it.meter() }
    val convolutionActive: Boolean get() = graph?.convolutionActive ?: (convolution != null)
    val canAcceptInput: Boolean get() = graph?.canAcceptInput ?: (!ended && !outputReady && stagePosition == stageCount &&
        (convolution?.availableOutputFrames ?: 0) == 0)
    val framesUntilBoundary: Int get() = graph?.framesUntilBoundary ?: convolution?.let { OUTPUT_FRAMES - it.bufferedInputFrames } ?: INPUT_FRAMES
    val hasPendingData: Boolean get() = graph?.hasPendingData ?: (outputReady || stagePosition < stageCount ||
        (convolution?.bufferedInputFrames ?: 0) > 0 || (convolution?.availableOutputFrames ?: 0) > 0)
    val isEnded: Boolean get() = graph?.isEnded ?: (ended && !hasPendingData)

    fun queueInput(input: AudioBlock): Boolean {
        graph?.let {
            if (front == null) return it.queueInput(input)
            if (!it.canAcceptInput) return false
            corrected(input)
            return it.queueInput(stage)
        }
        require(input.format == format && input.frameCount <= INPUT_FRAMES)
        if (ended || outputReady || stagePosition < stageCount || (convolution?.availableOutputFrames ?: 0) > 0) return false
        corrected(input)
        val attenuation = headroom?.gain ?: 1.0
        if (attenuation != 1.0) for (i in 0 until stage.sampleCount) stage.samples[i] *= attenuation
        processNodes(stage, 0, if (convolution == null) nodes.size else convolutionIndex)
        stagePosition = 0; stageCount = input.frameCount
        feedStage()
        return true
    }

    private fun corrected(input: AudioBlock) {
        stage.begin(input.frameCount, input.presentationTimeUs, input.firstFramePosition)
        System.arraycopy(input.samples, 0, stage.samples, 0, input.sampleCount)
        front?.process(stage)
    }

    fun getOutput(): AudioBlock? {
        graph?.let { return it.getOutput() }
        if (!outputReady) {
            if (convolution != null && convolution.availableOutputFrames > 0) emitConvolution()
            if (!outputReady && stagePosition < stageCount) feedStage()
            if (!outputReady && ended && convolution != null && stagePosition == stageCount) {
                convolution.queueEndOfInput()
                emitConvolution()
            }
        }
        if (!outputReady) return null
        outputReady = false
        return output
    }

    private fun feedStage() {
        if (outputReady || stagePosition == stageCount) return
        val engine = convolution
        if (engine == null) {
            val count = stageCount - stagePosition
            output.begin(count, timeAt(stage.presentationTimeUs, stagePosition), frameAt(stage.firstFramePosition, stagePosition))
            System.arraycopy(stage.samples, stagePosition * 2, output.samples, 0, count * 2)
            stagePosition = stageCount; outputReady = true
            return
        }
        if (engine.availableOutputFrames > 0) { emitConvolution(); return }
        if (engine.bufferedInputFrames == 0) {
            convolutionTimeUs = timeAt(stage.presentationTimeUs, stagePosition)
            convolutionFrame = frameAt(stage.firstFramePosition, stagePosition)
        }
        val count = engine.queueInput(stage.samples, stagePosition, stageCount - stagePosition)
        dry.push(stage.samples, stagePosition, count)
        stagePosition += count
        emitConvolution()
    }

    private fun emitConvolution() {
        if (outputReady) return
        val count = checkNotNull(convolution).readOutput(output.samples, 0, OUTPUT_FRAMES)
        if (count == 0) return
        output.begin(count, convolutionTimeUs, convolutionFrame)
        var i = 0
        while (i < count) {
            val left = dry.takeLeft(); val right = dry.takeRight()
            output.samples[i * 2] = left * (1.0 - convolutionWet) + output.samples[i * 2] * convolutionMakeup * convolutionWet
            output.samples[i * 2 + 1] = right * (1.0 - convolutionWet) + output.samples[i * 2 + 1] * convolutionMakeup * convolutionWet
            i++
        }
        processNodes(output, convolutionIndex + 1, nodes.size)
        convolutionTimeUs = AUDIO_TIME_UNSET; convolutionFrame = AUDIO_TIME_UNSET
        outputReady = true
    }

    private fun processNodes(block: AudioBlock, from: Int, until: Int) {
        var index = from
        while (index < until) {
            val node = nodes[index++]
            if (node.bypass || node.wet == 0.0) { node.measure(block); continue }
            if (node.blends) System.arraycopy(block.samples, 0, wetScratch, 0, block.sampleCount)
            node.volume = relativeVolume; node.volumeFraction = volumeFraction; node.fullScaleDb = fullScaleDb
            node.process(block)
            if (node.blends) {
                var sample = 0
                while (sample < block.sampleCount) {
                    if (node.affectsChannel(sample and 1)) {
                        block.samples[sample] = wetScratch[sample] * (1.0 - node.wet) + block.samples[sample] * node.wet
                    }
                    sample++
                }
            }
            node.measure(block)
        }
    }

    fun queueEndOfStream(drainTail: Boolean = true) { ended = true; graph?.queueEndOfStream(drainTail) }
    fun reset() {
        front?.reset()
        graph?.reset()
        nodes.forEach { it.reset() }
        convolution?.reset(); dry.reset()
        stagePosition = 0; stageCount = 0; outputReady = false; ended = false
        convolutionTimeUs = AUDIO_TIME_UNSET; convolutionFrame = AUDIO_TIME_UNSET
    }

    // - preserve small effect histories by node id and kind
    fun copyNodeHistoriesFrom(previous: ProductionSerialRack) {
        require(previous.format == format)
        if (front != null && previous.front != null) front.copyStateFrom(previous.front)
        if (graph != null && previous.graph != null) graph.copyDelaysFrom(previous.graph)
        var i = 0
        while (i < nodes.size) {
            var j = 0
            while (j < previous.nodes.size) {
                if (nodes[i].id == previous.nodes[j].id && nodes[i].kind == previous.nodes[j].kind) {
                    nodes[i].copyState(previous.nodes[j]); break
                }
                j++
            }
            i++
        }
    }

    fun copyLegacyHistoryFrom(kernel: PrecisionEffectsKernel) {
        val first = nodes.firstOrNull()
        if (first is EffectsNode && first.kind == RackNodeKind.LEGACY_DSP) first.copyLegacyState(kernel)
    }

    private fun timeAt(time: Long, offset: Int): Long = if (time == AUDIO_TIME_UNSET) time else time + offset * 1_000_000L / format.sampleRate
    private fun frameAt(frame: Long, offset: Int): Long = if (frame == AUDIO_TIME_UNSET) frame else frame + offset

    companion object {
        const val INPUT_FRAMES = 256
        const val OUTPUT_FRAMES = 1024
        /** the limiter of the standard chain in the stage meters. */
        const val STANDARD_DSP = "legacy-dsp"
        const val STANDARD_CONVOLUTION = "legacy-convolution"
        const val STANDARD_LIMITER = "standard-limiter"

        // - prepare on the worker thread
        fun compile(rack: ProcessingRack, sampleRate: Int, impulse: ImpulseResponse?,
            impulseMap: Map<String, ImpulseResponse> = emptyMap(), relativeVolume: Double = 1.0,
            correction: HeadphoneCorrection? = null, fullScaleDb: Double = Double.NaN,
            volumeFraction: Double = Double.NaN): ProductionSerialRack {
            ProcessingRackCodec.validate(rack)
            val playable = RackAtRate(rack, sampleRate, impulse, impulseMap)
            val stages = playable.rack.nodes
            val routed = rack.usesGraph() || stages.any { it.runs && (it.kind == RackNodeKind.CONVOLUTION && playable.impulseOf(it) != null ||
                it.kind == RackNodeKind.LIMITER || it.phase != RackEqPhase.MINIMUM || it.kind == RackNodeKind.LEGACY_DSP && it.audio.dspLimiterEnabled ||
                it.kind in listOf(RackNodeKind.DELAY, RackNodeKind.LEGACY_DSP) && (it.audio.dspDelayLeftMs > 0f || it.audio.dspDelayRightMs > 0f)) }
            require(rack.nodes.size <= 16 && rack.nodes.map { it.id }.distinct().size == rack.nodes.size)
            require(rack.nodes.count { it.kind == RackNodeKind.CONVOLUTION } <= 4)
            require(rack.nodes.filter { it.kind == RackNodeKind.EQ || it.kind == RackNodeKind.LEGACY_DSP }
                .sumOf { it.audio.dspParametric.size } <= ProcessingRackCodec.MAX_TOTAL_PARAMETRIC_BANDS)
            require(rack.nodes.sumOf(ProcessingRackCodec::sectionCount) <= ProcessingRackCodec.MAX_BIQUAD_SECTIONS)
            require(rack.nodes.all { it.audio.dspParametric.size <= ProcessingRackCodec.MAX_PARAMETRIC_BANDS })
            require(rack.nodes.all { it.wet.isFinite() && it.wet in 0f..1f && it.audio.dspGraphicBands.size <= 31 })
            require(rack.nodes.none { it.kind == RackNodeKind.LEGACY_DSP && it.audio.dspParametric.size > ProcessingRackCodec.MAX_LEGACY_PARAMETRIC_BANDS })
            require(rack.nodes.all { it.kind == RackNodeKind.EQ || it.eqChannel == RackEqChannel.BOTH })
            val format = AudioStreamFormat(sampleRate, ChannelLayout.STEREO)
            val nodes = stages.map { spec -> when (spec.kind) {
                RackNodeKind.EQ -> if (spec.runs && spec.phase != RackEqPhase.MINIMUM) PhasedEqNode(spec, sampleRate) else EqNode(spec, sampleRate)
                RackNodeKind.CONVOLUTION -> {
                    val ir = playable.impulseOf(spec)
                    if (routed && ir != null && spec.runs) SyncConvolutionNode(spec, ir, sampleRate) else PassiveNode(spec)
                }
                // a stage that is off needs no delay memory
                RackNodeKind.SPACE, RackNodeKind.MODULATION -> if (spec.runs) AdvancedNode(spec, sampleRate) else PassiveNode(spec)
                RackNodeKind.UTILITY, RackNodeKind.DYNAMIC_EQ, RackNodeKind.MULTIBAND, RackNodeKind.LOUDNESS, RackNodeKind.DYNAMICS, RackNodeKind.TONE -> AdvancedNode(spec, sampleRate)
                RackNodeKind.LIMITER -> LimiterNode(spec.id, spec.bypass, spec.wet.toDouble(), sampleRate, spec.audio.dspLimiterCeilingDb.toDouble())
                RackNodeKind.ALIGNMENT_DELAY -> AlignmentNode(spec, sampleRate)
                RackNodeKind.SATURATION -> if ((spec.oversampling ?: 1) > 1) OversampledNode(spec, sampleRate) else EffectsNode(spec.id, spec.kind, spec.bypass, spec.wet.toDouble(), format, params(spec.kind, spec.audio))
                else -> EffectsNode(spec.id, spec.kind, spec.bypass, spec.wet.toDouble(), format, params(spec.kind, spec.audio))
            } }.toTypedArray()
            val index = stages.indexOfFirst { it.kind == RackNodeKind.CONVOLUTION && it.runs }
            val spec = stages.getOrNull(index)
            val convolver = if (!routed && spec != null && spec.impulseId == null && impulse != null) convolver(impulse, sampleRate) else null
            val front = correction?.let { CorrectionStage(it, sampleRate) }
            val headroom = if (rack.autoHeadroom) RackHeadroomAnalyzer.analyze(playable.rack, sampleRate, impulse, impulseMap, front?.nodes.orEmpty()) else null
            return ProductionSerialRack(format, (headroom?.description()?.plus(" → ") ?: "") +
                (if (rack.usesGraph()) "Routed graph · " else "") + stages.joinToString(if (rack.usesGraph()) " · " else " → ") {
                it.kind.name.replace('_', ' ') + (if (it.eqChannel == RackEqChannel.BOTH) "" else " [${it.eqChannel.name.lowercase().replaceFirstChar { c -> c.uppercase() }}]") + playable.note(it)
            }, true, nodes, index, convolver, spec?.wet?.toDouble() ?: 1.0,
                10.0.pow((spec?.audio?.dspConvMakeupDb ?: 0f).toDouble() / 20.0),
                when {
                    stages.any { it.kind == RackNodeKind.CONVOLUTION && it.runs && playable.impulseOf(it) == null } -> "An impulse response is unavailable; its stage is bypassed"
                    playable.impulseSkipped -> "An impulse response is too long at this sample rate; its stage is bypassed"
                    else -> null
                }, headroom,
                if (routed) ParallelSchedule(playable.rack, format, nodes, headroom?.gain ?: 1.0) else null, front).also { it.relativeVolume = relativeVolume; it.volumeFraction = volumeFraction; it.fullScaleDb = fullScaleDb }
        }

        fun compileLegacy(sampleRate: Int, params: DspParams, enabled: Boolean,
            convolutionEnabled: Boolean, makeupDb: Float, impulse: ImpulseResponse?,
            correction: HeadphoneCorrection? = null): ProductionSerialRack {
            val format = AudioStreamFormat(sampleRate, ChannelLayout.STEREO)
            // a channel delay never made the tracks of the standard chain longer
            val effect = EffectsNode(STANDARD_DSP, RackNodeKind.LEGACY_DSP, !enabled, 1.0, format, params.copy(limiterEnabled = false), keepsLength = true)
            val specs = mutableListOf(ProcessingRackNode(STANDARD_DSP, "Legacy DSP", RackNodeKind.LEGACY_DSP))
            val nodes = mutableListOf<Node>(effect)
            if (convolutionEnabled && impulse != null) {
                specs += ProcessingRackNode(STANDARD_CONVOLUTION, "Convolution", RackNodeKind.CONVOLUTION, audio = AudioPrefs(dspConvMakeupDb = makeupDb))
                nodes += SyncConvolutionNode(specs.last(), impulse, sampleRate)
            }
            if (enabled && params.limiterEnabled) {
                specs += ProcessingRackNode(STANDARD_LIMITER, "Limiter", RackNodeKind.LIMITER)
                nodes += LimiterNode(STANDARD_LIMITER, false, 1.0, sampleRate, params.limiterCeilingDb.toDouble())
            }
            val all = nodes.toTypedArray()
            val description = if (correction != null && !enabled && all.size == 1) "No equalizer or rack" else "Legacy processing"
            return ProductionSerialRack(format, description, false, all, all.size, null, 1.0, 1.0,
                graph = if (all.size > 1) ParallelSchedule(ProcessingRack(nodes = specs), format, all, 1.0) else null,
                front = correction?.let { CorrectionStage(it, sampleRate) })
        }

        internal fun params(kind: RackNodeKind, a: AudioPrefs): DspParams {
            val neutral = DspParams(limiterEnabled = false)
            return when (kind) {
                RackNodeKind.LEGACY_DSP -> {
                    val layout = DspCoeffBuilder.graphicLayout(a.dspGraphicLayout, a.dspGraphicBands)
                    DspParams(graphic = a.dspGraphicBands.toFloatArray(), graphicFreqs = layout.freqs, graphicQ = layout.q,
                        parametric = a.dspParametric.map { DspBand.from(it) },
                        preampDb = a.dspPreampDb, balance = a.dspBalance, width = a.dspWidth,
                        crossfeed = a.dspCrossfeed, saturation = a.dspSaturation,
                        delayLeftMs = a.dspDelayLeftMs, delayRightMs = a.dspDelayRightMs,
                        trimLeftDb = a.dspTrimLeftDb, trimRightDb = a.dspTrimRightDb,
                        limiterEnabled = a.dspLimiterEnabled, limiterCeilingDb = a.dspLimiterCeilingDb,
                        compEnabled = a.dspCompEnabled, compThreshDb = a.dspCompThreshDb, compRatio = a.dspCompRatio, curve = a.dspEqCurve,
                        crossfeedModel = a.dspCrossfeedModel)
                }
                RackNodeKind.GAIN -> neutral.copy(preampDb = a.dspPreampDb)
                RackNodeKind.SATURATION -> neutral.copy(saturation = a.dspSaturation)
                RackNodeKind.STEREO -> neutral.copy(balance = a.dspBalance, width = a.dspWidth, trimLeftDb = a.dspTrimLeftDb, trimRightDb = a.dspTrimRightDb)
                RackNodeKind.CROSSFEED -> neutral.copy(crossfeed = a.dspCrossfeed, crossfeedModel = a.dspCrossfeedModel)
                RackNodeKind.COMPRESSOR -> neutral.copy(compEnabled = true, compThreshDb = a.dspCompThreshDb, compRatio = a.dspCompRatio)
                RackNodeKind.DELAY -> neutral.copy(delayLeftMs = a.dspDelayLeftMs, delayRightMs = a.dspDelayRightMs)
                else -> neutral
            }
        }

        private fun convolver(impulse: ImpulseResponse, rate: Int): PrecisionConvolver = impulse.createConvolver(rate, OUTPUT_FRAMES)
    }
}
