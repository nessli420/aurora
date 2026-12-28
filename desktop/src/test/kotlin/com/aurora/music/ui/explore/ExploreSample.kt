package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.data.ExploreCategory
import com.aurora.music.data.ExploreGroup
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.PreviewOutput
import com.aurora.music.data.PreviewedPlayer
import com.aurora.music.data.ServerType
import com.aurora.music.data.SongPreviews
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.ExploreGenre
import com.aurora.music.explore.ExploreModel
import com.aurora.music.explore.ExplorePage
import com.aurora.music.explore.ExploreSource
import com.aurora.music.explore.ExploreState
import com.aurora.music.explore.FirstListen
import com.aurora.music.explore.GenrePage
import com.aurora.music.explore.MapArtist
import com.aurora.music.explore.NewRelease
import com.aurora.music.explore.Reach
import com.aurora.music.explore.SourceShelves
import com.aurora.music.explore.StartedAlbum
import com.aurora.music.explore.Trail
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.model.Album
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.ui.components.FeedSection
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** A page as Explore builds it, with [art] going round for the pictures. */
internal class ExploreSample(private val art: List<String> = emptyList(), private val portraits: List<String> = art) {
    val sources = listOf(
        ExploreSource("navidrome", "Navidrome", ServerType.SUBSONIC),
        ExploreSource("youtube", "YouTube Music", ServerType.YOUTUBE_MUSIC),
        ExploreSource("spotify", "Spotify", ServerType.SPOTIFY),
        ExploreSource("soundcloud", "SoundCloud", ServerType.SOUNDCLOUD),
        ExploreSource("device", "This device", ServerType.LOCAL),
    )
    private var made = 0

    fun song(title: String, artist: String, album: String, source: Int = made): Song {
        val i = made++
        val from = sources[source % sources.size].key
        return Song("$from${MERGE_NAMESPACE_SEP}t$i", title, artist, album, art.getOrElse(i % art.size.coerceAtLeast(1)) { "" }, 178 + (i * 37) % 160,
            accentArgb = accentArgbFor(title), albumId = "$from${MERGE_NAMESPACE_SEP}al$i", artistId = "$from${MERGE_NAMESPACE_SEP}ar$i")
    }

    private fun artist(name: String, ring: Int, strength: Float, near: List<String>, plays: Int, titles: List<String>): MapArtist {
        val at = made
        return MapArtist(ExploreEngine.artistKey(name), name, ring, strength, near.map(ExploreEngine::artistKey), plays,
            titles.map { song(it, name, if (it.length % 2 == 0) it else "$name EP") }, portraits.getOrElse(at % portraits.size.coerceAtLeast(1)) { "" }, "youtube${MERGE_NAMESPACE_SEP}ar$at")
    }

    val map = listOf(
        artist("Lunar Tide", 0, 1f, emptyList(), 214, listOf("Low Orbit (Demo)", "Pale Harbour")),
        artist("Mara Quinn", 0, 0.84f, emptyList(), 162, listOf("Paper Satellites", "Ghostlight")),
        artist("Kofi Mensah", 0, 0.71f, emptyList(), 97, listOf("Harmattan", "Accra After Dark")),
        artist("Solène", 0, 0.66f, emptyList(), 88, listOf("Cinq Saisons")),
        artist("Nightjar", 0, 0.5f, emptyList(), 41, listOf("Field Recordings, Vol. 2")),
        artist("The Marlowe Sparks", 0, 0.42f, emptyList(), 29, listOf("Gasoline Hymns")),
        artist("Wren Holloway", 1, 1f, listOf("Lunar Tide", "Mara Quinn"), 0, listOf("Slow Burn", "Letters to a Lighthouse Keeper", "Ember")),
        artist("Glacier", 1, 0.86f, listOf("Lunar Tide", "Nightjar"), 0, listOf("Blue Hour", "Moraine")),
        artist("Ibeyi Okoro", 1, 0.8f, listOf("Kofi Mensah", "Solène"), 0, listOf("Market Day", "Ọmọ")),
        artist("Polaroid Kids", 1, 0.74f, listOf("Mara Quinn", "The Marlowe Sparks"), 0, listOf("Cassette Dreams")),
        artist("青葉市子", 1, 0.7f, listOf("Nightjar", "Solène"), 0, listOf("いりぐち", "機械仕掛乃宇宙")),
        artist("Hollow Pines", 2, 0.66f, listOf("The Marlowe Sparks"), 0, listOf("Winter Cartography")),
        artist("Aerial", 2, 0.62f, listOf("Lunar Tide"), 0, listOf("Gravity")),
        artist("Sankofa Brass Collective", 2, 0.6f, listOf("Kofi Mensah"), 0, listOf("Second Line")),
        artist("Velour", 2, 0.55f, listOf("Solène"), 0, listOf("Minuit Passé")),
        artist("DJ Kasimir", 2, 0.5f, listOf("Mara Quinn"), 0, listOf("4AM Frequencies")),
        artist("Field Hospital", 2, 0.48f, listOf("Nightjar"), 0, listOf("Ward")),
        artist("Juno Park", 2, 0.44f, listOf("Mara Quinn"), 0, listOf("Static Bloom")),
        artist("Tidewrack", 3, 0.6f, listOf("Glacier"), 0, listOf("Kelp")),
        artist("Oumou & the Lamps", 3, 0.56f, listOf("Ibeyi Okoro"), 0, listOf("Wick")),
        artist("Low Meadow", 3, 0.5f, listOf("Hollow Pines"), 0, listOf("Fescue")),
        artist("Kepler Drive", 3, 0.46f, listOf("Aerial"), 0, listOf("Apogee")),
        artist("Tam", 3, 0.4f, listOf("青葉市子"), 0, listOf("Rice Paper")),
        artist("Night Bus Choir", 3, 0.36f, listOf("DJ Kasimir"), 0, listOf("N29")),
    )

    val listens = map.flatMap { a -> a.songs.take(2).map { FirstListen(it, a.ring, if (a.ring == 0) listOf(a.name) else a.near.mapNotNull { k -> map.firstOrNull { it.key == k }?.name }) } }

    val trails = listOf(
        Trail(listOf(song("Golden Hour", "Lunar Tide", "Nocturne"), song("Blue Hour", "Glacier", "Firn"), song("Kelp", "Tidewrack", "Shore Leave"), song("Fathom Line", "Marrow & Salt", "Fathom Line"),
            song("Lantern Fish", "Abyssal", "Hadal"))),
        Trail(listOf(song("Harmattan", "Kofi Mensah", "Harmattan"), song("Second Line", "Sankofa Brass Collective", "Parade Season"), song("Wick", "Oumou & the Lamps", "Oil"),
            song("Tizita for a Broken Radio in the Kitchen", "Selam Assefa", "Tizita"), song("Dust", "Farouk Nahas", "Levant Nights"))),
    )

    val started = listOf("Nocturne" to (3 to 11), "Harmattan" to (7 to 8), "Cinq Saisons" to (2 to 5), "Saltwater Sessions (Live at the Harbour Hall)" to (4 to 7), "Neon Hours" to (6 to 12)).mapIndexed { i, (title, heard) ->
        val artist = map[i % 6].name
        StartedAlbum(album(title, artist, i), heard.first, heard.second, List(heard.second - heard.first) { song("$title, part ${it + 1}", artist, title) })
    }

    fun album(title: String, artist: String, i: Int) = Album("${sources[i % sources.size].key}${MERGE_NAMESPACE_SEP}album$i$title", title, artist, art.getOrElse((i * 3 + 1) % art.size.coerceAtLeast(1)) { "" }, 2019 + i % 8, 6 + i)

    private val shelf = listOf("Static Bloom", "Embers", "Glass Houses", "Tidal", "Signal / Noise", "Études in Blue", "Warehouse Tapes", "Heartland Radio")

    val page = ExplorePage(
        account = "me", day = 1, plays = 2_318, map = map, listens = listens, trails = trails, started = started,
        releases = shelf.take(6).mapIndexed { i, t -> NewRelease(album(t, map[i % 6].name, i + 20), map[i % 6].name, map[i % 6].plays) },
        waiting = shelf.reversed().mapIndexed { i, t -> album(t, map[(i + 6) % map.size].name, i + 40) },
        genres = listOf("Dream pop", "Synthpop", "Afrobeat", "Chanson", "Ambient", "Folk", "Modern classical", "House").map { ExploreGenre(it.lowercase(), it) },
        sources = sources,
    )

    val shelves = SourceShelves(listOf(
        HomeFeedSection("charts", "Top songs", items = map.take(12).map { HomeFeedItem.Track(it.songs.first()) }),
        HomeFeedSection("new", "New albums & singles", items = shelf.mapIndexed { i, t -> HomeFeedItem.Record(album(t, map[i + 4].name, i + 60)) }),
    ))
    val groups = listOf(ExploreGroup("Moods & moments", listOf("Chill" to 0xFF8FB4FF, "Energize" to 0xFFFFD080, "Focus" to 0xFFA8E6CF, "Workout" to 0xFFFF6E40, "Sleep" to 0xFF7B61FF, "Commute" to 0xFFE0A0FF)
        .map { (title, color) -> ExploreCategory(title, title.lowercase(), color) }))

    val genre = GenrePage(listens.take(7).map { it.song }, listOf(
        HomeFeedSection("pl", "YouTube Music playlists", items = listOf("Shoegaze Essentials", "Hazy Mornings", "Dream Pop Now", "Reverb Garden").mapIndexed { i, t ->
            HomeFeedItem.Collection(Playlist("youtube${MERGE_NAMESPACE_SEP}p$i", t, "YouTube Music", art.getOrElse(i % art.size.coerceAtLeast(1)) { "" }, 40 + i * 13, accentArgbFor(t))) }),
        HomeFeedSection("al", "In your library", items = shelf.take(5).mapIndexed { i, t -> HomeFeedItem.Record(album(t, map[i].name, i + 80)) }),
    ))
}

/** Holds a page still and notes what is asked of it. */
internal class StillExplore(start: ExploreState, private val sample: ExploreSample, private val shelves: Boolean = true) : ExploreModel {
    override val state = MutableStateFlow(start)
    var opened = 0
    var refreshed = 0

    override fun open() { opened++ }
    override fun refresh() { refreshed++ }
    override fun setReach(reach: Reach) = state.update { it.copy(reach = reach) }
    override fun dismiss(mark: String) = state.update { it.copy(dismissed = it.dismissed + mark) }
    override fun bringBack(mark: String) = state.update { it.copy(dismissed = it.dismissed - mark) }
    override fun setSource(key: String, on: Boolean) = state.update { s -> s.copy(page = s.page?.let { p -> p.copy(sources = p.sources.map { if (it.key == key) it.copy(on = on) else it }) }) }
    override fun browse(key: String, again: Boolean) = state.update {
        if (shelves) it.copy(shelves = it.shelves + (key to sample.shelves), groups = sample.groups) else it.copy(shelves = it.shelves + (key to SourceShelves(failed = true)))
    }
    override suspend fun category(params: String) = HomeData(sections = sample.genre.sections)
    override suspend fun genre(name: String): GenrePage = sample.genre
}

internal class HeardPreviews : PreviewOutput {
    val played = mutableListOf<String>()
    override suspend fun play(song: Song, startMs: suspend (durationMs: Long) -> Long, onPlaying: (lengthMs: Long) -> Unit) {
        played += song.title
        onPlaying(30_000)
        awaitCancellation()
    }
}

/** What the page asked of the app, one line for each. */
internal fun stillHost(scope: CoroutineScope, asked: MutableList<String> = mutableListOf(), output: PreviewOutput = HeardPreviews(), dig: DigModel? = null): ExploreHost {
    val player = object : PreviewedPlayer {
        override val playing: Flow<Boolean> = MutableStateFlow(false)
        override fun hold() = Unit
        override fun release(resume: Boolean) = Unit
    }
    return ExploreHost(
        previews = SongPreviews(scope, output, player, lyrics = { null }, onFailed = {}),
        open = { kind, id -> asked += "open $kind ${id.substringAfter(MERGE_NAMESPACE_SEP)}" },
        play = { songs, i -> asked += "play ${songs[i].title} of ${songs.size}" },
        playNext = { asked += "next ${it.title}" },
        addToQueue = { asked += "queue ${it.title}" },
        isLiked = { false },
        toggleLike = { asked += "like ${it.title}" },
        savePlaylist = { name, songs -> asked += "save $name ${songs.size}" },
        openGenre = { asked += "genre $it" },
        openCategory = { asked += "mood ${it.params}" },
        dig = dig,
        openDig = { asked += "dig" },
        hintIndent = { if (com.aurora.music.ui.theme.isPaperTheme()) 20.dp else 14.dp },
        shelf = { section ->
            val margin = LocalPageGutter.current
            Box(Modifier.padding(horizontal = margin)) { FeedSection(section, margin, { kind, id -> asked += "open $kind $id" }) { songs, i -> asked += "play ${songs[i].title}" } }
        },
    )
}
