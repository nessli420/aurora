package com.aurora.music.data

import com.aurora.music.model.Album
import com.aurora.music.model.Song

/** the artist page an album belongs to; null when no single artist made it, or its source gives none an id */
fun albumArtistId(artist: String, tracks: List<Song>): String? {
    val known = tracks.filter { it.artistId.isNotBlank() }
    fun most(songs: List<Song>) = songs.groupingBy { it.artistId }.eachCount().maxByOrNull { it.value }
    if (artist.isNotBlank()) {
        // a track's id belongs to the artist credited first
        most(known.filter { artistKey(it.artist) == artistKey(artist) })?.let { return it.key }
        most(known.filter { artistKey(leadCredit(it.artist)) == artistKey(leadCredit(artist)) })?.let { return it.key }
    }
    return most(known)?.takeIf { it.value * 2 > tracks.size }?.key
}

// the artist most songs of an album name first, with those songs
private fun mostCredited(tracks: List<Song>) = tracks.groupBy { leadCredit(it.artist) }.filterKeys { it.isNotBlank() }.maxByOrNull { it.value.size }

// who made an album: the page's line, unless it has "album • 2020" where others name the artist
fun DetailData.albumArtist(): String {
    val named = info.subtitle.split(" • ", " · ").first().trim()
    if (tracks.any { artistsMatch(it.artist, named) } || artistKey(named) == "various artists") return named
    val songs = mostCredited(tracks)?.value.orEmpty()
    val nobody = named.isBlank() || named.equals(info.typeLabel, true) || named.toIntOrNull() != null
    return if (nobody || songs.size * 2 > tracks.size) songs.groupingBy { it.artist }.eachCount().maxByOrNull { it.value }?.key.orEmpty() else named
}

/** the same album on another source: same title and artist, and never the single for the album that shares its name */
internal suspend fun findAlbumTwin(source: MediaBackend, album: DetailData): Album? {
    val lead = mostCredited(album.tracks)?.takeIf { it.value.size * 2 > album.tracks.size }?.key
    // some sources put "album • 2020" where others name the artist
    val named = album.info.subtitle.substringBefore(" • ").takeIf { name -> name.isNotBlank() && album.tracks.any { artistsMatch(it.artist, name) } }
    val artists = listOfNotNull(named, lead).ifEmpty { return null }
    val key = recordingKey(album.info.title).ifBlank { return null }
    val single = isSingle(album.info.typeLabel, album.tracks.size)
    return source.search("${album.info.title} ${artists.first()}").albums
        .filter { found -> recordingKey(found.title) == key && artists.any { artistsMatch(it, found.artist) } && isSingle(found.typeLabel, found.songCount) == single }
        .minByOrNull { if (it.songCount > 0) kotlin.math.abs(it.songCount - album.tracks.size) else Int.MAX_VALUE }
}

// sources that don't tag releases call a small one an album
private fun isSingle(typeLabel: String, songs: Int) = typeLabel == "Single" || songs in 1..2
