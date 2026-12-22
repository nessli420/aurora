package com.aurora.music.playback

import com.aurora.music.data.PlaybackReport
import com.aurora.music.data.PlaybackReportEvent
import com.aurora.music.data.PlaybackReportState
import com.aurora.music.data.PlaybackReportTarget
import com.aurora.music.model.Song
import java.util.UUID

data class PlaybackReportSnapshot(
    val song: Song,
    val positionMs: Long,
    val durationMs: Long,
    val state: PlaybackReportState,
    val playbackRate: Float = 1f,
)

class PlaybackReportTracker(
    private val targetFor: (Song) -> PlaybackReportTarget?,
    private val emit: (PlaybackReportTarget, PlaybackReport) -> Unit,
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
) {
    private var target: PlaybackReportTarget? = null
    private var snapshot: PlaybackReportSnapshot? = null
    private var sessionId = ""
    private var startedAt = 0L
    private var heardAt = 0L
    private var tick = 0L
    private var lastReport = 0L
    private var listened = 0L
    private var submitted = false
    private var leftAt: Long? = null

    /**
     * Playback jumped away from [positionMs]. Reaching a half-heard item sets off a second jump, to where it was left, before
     * the next [update], and only the first one tells how far the item before was played.
     */
    fun left(positionMs: Long) { if (leftAt == null) leftAt = positionMs }

    fun update(current: PlaybackReportSnapshot?, nowMs: Long, wallTimeMs: Long, allowed: Boolean,
        discontinuity: Boolean = false, newOccurrence: Boolean = false, endingPositionMs: Long? = null) {
        val endedAt = endingPositionMs ?: leftAt
        leftAt = null
        val previous = snapshot
        // what is paused was heard back then, also when something else starts or the player closes hours later
        if (previous?.state == PlaybackReportState.PLAYING) heardAt = wallTimeMs
        accrue(nowMs)
        val changed = previous != null && (current == null || newOccurrence ||
            current.song.id != previous.song.id || current.song.playbackSource?.providerId != previous.song.playbackSource?.providerId ||
            current.song.playbackSource?.songId != previous.song.playbackSource?.songId)
        if (!allowed || changed || current?.state == PlaybackReportState.STOPPED) {
            if (changed && endedAt != null) snapshot = previous?.copy(positionMs = endedAt)
            if (allowed && !changed && current != null) snapshot = current.copy(positionMs = endedAt ?: current.positionMs)
            finish(nowMs, countListen = allowed)
        }
        if (!allowed || current == null || current.state == PlaybackReportState.STOPPED) return
        if (target == null) {
            // A chapter jump while paused can change files without starting playback.
            val pausedChapter = current.state == PlaybackReportState.PAUSED && changed &&
                current.song.spokenPart != null && current.song.spokenPart.itemId == previous?.song?.spokenPart?.itemId
            if (current.state != PlaybackReportState.PLAYING && !pausedChapter) return
            val resolved = targetFor(current.song) ?: return
            target = resolved
            snapshot = current
            sessionId = newSessionId()
            startedAt = wallTimeMs
            heardAt = wallTimeMs
            listened = 0
            submitted = false
            lastReport = nowMs
            send(PlaybackReportEvent.START)
            if (pausedChapter) send(PlaybackReportEvent.PROGRESS)
            return
        }
        if (discontinuity && endedAt != null) {
            snapshot = previous?.copy(positionMs = endedAt)
            send(PlaybackReportEvent.PROGRESS)
        }
        if (discontinuity) heardAt = wallTimeMs
        snapshot = current
        submitIfQualified()
        if (previous?.state != current.state || previous?.playbackRate != current.playbackRate || discontinuity ||
            current.state == PlaybackReportState.PLAYING && nowMs - lastReport >= 30_000) {
            send(PlaybackReportEvent.PROGRESS)
            lastReport = nowMs
        }
    }

    fun finish(nowMs: Long, countListen: Boolean = true) {
        accrue(nowMs)
        if (countListen) submitIfQualified()
        send(PlaybackReportEvent.STOP)
        target = null
        snapshot = null
        listened = 0
        tick = nowMs
    }

    /** Ends the report without a stop, so playing the same item again counts as a new listen. */
    fun abandon() {
        target = null
        snapshot = null
        listened = 0
    }

    private fun accrue(nowMs: Long) {
        if (snapshot?.state == PlaybackReportState.PLAYING) {
            listened += (nowMs - tick).coerceIn(0, 2_000)
        }
        tick = nowMs
    }

    private fun submitIfQualified() {
        val duration = snapshot?.durationMs ?: return
        val required = if (duration > 0) minOf(30_000, (duration / 2).coerceAtLeast(1_000)) else 30_000
        if (!submitted && listened >= required) {
            submitted = true
            send(PlaybackReportEvent.SCROBBLE)
        }
    }

    private fun send(event: PlaybackReportEvent) {
        val destination = target ?: return
        val current = snapshot ?: return
        emit(destination, PlaybackReport(destination.song, sessionId, event,
            if (event == PlaybackReportEvent.STOP) PlaybackReportState.STOPPED else current.state,
            current.positionMs.coerceAtLeast(0), current.durationMs.coerceAtLeast(0), listened, startedAt, current.playbackRate, heardAt))
    }
}
