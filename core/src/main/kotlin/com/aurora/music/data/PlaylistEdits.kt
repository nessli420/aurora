package com.aurora.music.data

import com.aurora.music.model.Song

/** Edits just made to an open playlist, laid over the page until its service answers with them included. */
data class PlaylistEdits(private val added: List<Song> = emptyList(), private val removed: Set<String> = emptySet()) {
    fun add(songs: List<Song>): PlaylistEdits {
        val ids = songs.mapTo(HashSet()) { it.id }
        return PlaylistEdits(added.filterNot { it.id in ids } + songs, removed - ids)
    }

    fun remove(songs: List<Song>): PlaylistEdits {
        val ids = songs.mapTo(HashSet()) { it.id }
        return PlaylistEdits(added.filterNot { it.id in ids }, removed + ids)
    }

    /** For an add that didn't go through. */
    fun withoutAdded(song: Song) = PlaylistEdits(added.filterNot { it.id == song.id }, removed)

    fun over(data: DetailData): DetailData {
        val kept = data.tracks.filterNot { it.id in removed }
        val present = kept.mapTo(HashSet()) { it.id }
        // new songs go to the end, which only shows once every page is in
        val missing = if (data.tracks.size >= data.info.songCount) added.filterNot { it.id in present } else emptyList()
        if (missing.isEmpty() && kept.size == data.tracks.size) return data
        val tracks = kept + missing
        return data.copy(info = data.info.copy(songCount = (data.info.songCount + tracks.size - data.tracks.size).coerceAtLeast(0)), tracks = tracks)
    }
}
