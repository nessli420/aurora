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
    val rack: ProcessingRack
    val impulseSkipped: Boolean get() = nodes.any { it.kind == RackNodeKind.CONVOLUTION && it.id in skipped }

    init {
        for (i in nodes.indices) if (nodes[i].runs && highestFrequency(nodes[i]) >= rate * .5) skip(i, "above half the sample rate")
        while (nodes.sumOf(::oversampledFrames) > OVERSAMPLED_FRAMES) {
            val i = nodes.indices.filter { nodes[it].kind == RackNodeKind.SATURATION && oversampledFrames(nodes[it]) > 0 }
                .maxByOrNull { nodes[it].oversampling ?: 1 } ?: break
            val factor = (nodes[i].oversampling ?: 1) / 2
            nodes[i] = nodes[i].copy(oversampling = factor); oversampling[nodes[i].id] = factor
        }
        keepWithin(OVERSAMPLED_FRAMES, "too much oversampling at this sample rate", ::oversampledFrames)
        keepWithin(DELAY_SAMPLES, "too much delay memory at this sample rate", ::delaySamples)
        keepWithin(PrecisionConvolver.MAX_IR_FRAMES * 2L, "impulse response too long at this sample rate", ::impulseSamples)
        rack = saved.copy(nodes = nodes)
    }

    fun impulseOf(node: ProcessingRackNode): ImpulseResponse? = if (node.impulseId == null) shared else impulses[node.impulseId]

    fun note(node: ProcessingRackNode): String = when {
        node.id in skipped -> " (unavailable: ${skipped[node.id]})"
        !node.runs -> " (bypassed)"
        node.kind == RackNodeKind.CONVOLUTION && impulseOf(node) == null -> " (unavailable: no impulse response)"
        node.wet < 1f -> " (${(node.wet * 100).toInt()}% wet)"
        else -> ""
    } + (oversampling[node.id]?.let { " ($it× oversampling at this sample rate)" } ?: "")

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

    private fun oversampledFrames(node: ProcessingRackNode): Long = if (!node.runs) 0L else when (node.kind) {
        RackNodeKind.SATURATION -> (node.oversampling ?: 1).let { if (it > 1) it.toLong() * rate else 0L }
        RackNodeKind.TONE -> (node.tone ?: RackTone()).let { if (it.mode != RackToneMode.BASS && it.amount > 0 && it.driveDb > 0) 2L * rate else 0L }
        else -> 0L
    }

    private fun delaySamples(node: ProcessingRackNode): Long = if (!node.runs) 0L else when (node.kind) {
        RackNodeKind.SPACE -> (node.space ?: RackSpace()).let {
            (it.timeMs / 1000 * rate * 2 + rate * .35).toLong() + if (it.mode == RackSpaceMode.REVERB) ReverbKernel.storageSamples(rate) else 0L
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
