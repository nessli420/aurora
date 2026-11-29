package com.aurora.music.data

import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.model.Song

// the collection page whose play or shuffle button made the queue, as "kind:id" with merged ids left namespaced
object QueueOrigin {
    fun of(kind: String, id: String): String = "$kind:$id"

    fun collection(origin: String?): Pair<String, String>? {
        if (origin == null || ':' !in origin) return null
        val kind = origin.substringBefore(':')
        val id = origin.substringAfter(':')
        if (kind.isBlank() || (id.isBlank() && kind != "folder")) return null
        return kind to id
    }

    // a mix queue that moved on to the next edition still came from that mix
    fun followed(origin: String?, from: String, to: String): String? = if (origin == of(MIX_KIND, from)) of(MIX_KIND, to) else origin
}

/** Identifies a row independently of the queue position, which changes when shuffled. */
data class SongFocus(val id: String, val occurrence: Int) {
    fun indexIn(tracks: List<Song>): Int {
        var preceding = 0
        for ((index, song) in tracks.withIndex()) {
            if (song.id != id) continue
            if (preceding == occurrence) return index
            preceding++
        }
        return -1
    }

    companion object {
        fun fromQueue(song: Song, queue: List<Song>, index: Int): SongFocus {
            val preceding = queue.subList(0, index.coerceIn(0, queue.size)).count { it.id == song.id }
            return SongFocus(song.id, preceding)
        }
    }
}
