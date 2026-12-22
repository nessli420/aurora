package com.aurora.music.playback

import com.aurora.music.data.SpokenPlayback
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.aurora.music.data.LongForm
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.ResumePoints
import com.aurora.music.data.SpokenCatchUp
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Whether the queue moved on to another item, by itself or because it was picked. A Chromecast or DLNA speaker reports both as a skip. */
internal fun entersWith(reason: Int): Boolean = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
    reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SKIP

// episodes and audiobooks pick up where they were left, whichever way they come back into play
class ResumeTracker(private val points: ResumePoints, private val scope: CoroutineScope, prefs: Flow<PlaybackPrefs>,
    serverPlace: suspend (songId: String, part: SpokenPart) -> SpokenPart? = { _, _ -> null },
    // before playback jumps to a place from another device
    private val goingOn: () -> Unit = {}) {
    private var player: Player? = null
    private var settings = PlaybackPrefs()
    private var ticker: Job? = null
    private val catchUp = SpokenCatchUp(scope, points, serverPlace)
    private var restored: String? = null

    val asking: Boolean get() = catchUp.asking

    init {
        scope.launch { prefs.collect { settings = it } }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = player ?: return
            catchUp.moved(p.playWhenReady)
            val item = mediaItem ?: return
            if (item.isAlarm()) return
            val known = restored
            restored = item.restoredToken() ?: known
            if (item.mediaMetadata.extras.isSpoken()) {
                if (restored != known) ask(p, item)
                return
            }
            if (p.currentPosition > START_MS) return
            if (!LongForm.resumes(id(item), durationSec(item, p), settings)) return
            val at = points.positionSec(id(item)) ?: return
            p.seekTo(at * 1000L)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val p = player ?: return
            val moved = oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId
            val auto = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
            // left before its server answered, so where it played until now is still the place from days ago
            val unsure = asking
            if (reason == Player.DISCONTINUITY_REASON_SEEK) catchUp.moved(p.playWhenReady)
            if (auto) oldPosition.mediaItem?.let { record(it, oldPosition.positionMs, null, finished = true) }
            else if (moved) oldPosition.mediaItem?.let { if (!unsure) record(it, oldPosition.positionMs, null) }
            else if (reason == Player.DISCONTINUITY_REASON_SEEK) newPosition.mediaItem?.let { record(it, newPosition.positionMs, p) }
            if (moved && entersWith(reason)) enter(p, oldPosition.mediaItem, newPosition)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val p = player ?: return
            if (catchUp.goesOn(playWhenReady)) p.currentMediaItem?.let { ask(p, it) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val p = player ?: return
            keepSaving(p, isPlaying)
            if (!isPlaying) save(p)
        }
    }

    private fun keepSaving(p: Player, playing: Boolean) {
        ticker?.cancel()
        ticker = if (!playing) null else scope.launch {
            while (isActive) {
                delay(SAVE_EVERY_MS)
                save(p)
            }
        }
    }

    // a queue that was just set already starts where it should, this is for moving on in one
    private fun enter(p: Player, from: MediaItem?, to: Player.PositionInfo) {
        val part = to.mediaItem?.mediaMetadata?.extras.spokenPart() ?: return
        if (!SpokenPlayback.resumeEnabled(part, settings)) return
        val start = if (to.positionMs > START_MS) null else SpokenPlayback.entering(p.mediaItemCount, to.mediaItemIndex,
            from?.mediaMetadata?.extras.spokenPart(), points, settings) { p.getMediaItemAt(it).mediaMetadata.extras.spokenPart() }
        if (start == null) points.recordSpoken(part, to.positionMs) else p.seekTo(start.index, start.positionMs)
    }

    private fun ask(p: Player, item: MediaItem) {
        val part = item.mediaMetadata.extras.spokenPart() ?: return
        catchUp.ask(id(item), part, p.currentPosition) { place ->
            if (SpokenPlayback.resumeEnabled(part, settings)) withTimeoutOrNull(QUEUE_WAIT_MS) { queued(part.itemId, place) }?.let { start ->
                goingOn()
                player?.seekTo(start.index, start.positionMs)
            }
        }
    }

    // the rest of a long queue may still be on its way
    private suspend fun queued(itemId: String, place: Long): SpokenPlayback.QueueStart {
        var searched = 0
        while (true) {
            val p = player
            if (p != null && p.mediaItemCount != searched) {
                searched = p.mediaItemCount
                SpokenPlayback.fileAt(searched, itemId, place) { p.getMediaItemAt(it).mediaMetadata.extras.spokenPart() }?.let { return it }
            }
            delay(200)
        }
    }

    fun resumes(item: MediaItem): Boolean =
        LongForm.resumes(id(item), durationSec(item, null), settings) && points.positionSec(id(item)) != null

    fun observe(active: Player?) {
        if (active === player) return
        player?.let { save(it); it.removeListener(listener) }
        ticker?.cancel()
        player = active
        if (active == null) return
        active.addListener(listener)
        // after a crossfade it plays already
        keepSaving(active, active.isPlaying)
        if (catchUp.goesOn(active.playWhenReady)) active.currentMediaItem?.let { ask(active, it) }
    }

    fun close() {
        player?.let(::save)
        ticker?.cancel()
        points.flushNow()
    }

    private fun save(p: Player) {
        p.currentMediaItem?.let { record(it, p.currentPosition, p) }
    }

    private fun record(item: MediaItem, positionMs: Long, current: Player?, finished: Boolean = false) {
        // the alarm starts every song over, which says nothing about where the listener was in it
        if (item.isAlarm()) return
        item.mediaMetadata.extras.spokenPart()?.let { part ->
            // it may be a place from days ago, which must not pass for the newest one
            if (!asking && SpokenPlayback.resumeEnabled(part, settings)) {
                points.recordSpoken(part, if (finished && part.durationMs > 0) part.durationMs else positionMs,
                    finished = finished || current?.playbackState == Player.STATE_ENDED)
            }
            return
        }
        if (finished) { points.record(id(item), 0, 0); return }
        val duration = durationSec(item, current)
        if (!LongForm.resumes(id(item), duration, settings)) return
        points.record(id(item), (positionMs / 1000).toInt(), duration)
    }

    private fun id(item: MediaItem) = item.mediaMetadata.extras?.getString("aurora.songId")?.takeIf { it.isNotBlank() } ?: item.mediaId

    private fun durationSec(item: MediaItem, current: Player?): Int {
        val known = item.mediaMetadata.extras?.getInt("aurora.durationSec") ?: 0
        val playing = current?.takeIf { it.currentMediaItem?.mediaId == item.mediaId }?.duration?.takeIf { it > 0 }?.div(1000)?.toInt() ?: 0
        return maxOf(known, playing)
    }

    private companion object {
        const val START_MS = 3_000L
        const val SAVE_EVERY_MS = 15_000L
        const val QUEUE_WAIT_MS = 10_000L
    }
}
