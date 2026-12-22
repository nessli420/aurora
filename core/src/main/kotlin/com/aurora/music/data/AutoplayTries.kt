package com.aurora.music.data

/**
 * Whether autoplay may ask for more after the last song. Once it has them that was that, but when nothing came back, with the
 * connection away for a moment, it asks again: after a while, each time a longer one, and once more when the song is over.
 */
class AutoplayTries(private val firstWaitMs: Long = 30_000) {
    private var last: Any? = null
    private var againAt: Long? = null
    private var waitMs = firstWaitMs
    private var triedAtEnd = false

    fun due(song: Any, ended: Boolean, nowMs: Long): Boolean =
        song != last || againAt.let { it != null && (nowMs >= it || ended && !triedAtEnd) }

    fun begin(song: Any, ended: Boolean) {
        if (song != last) {
            last = song
            waitMs = firstWaitMs
            triedAtEnd = false
        }
        againAt = null
        if (ended) triedAtEnd = true
    }

    fun foundNothing(nowMs: Long) {
        againAt = nowMs + waitMs
        waitMs *= 2
    }

    fun reset() { last = null }
}
