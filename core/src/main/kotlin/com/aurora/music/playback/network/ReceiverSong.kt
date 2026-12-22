package com.aurora.music.playback.network

/** How a song ended on a receiver. [TAKEN]: stopped or replaced over there, so playing on means sending it again. */
enum class SongEnd { FINISHED, FAILED, TAKEN }

/** Where a song should be by now, going by the last time the receiver said so. [clock] also runs while the phone sleeps. */
internal class SongClock(startMs: Long, private val clock: () -> Long) {
    var reportedMs = startMs; private set
    private var at = clock()
    private var running = false
    val nowMs: Long get() = reportedMs + if (running) clock() - at else 0

    fun reported(positionMs: Long, running: Boolean) {
        reportedMs = positionMs
        at = clock()
        this.running = running
    }

    // answers come late and in whole seconds
    fun atEnd(durationMs: Long) = durationMs > 0 && nowMs >= durationMs - END_TOLERANCE_MS

    private companion object { const val END_TOLERANCE_MS = 5_000L }
}

/**
 * What became of the song a Chromecast holds under [contentId]. How it ended is part of a single status update, the
 * next one can already be without the song, so each of them has to pass through here. The numbers are the ones of
 * the Cast library's MediaStatus.
 */
class CastSong(private val contentId: String?, startMs: Long, private val durationMs: Long, clock: () -> Long) {
    private val progress = SongClock(startMs, clock)
    var end: SongEnd? = null; private set
    val positionMs: Long get() = progress.reportedMs

    /** [currentId] is null when the Chromecast has no song at all. */
    fun update(currentId: String?, playerState: Int, idleReason: Int, positionMs: Long) {
        when {
            currentId == null || contentId != null && currentId != contentId -> if (end == null) {
                end = if (currentId == null && progress.atEnd(durationMs)) SongEnd.FINISHED else SongEnd.TAKEN
            }
            playerState in ACTIVE_STATES -> {
                progress.reported(positionMs, playerState == STATE_PLAYING)
                end = null
            }
            playerState == STATE_IDLE -> when (idleReason) {
                IDLE_FINISHED -> end = SongEnd.FINISHED
                IDLE_ERROR -> end = SongEnd.FAILED
                IDLE_CANCELED, IDLE_INTERRUPTED -> end = SongEnd.TAKEN
            }
        }
    }

    companion object {
        const val STATE_IDLE = 1
        const val STATE_PLAYING = 2
        const val STATE_PAUSED = 3
        const val STATE_BUFFERING = 4
        const val STATE_LOADING = 5
        const val IDLE_FINISHED = 1
        const val IDLE_CANCELED = 2
        const val IDLE_INTERRUPTED = 3
        const val IDLE_ERROR = 4
        private val ACTIVE_STATES = STATE_PLAYING..STATE_LOADING
    }
}

/**
 * Reads a DLNA speaker's answers for one song. A speaker says STOPPED after the last note, after its own stop button
 * and while it gets going, so what it said earlier decides which of them it is.
 */
class DlnaSong(startMs: Long, private val durationMs: Long, private val clock: () -> Long) {
    private val progress = SongClock(startMs, clock)
    // when it was told to play, until it is heard
    private var due: Long? = null
    private var refusals = 0
    var end: SongEnd? = null; private set
    /** Where it still has to go. Many speakers refuse that until they play. */
    var seek: Long? = startMs.takeIf { it > 0 }; private set
    val positionMs: Long get() = seek ?: progress.reportedMs
    var started = false; private set
    /** Told to play, and neither heard nor given up yet. */
    val starting: Boolean get() = due != null && end == null

    /** The speaker accepted Play. */
    fun played() { started = true; due = clock() }

    /** The speaker accepted Pause. */
    fun paused() { due = null }

    fun seekTo(positionMs: Long) {
        seek = positionMs.takeIf { it > 0 || started }
        refusals = 0
        if (!started) progress.reported(positionMs, running = false)
    }

    /** What the speaker said to [seek]. One that refuses it again and again can't do it at all. */
    fun sought(accepted: Boolean) {
        val position = seek ?: return
        if (accepted) progress.reported(position, running = false)
        if (accepted || ++refusals >= SEEK_TRIES) seek = null
    }

    fun update(status: DlnaStatus) {
        when (status.transportState) {
            "PLAYING", "PAUSED_PLAYBACK" -> {
                val playing = status.transportState == "PLAYING"
                // some speakers never say where they are
                progress.reported(if (status.positionMillis > 0) status.positionMillis else progress.nowMs, playing)
                // it may also have been started over there. one that is slow to start can still call itself paused
                if (playing) started = true
                if (playing || due?.let { clock() - it >= START_MS } == true) due = null
                end = null
            }
            "STOPPED", "NO_MEDIA_PRESENT" -> if (end == null) end = stopped()
        }
    }

    private fun stopped(): SongEnd? {
        if (!started) return null
        val since = due ?: return if (progress.atEnd(durationMs)) SongEnd.FINISHED else SongEnd.TAKEN
        val waited = clock() - since
        return when {
            // a short one can be over between two answers
            durationMs > 0 && progress.reportedMs + waited >= durationMs -> SongEnd.FINISHED
            waited < START_MS -> null
            else -> SongEnd.FAILED
        }
    }

    private companion object {
        const val START_MS = 10_000L
        const val SEEK_TRIES = 3
    }
}
