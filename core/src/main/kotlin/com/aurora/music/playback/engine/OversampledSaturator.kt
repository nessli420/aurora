package com.aurora.music.playback.engine

import kotlin.math.min
import kotlin.math.tanh

class OversampledSaturator(val factor: Int, private val drive: Double, sampleRate: Int) {
    init { require(factor in listOf(2, 4, 8) && drive.isFinite() && drive in 0.0..1.0) }
    val latencyFrames: Int = Oversampler.latencyFrames(factor)
    val tailFrames: Int = if (drive == 0.0) latencyFrames else latencyFrames * 2
    private val oversamplers = Array(if (drive == 0.0) 0 else 2) { Oversampler(factor) }
    // without drive there is nothing to bend, only the delay stays
    private val delay = FrameDelay(if (drive == 0.0) latencyFrames else 0)
    private val chunk = DoubleArray(Oversampler.MAX_FRAMES)
    private val dc = Array(2) { DcBlocker(sampleRate) }

    fun process(block: AudioBlock) {
        require(block.format.channelCount == 2)
        if (drive == 0.0) { delay.process(block.samples, block.frameCount); return }
        val k = 1.0 + 5.0 * drive
        val lopsided = drive * 0.2
        var start = 0
        while (start < block.frameCount) {
            val count = min(Oversampler.MAX_FRAMES, block.frameCount - start)
            for (channel in 0..1) {
                val first = start * 2 + channel
                for (i in 0 until count) chunk[i] = block.samples[first + i * 2]
                val raised = oversamplers[channel].raise(chunk, count)
                for (i in 0 until count * factor) {
                    val saturated = tanh(k * raised[i]) / k
                    raised[i] = saturated + lopsided * saturated * saturated
                }
                oversamplers[channel].lower(chunk, count)
                for (i in 0 until count) block.samples[first + i * 2] = dc[channel].next(chunk[i])
            }
            start += count
        }
    }

    fun reset() { oversamplers.forEach { it.reset() }; delay.reset(); dc.forEach { it.reset() } }

    fun copyStateFrom(previous: OversampledSaturator): Boolean {
        if (factor != previous.factor || drive != previous.drive) return false
        for (i in oversamplers.indices) oversamplers[i].copyStateFrom(previous.oversamplers[i])
        delay.copyStateFrom(previous.delay)
        for (channel in 0..1) dc[channel].copyStateFrom(previous.dc[channel])
        return true
    }
}
