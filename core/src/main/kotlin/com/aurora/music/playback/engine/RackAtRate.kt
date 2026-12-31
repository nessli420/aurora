package com.aurora.music.playback.engine

import com.aurora.music.data.*
import com.aurora.music.playback.ImpulseResponse

internal val ProcessingRackNode.runs: Boolean get() = !bypass && wet > 0f

// a rack as it can run at one sample rate: a stage that is too much there is passed over instead of taking the whole rack with it.
// the saved rack stays as it is
internal class RackAtRate(saved: ProcessingRack, private val rate: Int, private val shared: ImpulseResponse?,
    private val impulses: Map<String, ImpulseResponse>) {
    private val nodes = saved.nodes.toMutableList()
    private val skipped = HashMap<String, String>()
    private val oversampling = HashMap<String, Int>()
    private val minimumPhase = HashSet<String>()
    val rack: ProcessingRack
    val impulseSkipped: Boolean get() = nodes.any { it.kind == RackNodeKind.CONVOLUTION && it.id in skipped }

    init {
        for (i in nodes.indices) if (nodes[i].runs && highestFrequency(nodes[i]) >= rate * .5) skip(i, "above half the sample rate")
        while (nodes.sumOf(::oversampledFrames) > OVERSAMPLED_FRAMES) {
            // a tone stage has no version without oversampling
            val i = nodes.indices.filter { factor(nodes[it]) > if (nodes[it].kind == RackNodeKind.TONE) 2 else 1 }.maxByOrNull { factor(nodes[it]) } ?: break
            val factor = factor(nodes[i]) / 2
            nodes[i] = if (nodes[i].kind == RackNodeKind.TONE) nodes[i].copy(tone = nodes[i].tone?.copy(oversampling = factor)) else nodes[i].copy(oversampling = factor)
            oversampling[nodes[i].id] = factor
        }
        keepWithin(OVERSAMPLED_FRAMES, "too much oversampling at this sample rate", ::oversampledFrames)
        keepWithin(DELAY_SAMPLES, "too much delay memory at this sample rate", ::delaySamples)
        keepWithin(PrecisionConvolver.MAX_IR_FRAMES * 2L, "impulse response too long at this sample rate", ::impulseSamples)
        var left = PrecisionConvolver.MAX_IR_FRAMES * 2L - nodes.sumOf(::impulseSamples)
        for (i in nodes.indices) if (nodes[i].runs && nodes[i].phase != RackEqPhase.MINIMUM) {
            left -= PhasedEq.frames(rate) * 2L
            // the curve matters more than the phase
            if (left < 0) { minimumPhase += nodes[i].id; nodes[i] = nodes[i].copy(eqPhase = null) }
        }
        rack = saved.copy(nodes = nodes)
    }

    fun impulseOf(node: ProcessingRackNode): ImpulseResponse? = if (node.impulseId == null) shared else impulses[node.impulseId]

    fun note(node: ProcessingRackNode): String = when {
        node.id in skipped -> " (unavailable: ${skipped[node.id]})"
        !node.runs -> " (bypassed)"
        node.kind == RackNodeKind.CONVOLUTION && impulseOf(node) == null -> " (unavailable: no impulse response)"
        node.wet < 1f -> " (${(node.wet * 100).toInt()}% wet)"
        else -> ""
    } + phaseNote(node) + (if (node.runs && node.loudness?.curve == RackLoudnessCurve.ISO_226) " (ISO 226)" else "") + (oversampling[node.id]?.let { " ($it× oversampling at this sample rate)" } ?: "")

    private fun phaseNote(node: ProcessingRackNode): String = when {
        node.id in minimumPhase -> " (minimum phase: too much convolution at this sample rate)"
        !node.runs || node.phase == RackEqPhase.MINIMUM -> ""
        else -> " (${node.phase.name.lowercase()} phase, ${Math.round(PhasedEq.latencyMs(node.phase, rate))} ms)"
    }

    private fun skip(index: Int, reason: String) {
        skipped[nodes[index].id] = reason
        nodes[index] = nodes[index].copy(bypass = true)
    }

    // the first stages get what there is, the ones that no longer fit are left out
    private fun keepWithin(budget: Long, reason: String, cost: (ProcessingRackNode) -> Long) {
        var left = budget
        for (i in nodes.indices) {
            val needed = cost(nodes[i])
            if (needed > left) skip(i, reason) else left -= needed
        }
    }

    private fun highestFrequency(node: ProcessingRackNode): Double = when (node.kind) {
        RackNodeKind.DYNAMIC_EQ -> (node.dynamic ?: RackDynamicEq()).let { maxOf(it.frequencyHz, it.detectorHz) }
        RackNodeKind.MULTIBAND -> (node.multiband ?: RackMultiband()).highHz
        else -> 0.0
    }

    private fun factor(node: ProcessingRackNode): Int = if (!node.runs) 1 else when (node.kind) {
        RackNodeKind.SATURATION -> node.oversampling ?: 1
        RackNodeKind.TONE -> (node.tone ?: RackTone.STORED).let { if (it.bends) it.oversampling else 1 }
        else -> 1
    }

    private fun oversampledFrames(node: ProcessingRackNode): Long = factor(node).let { if (it > 1) it.toLong() * rate else 0L }

    private fun delaySamples(node: ProcessingRackNode): Long = if (!node.runs) 0L else when (node.kind) {
        RackNodeKind.SPACE -> (node.space ?: RackSpace()).let {
            if (it.mode == RackSpaceMode.REVERB) ReverbKernel.storageSamples(rate) else (it.timeMs / 1000 * rate * 2).toLong()
        }
        RackNodeKind.MODULATION -> (rate * .12).toLong()
        else -> 0L
    }

    private fun impulseSamples(node: ProcessingRackNode): Long {
        val impulse = (if (node.kind == RackNodeKind.CONVOLUTION && node.runs) impulseOf(node) else null) ?: return 0L
        val frames = BandlimitedResampler.impulseFrames(impulse.frameCount, impulse.sampleRate, rate)
        return if (frames > PrecisionConvolver.MAX_IR_FRAMES) Long.MAX_VALUE else frames * if (impulse.trueStereo) 4 else 2
    }

    private companion object {
        const val OVERSAMPLED_FRAMES = 16L * 96_000
        const val DELAY_SAMPLES = 4_000_000L
    }
}
