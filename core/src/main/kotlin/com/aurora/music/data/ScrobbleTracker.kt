package com.aurora.music.data

import com.aurora.music.model.Song

/** Tells scrobblers what plays. A play counts once 30 seconds of it were really heard, however far the listener skipped inside it. */
class ScrobbleTracker(private val nowPlaying: (Song) -> Unit, private val scrobble: (Song, Long) -> Unit) {
    private var song: Song? = null
    private var counting = false
    private var tick = 0L
    private var heardMs = 0L
    private var startedAtMs = 0L
    private var sent = false

    /** Call on every change and now and then while playing. [newPlay] is the same song starting over by itself, on repeat or queued twice. */
    fun track(current: Song?, playing: Boolean, allowed: Boolean, nowMs: Long, wallTimeMs: Long, newPlay: Boolean = false) {
        // the time since the last call belongs to what played until now
        if (counting && allowed) heardMs += (nowMs - tick).coerceIn(0, MAX_GAP_MS)
        tick = nowMs
        if (allowed && !sent && heardMs >= HEARD_MS) {
            sent = true
            song?.let { scrobble(it, startedAtMs) }
        }
        if (newPlay || current?.id != song?.id) {
            heardMs = 0
            startedAtMs = 0
            sent = false
        }
        song = current
        val counted = current?.takeIf { playing && allowed && counts(it) }
        counting = counted != null
        if (counted != null && startedAtMs == 0L) {
            startedAtMs = wallTimeMs
            nowPlaying(counted)
        }
    }

    // stations and episodes aren't library tracks, and what another aurora device sends is scrobbled over there
    private fun counts(song: Song) = song.id.isNotEmpty() && !song.isRadio() && !song.isPodcast() &&
        !song.id.startsWith("aurora-mix:") && !song.id.startsWith("aurora-renderer:")

    private companion object {
        const val HEARD_MS = 30_000L
        const val MAX_GAP_MS = 2_000L
    }
}
