package com.aurora.music.playback

/**
 * What to do with a song that can't be played on. One that broke part way is opened again where it stopped, one that
 * doesn't play at all is skipped. A song that would only follow itself (repeat all with one song queued) is never
 * "skipped" back to its own start, and playback stops after [maxSkips] songs in a row.
 */
class PlaybackRecovery(private val maxSkips: Int = 5, private val realPlaybackMs: Long = 5_000) {
    enum class Step { REOPEN, SKIP, STOP }

    private var heardMs = 0L
    private var skips = 0

    /** The current song played for another [ms]; starting alone doesn't count, a broken stream starts every time. */
    fun heard(ms: Long) {
        heardMs += ms
        if (heardMs >= realPlaybackMs) skips = 0
    }

    /** Another song is current, and the last one's playing time says nothing about it. */
    fun songChanged() { heardMs = 0L }

    fun failed(otherSongNext: Boolean): Step {
        val broke = heardMs >= realPlaybackMs
        heardMs = 0L
        return when {
            broke -> Step.REOPEN
            otherSongNext && skips < maxSkips -> { skips++; Step.SKIP }
            else -> { skips = 0; Step.STOP }
        }
    }

    companion object {
        /**
         * Whether another song may take the place of one that can't be played. A book stays in the file where it was left, a song
         * on repeat would hand its repeat over, and while a server can't be reached ([connectionLost]) one that comes from there
         * too ([nextNeedsIt]) would only fail as well.
         */
        fun mayMoveOn(playing: Boolean, repeatOne: Boolean, sameBook: Boolean, connectionLost: Boolean = false, nextNeedsIt: Boolean = false): Boolean =
            playing && !repeatOne && !sameBook && !(connectionLost && nextNeedsIt)
    }
}
