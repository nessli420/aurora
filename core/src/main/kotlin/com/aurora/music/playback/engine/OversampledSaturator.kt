package com.aurora.music.playback.engine

import kotlin.math.*

class OversampledSaturator(val factor: Int, private val drive: Double, sampleRate: Int) {
    init { require(factor in listOf(2, 4, 8) && drive.isFinite() && drive in 0.0..1.0) }
    val latencyFrames: Int = 32
    val tailFrames: Int = latencyFrames * 2
    private val half = 16 * factor
    private val coefficients = DoubleArray(half * 2 + 1) { i ->
        val x = i - half
        val a = PI * 0.94 * x / factor
        val window = 0.42 + 0.5 * cos(PI * x / half) + 0.08 * cos(2 * PI * x / half)
        (if (x == 0) 0.94 / factor else sin(a) / (PI * x)) * window
    }.also { val sum = it.sum(); for (i in it.indices) it[i] /= sum }
    // every sample is stored twice, one ring apart, so reading back a whole filter never wraps
    private val ring = coefficients.size
    private val up = Array(2) { DoubleArray(ring * 2) }
    private val down = Array(2) { DoubleArray(ring * 2) }
    private var position = 0
    private val dc = Array(2) { DcBlocker(sampleRate) }

    fun process(block: AudioBlock) {
        require(block.format.channelCount == 2)
        val k = 1.0 + 5.0 * drive
        for (frame in 0 until block.frameCount) {
            val left = block.samples[frame * 2]; val right = block.samples[frame * 2 + 1]
            for (phase in 0 until factor) {
                val newest = position + ring
                for (channel in 0..1) {
                    val raised = up[channel]; val shaped = down[channel]
                    val value = if (phase == 0) (if (channel == 0) left else right) * factor else 0.0
                    raised[position] = value; raised[newest] = value
                    var interpolated = 0.0
                    var tap = phase
                    while (tap < ring) {
                        interpolated += coefficients[tap] * raised[newest - tap]
                        tap += factor
                    }
                    val saturated = if (drive == 0.0) interpolated else tanh(k * interpolated) / k
                    val output = if (drive == 0.0) saturated else saturated + drive * 0.2 * saturated * saturated
                    shaped[position] = output; shaped[newest] = output
                    if (phase == 0) {
                        var filtered = 0.0
                        for (tap in 0 until ring) filtered += coefficients[tap] * shaped[newest - tap]
                        block.samples[frame * 2 + channel] = if (drive == 0.0) filtered else dc[channel].next(filtered)
                    }
                }
                position = (position + 1) % ring
            }
        }
    }

    fun reset() { up.forEach { it.fill(0.0) }; down.forEach { it.fill(0.0) }; dc.forEach { it.reset() }; position = 0 }

    fun copyStateFrom(previous: OversampledSaturator): Boolean {
        if (factor != previous.factor || drive != previous.drive) return false
        for (channel in 0..1) {
            previous.up[channel].copyInto(up[channel])
            previous.down[channel].copyInto(down[channel])
            dc[channel].copyStateFrom(previous.dc[channel])
        }
        position = previous.position
        return true
    }
}
