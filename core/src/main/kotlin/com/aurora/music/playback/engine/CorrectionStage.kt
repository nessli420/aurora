package com.aurora.music.playback.engine

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqChannel
import com.aurora.music.data.RackNodeKind
import java.util.Locale
import kotlin.math.pow

/** The correction pinned to an output, in front of the listener's own sound, at one sample rate. */
internal class CorrectionStage(val correction: HeadphoneCorrection, rate: Int) {
    private val filters = listOf(RackEqChannel.BOTH to correction.eq.bands, RackEqChannel.LEFT to correction.eq.left, RackEqChannel.RIGHT to correction.eq.right)
        .filter { it.second.isNotEmpty() }.map { (channel, bands) -> filterNode(channel, bands) }
    // its own boosts never go over full scale, whatever preamp it came with
    val preampDb = minOf(correction.eq.preampDb.toDouble(),
        -RackHeadroomAnalyzer.analyze(ProcessingRack(nodes = filters, autoHeadroom = false), rate, null).estimatedBoostDb.coerceIn(0.0, 600.0)) + 0.0
    private val gain = 10.0.pow(preampDb / 20.0)
    private val stages = Array(filters.size) { EqNode(filters[it], rate) }

    /** the same as rack stages, for the headroom of what follows. */
    val nodes: List<ProcessingRackNode> = listOf(ProcessingRackNode("$ID-gain", NAME, RackNodeKind.GAIN,
        audio = AudioPrefs(dspPreampDb = preampDb.toFloat()))) + filters

    val description: String = correction.title + String.format(Locale.US, " (%.1f dB", preampDb) +
        (if (correction.eq.preampDb - preampDb > .05) ", lowered so its boosts fit)" else ")")

    fun process(block: AudioBlock) {
        if (gain != 1.0) for (i in 0 until block.sampleCount) block.samples[i] *= gain
        var i = 0
        while (i < stages.size) stages[i++].process(block)
    }

    fun reset() = stages.forEach { it.reset() }

    fun copyStateFrom(previous: CorrectionStage) {
        for (stage in stages) for (old in previous.stages) if (stage.id == old.id) stage.copyState(old)
    }

    private fun filterNode(channel: RackEqChannel, bands: List<ParamBand>) = ProcessingRackNode("$ID-${channel.name}", NAME, RackNodeKind.EQ,
        audio = AudioPrefs(dspGraphicBands = emptyList(), dspParametric = bands, dspEqCurve = correction.curve), eqChannel = channel)

    companion object {
        private const val NAME = "Headphone correction"
        private const val ID = "headphone-correction"
    }
}
