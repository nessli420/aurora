package com.aurora.music.data

import com.aurora.music.model.Song
import kotlin.math.abs

/**
 * Songs picked in one list. A pick keeps the song itself, so it survives the list being filtered or searched, and goes
 * by id, so every copy of a song in a playlist is picked together: removing one removes them all.
 */
class SongSelection private constructor(
    private val picked: Map<String, Song>,
    private val anchor: Song?,
    // what the last stretch added, so stretching again from the same song can shrink it
    private val stretch: Set<String>,
) {
    val size: Int get() = picked.size
    val isEmpty: Boolean get() = picked.isEmpty()
    operator fun contains(id: String): Boolean = id in picked

    fun toggle(song: Song): SongSelection =
        SongSelection(if (song.id in picked) picked - song.id else picked + (song.id to song), song, emptySet())

    /** Picks everything between the last toggled song and [song]. */
    fun stretchTo(song: Song, list: List<Song>): SongSelection {
        val to = list.rowOf(song, 0)
        val from = anchor?.let { list.rowOf(it, to) } ?: -1
        if (from < 0 || to < 0) return if (song.id in picked) this else toggle(song)
        val base = picked - stretch
        val range = list.subList(minOf(from, to), maxOf(from, to) + 1).associateBy { it.id }
        return SongSelection(base + range, anchor, range.keys - base.keys)
    }

    fun coversAll(list: List<Song>): Boolean = list.isNotEmpty() && list.all { it.id in picked }

    fun withAll(list: List<Song>): SongSelection = SongSelection(picked + list.associateBy { it.id }, anchor, emptySet())

    fun without(list: List<Song>): SongSelection = SongSelection(picked - list.map { it.id }.toSet(), anchor, emptySet())

    /** The picks as [list] shows them, then the ones a filter is hiding. */
    fun inOrder(list: List<Song>): List<Song> {
        val seen = HashSet<String>()
        return list.filter { it.id in picked && seen.add(it.id) } + picked.values.filterNot { it.id in seen }
    }

    companion object {
        val NONE = SongSelection(emptyMap(), null, emptySet())

        // a playlist can hold a song twice: the row that was tapped has this very object, a copy only the same id.
        // once the list was read again, the copy closest to [near] has to do
        private fun List<Song>.rowOf(song: Song, near: Int): Int {
            val row = indexOfFirst { it === song }
            return if (row >= 0) row else indices.filter { this[it].id == song.id }.minByOrNull { abs(it - near) } ?: -1
        }
    }
}
