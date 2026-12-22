package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DuplicateGroup(val title: String, val artist: String, val songs: List<Song>)
class DuplicateScan(val scanned: Int, val groups: List<DuplicateGroup>)

// duration clustering separates different recordings live/extended mixes while grouping format variants
object DuplicateFinder {

    private fun norm(s: String) = TrackMatch.norm(s)

    /** Compares the whole library; fails when it can't be read. */
    suspend fun scan(repository: MusicRepository): DuplicateScan {
        val songs = repository.wholeLibrary()
        return withContext(Dispatchers.Default) { DuplicateScan(songs.size, find(songs)) }
    }

    fun find(songs: List<Song>): List<DuplicateGroup> =
        songs.distinctBy { it.id }
            .groupBy { norm(it.artist) + "|" + norm(it.title) }
            .values
            .filter { it.size >= 2 && norm(it.first().title).isNotBlank() }
            .flatMap { clusterByDuration(it) }
            .filter { it.songs.size >= 2 }
            .sortedBy { it.title.lowercase() }

    private fun clusterByDuration(group: List<Song>): List<DuplicateGroup> {
        val clusters = ArrayList<MutableList<Song>>()
        for (s in group.sortedBy { it.durationSec }) {
            val cur = clusters.lastOrNull()
            if (cur != null && s.durationSec - cur.first().durationSec <= TrackMatch.DURATION_TOLERANCE_SEC) cur.add(s)
            else clusters.add(mutableListOf(s))
        }
        return clusters.map { DuplicateGroup(it.first().title, it.first().artist, it) }
    }
}
