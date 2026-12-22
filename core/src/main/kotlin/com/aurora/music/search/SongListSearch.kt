package com.aurora.music.search

import com.aurora.music.model.Song

// looks through one open list, such as a playlist, the way the library is searched; what it finds stays in the list's own order
class SongListSearch(private val songs: List<Song>) {
    private val words = indexSongs(songs)

    /** The places in the list [text] finds; all of them until there is something to look for. */
    fun find(text: String): List<Int> {
        val query = SearchQuery.parse(text)
        if (query.isBlank) return songs.indices.toList()
        // lyrics are only kept for the library search
        if (query.lyrics != null) return emptyList()
        val accepts = { i: Int -> query.fits(songs[i]) }
        if (query.terms.isEmpty()) return songs.indices.filter(accepts)
        return words.search(query.terms, query.typed, accepts, { i, term ->
            term.years?.contains(songs[i].year) == true || term.seconds?.contains(songs[i].durationSec) == true
        }, enough = 1).map { it.item }.sorted()
    }
}
