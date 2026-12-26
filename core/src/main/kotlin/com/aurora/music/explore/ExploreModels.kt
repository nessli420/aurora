package com.aurora.music.explore

import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.ServerType
import com.aurora.music.model.Album
import com.aurora.music.model.Song

/** How far from what you play the page looks. */
enum class Reach(val rings: IntRange) {
    NEAR(0..1), FURTHER(1..2), FAR(2..3)
}

/** The parts that are still being put together. */
enum class ExplorePart { MAP, LISTENS, TRAILS, RELEASES, STARTED, WAITING }

/**
 * An artist on the map. Ring 0 are those you play, 1 is next to several of them, 2 next to one, and 3 is a step past those.
 * [near] has the keys of the artists that lead here, the strongest first.
 */
data class MapArtist(
    val key: String,
    val name: String,
    val ring: Int,
    val strength: Float = 0f,
    val near: List<String> = emptyList(),
    val plays: Int = 0,
    // worth hearing first, without what you know already
    val songs: List<Song> = emptyList(),
    val art: String = "",
    val artistId: String = "",
) {
    val picture: String get() = art.ifBlank { songs.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() }
}

/** A song you have never played, with the artists of yours that led to it. */
data class FirstListen(val song: Song, val ring: Int, val near: List<String> = emptyList())

/** An album you know part of; [rest] is what you haven't heard. */
data class StartedAlbum(val album: Album, val heard: Int, val total: Int, val rest: List<Song>)

data class NewRelease(val album: Album, val artist: String, val plays: Int)

/** Starts at a song you play and moves one artist further with every song. */
data class Trail(val songs: List<Song>) {
    val from: Song get() = songs.first()
    val to: Song get() = songs.last()
    val key: String get() = "${from.id}>${to.id}"
}

data class ExploreGenre(val key: String, val name: String)

data class ExploreSource(val key: String, val label: String, val type: ServerType, val on: Boolean = true, val answered: Boolean = true,
    val inLibrary: Boolean = false)

/** What one source puts forward itself, untouched by your listening. */
data class SourceShelves(val sections: List<HomeFeedSection> = emptyList(), val loading: Boolean = false, val failed: Boolean = false)

/** A genre as every source has it; [yours] is what of it your page has already. */
class GenrePage(val yours: List<Song>, val sections: List<HomeFeedSection>)

/** What the page is built from: plays, or for a new listener their likes, or else nothing at all. */
enum class ExploreBasis { PLAYS, LIKES, NOTHING }

data class ExplorePage(
    val account: String,
    val day: Long,
    val round: Int = 0,
    val basis: ExploreBasis = ExploreBasis.PLAYS,
    val plays: Int = 0,
    val map: List<MapArtist> = emptyList(),
    // songs by the artists you play that you haven't played
    val listens: List<FirstListen> = emptyList(),
    val trails: List<Trail> = emptyList(),
    val releases: List<NewRelease> = emptyList(),
    val started: List<StartedAlbum> = emptyList(),
    val waiting: List<Album> = emptyList(),
    val genres: List<ExploreGenre> = emptyList(),
    val sources: List<ExploreSource> = emptyList(),
    val pending: Set<ExplorePart> = emptySet(),
) {
    private val names: Map<String, String> by lazy { map.associate { it.key to it.name } }
    fun nameOf(key: String): String? = names[key]

    /** The names of the artists that lead to [artist], as many as [count]. */
    fun leading(artist: MapArtist, count: Int = 2): List<String> = artist.near.mapNotNull(::nameOf).take(count)

    /** At most [count] first listens for [reach], one artist after the other so nobody fills the list. */
    fun listens(reach: Reach, count: Int = LISTENS): List<FirstListen> {
        val lines = listens.filter { it.ring in reach.rings }.groupBy { ExploreEngine.artistKey(it.song.artist) }.values.toList()
        return (0 until (lines.maxOfOrNull { it.size } ?: 0)).asSequence().flatMap { i -> lines.asSequence().mapNotNull { it.getOrNull(i) } }.take(count).toList()
    }

    /** The artists the map shows for [reach], at most [count]. Whoever leads to one of them is there too. */
    fun artists(reach: Reach, count: Int): List<MapArtist> = ExploreEngine.shown(map, reach, count)

    /** The sources with charts, new releases and moods of their own. */
    val browsable: List<ExploreSource> get() = sources.filter { it.on && it.type.isCatalogue }

    /** The source a song is from. Only a library of one source leaves its name out of the ids. */
    fun sourceOf(id: String): ExploreSource? = id.substringBefore(MERGE_NAMESPACE_SEP, "").let { key ->
        if (key.isEmpty()) sources.singleOrNull { it.inLibrary } else sources.firstOrNull { it.key == key }
    }

    val isEmpty: Boolean get() = map.isEmpty() && listens.isEmpty() && started.isEmpty() && waiting.isEmpty() && releases.isEmpty() && trails.isEmpty()

    companion object {
        const val LISTENS = 24
    }
}
