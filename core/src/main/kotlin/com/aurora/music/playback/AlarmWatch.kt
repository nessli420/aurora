package com.aurora.music.playback

import com.aurora.music.data.Autoplay
import com.aurora.music.model.Song

/**
 * Listens along with the wake-up alarm until somebody ends it. The phone's own alarm sound comes in whenever its music
 * can't be heard, whatever broke it and however late, and leaves again once music plays steadily.
 */
class AlarmWatch(firedAtMs: Long) {
    /** [NONE] won't come any more, [WAITING] is still being looked for or loaded. */
    enum class Music { NONE, WAITING, PLAYING }
    enum class Step { KEEP, RING, QUIET, END }

    private var heardAt = firedAtMs
    private var playingSince: Long? = null
    private var ringingSince: Long? = null
    private var callSince: Long? = null
    private var wasOffThePhone = false

    fun check(nowMs: Long, music: Music): Step {
        val since = if (music == Music.PLAYING) playingSince ?: nowMs else null
        playingSince = since
        // a broken stream starts every time, so starting alone doesn't wake anybody
        val steady = since != null && nowMs - since >= STEADY_MS
        if (steady) heardAt = nowMs
        val rings = ringingSince
        return when {
            rings != null && steady -> { ringingSince = null; Step.QUIET }
            rings != null -> if (nowMs - rings >= RING_MS) Step.END else Step.KEEP
            music == Music.NONE || music == Music.WAITING && nowMs - heardAt >= WAIT_MS -> { ringingSince = nowMs; Step.RING }
            else -> Step.KEEP
        }
    }

    /** Soft at first during a call, as the phone may be at an ear. One left on overnight must not keep it that way. */
    fun gain(nowMs: Long, inCall: Boolean): Float {
        val since = if (inCall) callSince ?: nowMs else null
        callSince = since
        return if (since != null && nowMs - since < CALL_MS) CALL_GAIN else 1f
    }

    /** Whoever answers the phone while the alarm is on is awake. */
    fun tookCall(onThePhone: Boolean): Boolean {
        if (!onThePhone) wasOffThePhone = true
        return onThePhone && wasOffThePhone
    }

    companion object {
        const val WAIT_MS = 20_000L
        const val STEADY_MS = 3_000L
        const val RING_MS = 10 * 60_000L
        const val CALL_MS = 60_000L
        const val CALL_GAIN = 0.125f

        /** Liked songs that can play right now, or else downloads. Books and episodes would lose the place reached in them. */
        suspend fun songs(liked: List<Song>, downloads: suspend () -> List<Song>, playable: (Song) -> Boolean, visible: (List<Song>) -> List<Song>): List<Song> =
            visible(liked.filter { Autoplay.follows(it) && playable(it) }).ifEmpty { visible(downloads().filter(Autoplay::follows)) }

        /** The step a silenced alarm volume is raised to, or null when it can be heard. */
        fun audibleStep(step: Int, max: Int): Int? = if (step > 0) null else (max * 2 + 4) / 5

        /** A phone's default sound can be none at all or a file that is gone, which shows only when it is played. */
        fun <T, R : Any> firstThatStarts(sounds: List<T>, start: (T) -> R): R? = sounds.firstNotNullOfOrNull { runCatching { start(it) }.getOrNull() }
    }
}
