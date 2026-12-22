package com.aurora.music.playback.network

/**
 * Tells a receiver that is gone from one that missed a question or two on weak Wi-Fi. It plays on either way, so the
 * session only ends after a longer silence.
 */
class ReceiverSilence(private val lostAfterMs: Long = 15_000, private val attempts: Int = 3) {
    private var misses = 0
    private var since = 0L

    fun answered() { misses = 0 }

    /** Counts a question without an answer, true once the receiver is lost. [nowMs] must not run while the phone sleeps. */
    fun missed(nowMs: Long): Boolean {
        if (misses++ == 0) since = nowMs
        return misses >= attempts && nowMs - since >= lostAfterMs
    }
}
