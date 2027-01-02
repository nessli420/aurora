package com.aurora.music.playback.proof

/** how much the check keeps in memory. */
data class ProofPlan(val windowFrames: Int, val referenceBytes: Int, val outputBytes: Int) {
    companion object {
        const val DESKTOP_LIMIT = 48L shl 20
        const val ANDROID_LIMIT = 12L shl 20
        // the largest block of flac
        private const val BLOCK = 65_535L

        /** [queuedFrames] is all that can wait between the decoder and the point of the check. Null where that is more than [limit] bytes hold. */
        fun of(rate: Int, channels: Int, queuedFrames: Long, limit: Long): ProofPlan? {
            val frame = channels * 4L
            val window = queuedFrames + rate + BLOCK
            val room = limit - window * frame
            // a start fills the whole queue at once; the eighth is for the headers
            fun ring(frames: Long) = frames * frame * 9 / 8 + ProofRing.NOTES
            val least = rate / 2 + BLOCK
            if (room < ring(least)) return null
            return ProofPlan(window.toInt(), minOf(ring(queuedFrames + least), room).toInt(), maxOf(1L shl 20, rate / 2 * 8L).toInt() + ProofRing.NOTES)
        }
    }
}
