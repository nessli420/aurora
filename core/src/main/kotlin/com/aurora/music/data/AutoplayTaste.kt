package com.aurora.music.data

import com.aurora.music.model.Song

/** Small adjustments within the current stations. History arrives newest first from PlayHistoryStore. */
internal class AutoplayTaste(
    history: List<PlayEvent>,
    private val likedIds: Set<String>,
    now: Long = System.currentTimeMillis(),
    localSkips: List<PlayEvent> = emptyList(),
) {
    private val lastPlayAge = HashMap<String, Long>()
    private val skips = HashMap<String, Int>()
    private val artistPlays = HashMap<String, Int>()

    init {
        for (event in history.asSequence().take(200) + localSkips.asSequence().take(200)) {
            val age = now - event.timestamp
            val id = event.songId.orEmpty()
            if (age !in 0..30 * DAY || id.isBlank() || id.startsWith("radio:") ||
                id.startsWith("podcast:") || id.startsWith("aurora-mix:")) continue

            // A short row can belong to the song that is playing right now, or one the listener paused.
            val skipped = event.ending == PlayEnding.SKIPPED
            val heard = event.ending == PlayEnding.COMPLETED || event.listenedMs != null && event.qualifiesAsPlay
            if (!skipped && !heard) continue

            val artist = Autoplay.artist(event.artist.orEmpty())
            val recording = Autoplay.recording(id, event.artist.orEmpty(), event.title.orEmpty())
            if (skipped) {
                skips.merge(recording, 1, Int::plus)
            } else {
                lastPlayAge.merge(recording, age, ::minOf)
                if (artist.isNotEmpty()) artistPlays.merge(artist, 1, Int::plus)
            }
        }
    }

    fun score(song: Song): Double {
        val like = if (song.id in likedIds) 0.14 else 0.0
        if (lastPlayAge.isEmpty() && skips.isEmpty()) return like
        val artist = Autoplay.artist(song.artist)
        val key = Autoplay.recording(song.id, song.artist, song.title)
        val age = lastPlayAge[key]
        val skipped = skips[key] ?: 0
        val listens = artistPlays[artist] ?: 0
        // Both unfamiliar artists and a different song by a familiar artist can lead a discovery.
        val discovery = when {
            age != null || skipped > 0 || artist.isEmpty() || artistPlays.isEmpty() -> 0.0
            listens == 0 -> 0.16
            else -> 0.10 + 0.08 * listens.coerceAtMost(3)
        }
        val cooldown = if (age == null) 0.0 else (1.0 - age / (7.0 * DAY)).coerceAtLeast(0.0)
        val skipPenalty = 0.75 * skipped.coerceAtMost(3)
        return (like + discovery - cooldown - skipPenalty).coerceAtLeast(-2.0)
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
