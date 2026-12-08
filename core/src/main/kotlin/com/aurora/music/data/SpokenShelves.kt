package com.aurora.music.data

import com.aurora.music.model.Album

/** Audiobooks and podcast shows a server lists among its albums get their own screens, and leave the Albums tab to music. */
data class SpokenShelves(val albums: List<Album> = emptyList(), val audiobooks: List<Album> = emptyList(), val shows: List<Album> = emptyList()) {
    companion object {
        fun split(all: List<Album>): SpokenShelves {
            val (books, rest) = all.partition { it.releaseType.equals("audiobook", ignoreCase = true) }
            val (shows, albums) = rest.partition { it.releaseType.equals("podcast", ignoreCase = true) }
            val byTitle = compareBy<Album, String>(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
            return SpokenShelves(albums, books.sortedWith(byTitle), shows.sortedWith(byTitle))
        }
    }
}
