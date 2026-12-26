package com.aurora.music.explore

import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Album
import com.aurora.music.model.Song

// gson leaves nulls where an older file has nothing, so every field can be missing

internal class SavedAlbum(val id: String? = null, val title: String? = null, val artist: String? = null, val art: String? = null, val year: Int? = null,
    val songs: Int? = null, val type: String? = null) {
    fun restore(): Album? = Album(id ?: return null, title ?: return null, artist.orEmpty(), art.orEmpty(), year ?: 0, songs ?: 0, releaseType = type.orEmpty())

    companion object {
        fun of(a: Album) = SavedAlbum(a.id, a.title, a.artist, a.artworkUrl, a.year, a.songCount, a.releaseType)
    }
}

internal class SavedArtist(val key: String? = null, val name: String? = null, val ring: Int? = null, val strength: Float? = null, val near: List<String>? = null,
    val plays: Int? = null, val songs: List<SavedTrack>? = null, val art: String? = null, val artistId: String? = null)

internal class SavedStarted(val album: SavedAlbum? = null, val heard: Int? = null, val total: Int? = null, val rest: List<SavedTrack>? = null)
internal class SavedRelease(val album: SavedAlbum? = null, val artist: String? = null, val plays: Int? = null)
internal class SavedSource(val key: String? = null, val label: String? = null, val type: String? = null, val on: Boolean? = null, val answered: Boolean? = null,
    val library: Boolean? = null)

internal class SavedPage(
    val version: Int? = null, val account: String? = null, val day: Long? = null, val round: Int? = null, val basis: String? = null, val plays: Int? = null,
    val map: List<SavedArtist>? = null, val listens: List<SavedListen>? = null, val trails: List<List<SavedTrack>>? = null, val releases: List<SavedRelease>? = null,
    val started: List<SavedStarted>? = null, val waiting: List<SavedAlbum>? = null, val genres: Map<String, String>? = null, val sources: List<SavedSource>? = null,
) {
    fun restore(): ExplorePage? {
        if (version != VERSION) return null
        return ExplorePage(account ?: return null, day ?: return null, round ?: 0, ExploreBasis.entries.firstOrNull { it.name == basis } ?: ExploreBasis.PLAYS, plays ?: 0,
            map = map.orEmpty().mapNotNull { a ->
                MapArtist(a.key ?: return@mapNotNull null, a.name ?: return@mapNotNull null, a.ring ?: return@mapNotNull null, a.strength ?: 0f, a.near.orEmpty(), a.plays ?: 0,
                    songs(a.songs), a.art.orEmpty(), a.artistId.orEmpty())
            },
            listens = listens.orEmpty().mapNotNull { l -> FirstListen(l.song?.toSong()?.takeIf { it.id.isNotEmpty() } ?: return@mapNotNull null, l.ring ?: 1, l.near.orEmpty()) },
            trails = trails.orEmpty().map(::songs).filter { it.size > 1 }.map(::Trail),
            releases = releases.orEmpty().mapNotNull { r -> NewRelease(r.album?.restore() ?: return@mapNotNull null, r.artist.orEmpty(), r.plays ?: 0) },
            started = started.orEmpty().mapNotNull { s -> StartedAlbum(s.album?.restore() ?: return@mapNotNull null, s.heard ?: 0, s.total ?: return@mapNotNull null, songs(s.rest)) },
            waiting = waiting.orEmpty().mapNotNull { it.restore() },
            genres = genres.orEmpty().map { (key, name) -> ExploreGenre(key, name) },
            sources = sources.orEmpty().mapNotNull { s ->
                ExploreSource(s.key ?: return@mapNotNull null, s.label.orEmpty(), ServerType.entries.firstOrNull { it.name == s.type } ?: return@mapNotNull null, s.on != false, s.answered != false, s.library == true)
            })
    }

    private fun songs(saved: List<SavedTrack>?): List<Song> = saved.orEmpty().map { it.toSong() }.filter { it.id.isNotEmpty() }

    companion object {
        const val VERSION = 1

        fun of(p: ExplorePage) = SavedPage(VERSION, p.account, p.day, p.round, p.basis.name, p.plays,
            p.map.map { a -> SavedArtist(a.key, a.name, a.ring, a.strength, a.near, a.plays, a.songs.map { it.toSavedTrack() }, a.art, a.artistId) },
            p.listens.map { SavedListen(it.song.toSavedTrack(), it.ring, it.near) }, p.trails.map { t -> t.songs.map { it.toSavedTrack() } },
            p.releases.map { SavedRelease(SavedAlbum.of(it.album), it.artist, it.plays) },
            p.started.map { s -> SavedStarted(SavedAlbum.of(s.album), s.heard, s.total, s.rest.map { it.toSavedTrack() }) },
            p.waiting.map(SavedAlbum::of), p.genres.associate { it.key to it.name }, p.sources.map { SavedSource(it.key, it.label, it.type.name, it.on, it.answered, it.inLibrary) })
    }
}

internal class SavedListen(val song: SavedTrack? = null, val ring: Int? = null, val near: List<String>? = null)
