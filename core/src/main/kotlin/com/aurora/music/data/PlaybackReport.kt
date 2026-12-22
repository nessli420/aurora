package com.aurora.music.data

import com.aurora.music.model.Song

enum class PlaybackReportEvent { START, PROGRESS, STOP, SCROBBLE }
enum class PlaybackReportState { PLAYING, PAUSED, BUFFERING, STOPPED }

data class PlaybackReport(
    val song: Song,
    val sessionId: String,
    val event: PlaybackReportEvent,
    val state: PlaybackReportState,
    val positionMs: Long,
    val durationMs: Long,
    val listenedMs: Long,
    val startedAtMs: Long,
    val playbackRate: Float = 1f,
    // when it was last heard, which can be long before the report arrives; null for right now
    val heardAtMs: Long? = null,
) {
    /** Whether a server that keeps a place takes it from this. One that was left again at its very start keeps the old place. */
    val savesPlace: Boolean
        get() = event == PlaybackReportEvent.PROGRESS || event == PlaybackReportEvent.STOP && (positionMs > 0 || listenedMs > 0)
}

class PlaybackReportTarget(val song: Song, val send: suspend (PlaybackReport) -> Unit)
