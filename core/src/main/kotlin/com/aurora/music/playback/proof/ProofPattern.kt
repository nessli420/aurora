package com.aurora.music.playback.proof

/** a test signal at -36 dBFS that uses every low bit, differs between the sides and tells its position every 256 frames. */
object ProofPattern {
    const val MARK_FRAMES = 256

    /** an integer of [bits] bits. */
    fun sample(frame: Long, channel: Int, bits: Int): Int {
        val amplitude = 1L shl (bits - 7)
        val block = frame / MARK_FRAMES
        if (frame % MARK_FRAMES == 0L) return (if (channel == 0) block % amplitude else -1 - block % amplitude).toInt()
        return (mix(frame * 2 + channel) and (2 * amplitude - 1)).toInt() - amplitude.toInt()
    }

    private fun mix(seed: Long): Long {
        var z = (seed + 1) * -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
}
