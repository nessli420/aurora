package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.ServerType
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

// what goes with a song, as far as the sources have answered
data class RelatedPage(val songs: List<Song> = emptyList(), val artists: List<Artist> = emptyList(), val albums: List<Album> = emptyList(), val waiting: Boolean = true) {
    val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty() && albums.isEmpty()
}

// what the screens ask of [Related]
interface RelatedModel {
    // fills in as the sources answer, and stops asking when nobody looks any more
    fun of(song: Song): Flow<RelatedPage>
    fun sourceOf(song: Song): String
}

// the songs, artists and albums closest to a song on every source explore asks
class Related(
    private val repository: MusicRepository,
    private val sources: EverySource,
    private val explore: () -> ExploreState = { ExploreState() },
    private val now: () -> Long = System::currentTimeMillis,
) : RelatedModel {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val radios = SongRadios(repository, sources, explore)
    private val kept = object : LinkedHashMap<String, RelatedPage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RelatedPage>) = size > KEPT
    }
    private val faces = ConcurrentHashMap<String, String>()

    // what one source plays after the song, with the song as it has it
    internal class Answer(val source: EverySource.Source, val own: Song?, val songs: List<Song>)

    override fun sourceOf(song: Song): String = sources.of(song.id)?.label.orEmpty()

    override fun of(song: Song): Flow<RelatedPage> = flow {
        if (!ExploreEngine.isSong(song)) { emit(RelatedPage(waiting = false)); return@flow }
        val mark = listOf(repository.libraryIdentity, sources.all().map { it.key }.sorted(), explore().off.sorted(), ExploreEngine.trackKey(song)).joinToString("\u0000")
        synchronized(kept) { kept[mark] }?.let { emit(visible(it)); return@flow }
        emit(RelatedPage())
        // skipping through a queue asks nobody
        delay(SKIPPED_MS)
        coroutineScope {
            val asked = radios.asked()
            val heard = MutableStateFlow(emptyList<Answer>())
            asked.forEach { source -> launch { val answer = ask(song, source); heard.update { it + answer } } }
            heard.first { all -> all.size == asked.size || all.any { it.songs.isNotEmpty() } }
            withTimeoutOrNull(SLOW_MS) { heard.first { it.size == asked.size } }
            var page = RelatedPage(blend(song, heard.value, asked, ::isOut))
            if (page.songs.isNotEmpty()) emit(visible(page))
            val all = heard.first { it.size == asked.size }
            // what is on the screen stays where it is, a late answer only adds to it
            val there = page.songs.mapTo(HashSet(), ::markOf)
            page = page.copy(songs = (page.songs + blend(song, all, asked, ::isOut).filter { markOf(it) !in there }).take(SONGS))
            val albums = async { albumsNextTo(song, all) }
            val artists = async { artistsNextTo(song, all) }
            emit(visible(page))
            page = page.copy(albums = albums.await(), artists = artists.await(), waiting = false)
            if (!page.isEmpty) synchronized(kept) { kept[mark] = page }
            emit(visible(page))
        }
    }.flowOn(Dispatchers.IO)

    private fun isOut(song: Song) = repository.isHidden(song) || explore().dismissed.let { Explore.songMark(song) in it || Explore.ARTIST_MARK + ExploreEngine.artistKey(song.artist) in it }

    // without what was sent away since
    private fun visible(page: RelatedPage) = page.copy(songs = page.songs.filterNot(::isOut), artists = page.artists.filter { Explore.ARTIST_MARK + ExploreEngine.artistKey(it.name) !in explore().dismissed })

    private suspend fun ask(song: Song, source: EverySource.Source): Answer {
        // a server says little about a song it doesn't have
        val own = if (radios.isFrom(song, source)) song else if (source.isCatalogue) background.within(ANSWER_MS) { source.copyOf(song) } else null
        val songs = own?.takeIf { radios.speaksFor(it, source) }?.let { background.within(ANSWER_MS) { radios.after(it, source) } }
        return Answer(source, own, songs.orEmpty())
    }

    // the page of the artist where the most is known of them, without a search as the song leads there
    private suspend fun albumsNextTo(song: Song, answers: List<Answer>): List<Album> {
        val own = answers.filter { radios.isFrom(song, it.source) }
        val pages = own.filter { it.source.type in ARTIST_PAGES } + ARTIST_PAGES.mapNotNull { type -> answers.firstOrNull { it.source.type == type } } + own
        val playing = ExploreEngine.albumKey(song.artist, song.album)
        for (answer in pages.distinct()) {
            val id = answer.own?.artistId?.substringAfter(MERGE_NAMESPACE_SEP)?.takeIf { it.isNotBlank() } ?: continue
            val albums = background.within(ANSWER_MS) { answer.source.backend.detail("artist", answer.source.idOf(id))?.albums }.orEmpty()
                .filter { ExploreEngine.albumKey(it.artist.ifBlank { song.artist }, it.title) != playing }.distinctBy { ExploreEngine.albumKey(song.artist, it.title) }
            if (albums.isNotEmpty()) return albums.take(ALBUMS).map(repository::filed)
        }
        return emptyList()
    }

    private suspend fun artistsNextTo(song: Song, answers: List<Answer>): List<Artist> = coroutineScope {
        val anchor = Anchor(ExploreEngine.artistKey(song.artist), ExploreEngine.leadOf(song.artist), 1.0, 0, listOf(song))
        val echoes = answers.map { Echo(anchor.key, it.source.key, Explore.trust(it.source.type), it.songs) }
        ExploreEngine.neighbours(listOf(anchor), echoes, ExploreEngine.Taste(emptyList(), MixClock(now(), 0)), hidden = ::isOut)
            .filter { it.artistId.isNotBlank() }.take(ARTISTS).map { artist -> async { Artist(artist.artistId, artist.name, faceOf(artist), 0) } }.awaitAll()
    }

    private suspend fun faceOf(artist: MapArtist): String = faces[artist.artistId] ?: run {
        val source = sources.of(artist.artistId)
        val face = source?.let { background.within(FACE_MS) { it.backend.detail("artist", artist.artistId)?.info?.artUrl } }?.takeIf { it.isNotBlank() }
        if (faces.size > FACES_KEPT) faces.clear()
        face?.also { faces[artist.artistId] = it } ?: artist.picture
    }

    internal companion object {
        // the same song by the same artist, whichever edition of it
        private fun markOf(song: Song) = ExploreEngine.artistKey(song.artist) + "|" + Versions.tune(song.title).ifEmpty { ExploreEngine.trackKey(song) }

        // one list out of what every source plays: the higher up and the more of them agree, the better
        fun blend(song: Song, answers: List<Answer>, order: List<EverySource.Source>, leaveOut: (Song) -> Boolean = { false }): List<Song> {
            class Found { var score = 0.0; val copies = LinkedHashMap<EverySource.Source, Song>() }
            // from a live take one may lead to another
            val anyTake = Versions.isMarked(song)
            val tune = Versions.tune(song.title)
            val uploaded = answers.any { it.own != null && it.own.id == song.id && it.source.type == ServerType.SOUNDCLOUD }
            val found = LinkedHashMap<String, Found>()
            for (answer in answers) {
                val seen = HashSet<String>()
                answer.songs.filter { ExploreEngine.introduces(it, leaveOut) && !Versions.isCopy(it) && (anyTake || !Versions.isMarked(it)) }.forEach { each ->
                    val mark = markOf(each)
                    // the song itself again, by whoever
                    if (tune.isNotEmpty() && Versions.tune(each.title) == tune || !seen.add(mark)) return@forEach
                    // an upload without an album says less, unless that is where the song is from
                    val trust = Explore.trust(answer.source.type) * if (answer.source.type == ServerType.SOUNDCLOUD && each.album.isBlank() && !uploaded) 0.5 else 1.0
                    found.getOrPut(mark, ::Found).apply { score += trust / (1 + (seen.size - 1) / RANK_HALF); copies.putIfAbsent(answer.source, each) }
                }
            }
            val from = answers.firstOrNull { it.own?.id == song.id }?.source
            fun best(copies: Map<EverySource.Source, Song>): Song = copies.minByOrNull { (source, _) -> if (source.inLibrary) 0 else if (source === from) 1 else 2 + order.indexOf(source).coerceAtLeast(0) }!!.value
            val each = HashMap<String, Int>()
            return found.values.sortedByDescending { it.score }.map { best(it.copies) }.filter { each.merge(ExploreEngine.artistKey(it.artist), 1, Int::plus)!! <= EACH }.take(SONGS)
        }

        private val ARTIST_PAGES = listOf(ServerType.SPOTIFY, ServerType.APPLE_MUSIC, ServerType.YOUTUBE_MUSIC)
        private const val RANK_HALF = 12.0
        private const val SONGS = 30
        private const val EACH = 2
        private const val ARTISTS = 10
        private const val ALBUMS = 14
        private const val KEPT = 40
        private const val FACES_KEPT = 500
        private const val SKIPPED_MS = 500L
        private const val SLOW_MS = 3_000L
        private const val ANSWER_MS = 9_000L
        private const val FACE_MS = 6_000L
    }
}
