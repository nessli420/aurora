package com.aurora.music.playback.engine

import kotlin.math.abs

/** the room goes on after the last sample until it is quiet, or fades out when that takes too long. */
class ReverbRingOut(private val reverb: ReverbKernel) {
    @Volatile private var rate = 0
    private var frames = 0
    private var left = -1 // not known before the last block has gone through the reverb
    private var quietFrames = 0
    val tailFrames: Int get() = minOf(reverb.tailFrames, rate * MAX_SECONDS)
    val pending: Boolean get() = if (left < 0) tailFrames > 0 else left > 0
    /** how many frames it has given. */
    val position: Int get() = if (left < 0) 0 else frames - left

    fun configure(sampleRate: Int) { rate = sampleRate; reset() }

    fun reset() { left = -1; quietFrames = 0 }

    /** puts the next part into [target], or gives false when there is nothing left to hear. */
    fun next(target: AudioBlock, timeUs: Long = AUDIO_TIME_UNSET, framePosition: Long = AUDIO_TIME_UNSET): Boolean {
        if (left < 0) { frames = tailFrames; left = frames }
        if (left == 0) return false
        val count = minOf(left, target.capacityFrames)
        target.begin(count, timeUs, framePosition)
        target.samples.fill(0.0, 0, count * 2)
        reverb.process(target)
        val fade = frames / 3 + 1
        var peak = 0.0
        for (i in 0 until count) {
            val gain = minOf(1.0, (left - i).toDouble() / fade)
            for (sample in i * 2..i * 2 + 1) {
                target.samples[sample] *= gain
                peak = maxOf(peak, abs(target.samples[sample]))
            }
        }
        quietFrames = if (peak < FLOOR) quietFrames + count else 0
        left = if (quietFrames >= rate / 4) 0 else left - count
        return true
    }

    private companion object {
        const val MAX_SECONDS = 5
        const val FLOOR = 3e-5 // -90 dB
    }
}
