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
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

// what goes with a song or a list, as far as the sources have answered; [unread] when the list itself can't be had
data class RelatedPage(val songs: List<Song> = emptyList(), val artists: List<Artist> = emptyList(), val albums: List<Album> = emptyList(), val waiting: Boolean = true, val unread: Boolean = false) {
    val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty() && albums.isEmpty()
}

// what the screens ask of [Related]
interface RelatedModel {
    // fills in as the sources answer, and stops asking when nobody looks any more
    fun of(song: Song): Flow<RelatedPage>
    // the same for a whole page, going by a few of its songs
    fun of(list: DigList): Flow<RelatedPage>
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

    // what one source plays after [from], with that song as it has it
    internal class Answer(val source: EverySource.Source, val from: Song, val own: Song?, val songs: List<Song>)

    // the songs it goes by, and for a list what it has already
    private class Start(val songs: List<Song>, val had: Set<String> = emptySet(), val artists: Set<String> = emptySet(), val by: String? = null)

    override fun sourceOf(song: Song): String = sources.of(song.id)?.label.orEmpty()

    override fun of(song: Song): Flow<RelatedPage> = flow {
        if (!ExploreEngine.isSong(song)) { emit(RelatedPage(waiting = false)); return@flow }
        val mark = markOf(ExploreEngine.trackKey(song))
        synchronized(kept) { kept[mark] }?.let { emit(visible(it)); return@flow }
        emit(RelatedPage())
        // skipping through a queue asks nobody
        delay(SKIPPED_MS)
        gather(Start(listOf(song)), mark)
    }.flowOn(Dispatchers.IO)

    override fun of(list: DigList): Flow<RelatedPage> = flow {
        emit(RelatedPage())
        val songs = background.songsOf(list, repository) { background.within(READ_MS) { repository.detail(list.kind, list.id) } }
        val some = standFor(songs, STARTS)
        if (some.isEmpty()) { emit(RelatedPage(waiting = false, unread = true)); return@flow }
        val had = songs.mapTo(HashSet(), ::markOf)
        val mark = markOf(listOf(list.kind, list.id, had.sorted().hashCode()).joinToString("|"))
        synchronized(kept) { kept[mark] }?.let { emit(visible(it)); return@flow }
        // an artist's own songs are on their page
        gather(Start(some, had, songs.mapTo(HashSet()) { ExploreEngine.artistKey(it.artist) }, ExploreEngine.artistKey(list.title).takeIf { list.kind == "artist" }), mark)
    }.flowOn(Dispatchers.IO)

    private fun markOf(what: String) = listOf(repository.libraryIdentity, sources.all().map { it.key }.sorted(), explore().off.sorted(), what).joinToString("\u0000")

    private suspend fun FlowCollector<RelatedPage>.gather(start: Start, mark: String) = coroutineScope {
        val asked = radios.asked()
        val size = asked.size * start.songs.size
        val gate = Semaphore(maxOf(AT_ONCE, asked.size))
        val heard = MutableStateFlow(emptyList<Answer>())
        fun leaveOut(song: Song) = isOut(song) || start.had.isNotEmpty() && markOf(song) in start.had || start.by != null && ExploreEngine.artistKey(song.artist) == start.by
        for (song in start.songs) for (source in asked) launch { val answer = gate.withPermit { ask(song, source) }; heard.update { it + answer } }
        heard.first { all -> all.size == size || all.any { it.songs.isNotEmpty() } }
        withTimeoutOrNull(SLOW_MS) { heard.first { it.size == size } }
        var page = RelatedPage(blend(start.songs, heard.value, asked, ::leaveOut))
        if (page.songs.isNotEmpty()) emit(visible(page))
        val all = heard.first { it.size == size }
        // what is on the screen stays where it is, a late answer only adds to it
        val there = page.songs.mapTo(HashSet(), ::markOf)
        page = page.copy(songs = (page.songs + blend(start.songs, all, asked, ::leaveOut).filter { markOf(it) !in there }).take(SONGS))
        // a page shows the albums of its artist itself
        val albums = async { if (start.had.isEmpty()) albumsNextTo(start.songs.single(), all) else emptyList() }
        val artists = async { artistsNextTo(start, all) }
        emit(visible(page))
        page = page.copy(albums = albums.await(), artists = artists.await(), waiting = false)
        if (!page.isEmpty) synchronized(kept) { kept[mark] = page }
        emit(visible(page))
    }

    private fun isOut(song: Song) = repository.isHidden(song) || explore().dismissed.let { Explore.songMark(song) in it || Explore.ARTIST_MARK + ExploreEngine.artistKey(song.artist) in it }

    // without what was sent away since
    private fun visible(page: RelatedPage) = page.copy(songs = page.songs.filterNot(::isOut), artists = page.artists.filter { Explore.ARTIST_MARK + ExploreEngine.artistKey(it.name) !in explore().dismissed })

    private suspend fun ask(song: Song, source: EverySource.Source): Answer {
        // a server says little about a song it doesn't have
        val own = if (radios.isFrom(song, source)) song else if (source.isCatalogue) background.within(ANSWER_MS) { source.copyOf(song) } else null
        val songs = own?.takeIf { radios.speaksFor(it, source) }?.let { background.within(ANSWER_MS) { radios.after(it, source) } }
        return Answer(source, song, own, songs.orEmpty())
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

    private suspend fun artistsNextTo(start: Start, answers: List<Answer>): List<Artist> = coroutineScope {
        val anchors = start.songs.groupBy { ExploreEngine.artistKey(it.artist) }.map { (key, songs) -> Anchor(key, ExploreEngine.leadOf(songs.first().artist), 1.0, 0, songs) }
        val echoes = answers.map { Echo(ExploreEngine.artistKey(it.from.artist), it.source.key, Explore.trust(it.source.type), it.songs) }
        ExploreEngine.neighbours(anchors, echoes, ExploreEngine.Taste(emptyList(), MixClock(now(), 0)), dismissed = start.artists, hidden = ::isOut)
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
        fun blend(start: List<Song>, answers: List<Answer>, order: List<EverySource.Source>, leaveOut: (Song) -> Boolean = { false }): List<Song> {
            class Found { var score = 0.0; val copies = LinkedHashMap<EverySource.Source, Song>() }
            // from a live take one may lead to another
            val anyTake = start.all(Versions::isMarked)
            val tunes = start.mapNotNullTo(HashSet()) { Versions.tune(it.title).ifEmpty { null } }
            fun isFrom(answer: Answer) = answer.own?.id == answer.from.id
            val uploaded = answers.filter { isFrom(it) && it.source.type == ServerType.SOUNDCLOUD }.mapTo(HashSet()) { it.from.id }
            val found = LinkedHashMap<String, Found>()
            for (answer in answers) {
                val seen = HashSet<String>()
                answer.songs.filter { ExploreEngine.introduces(it, leaveOut) && !Versions.isCopy(it) && (anyTake || !Versions.isMarked(it)) }.forEach { each ->
                    val mark = markOf(each)
                    // one of the songs themselves again, by whoever
                    if (Versions.tune(each.title) in tunes || !seen.add(mark)) return@forEach
                    // an upload without an album says less, unless that is where the song is from
                    val trust = Explore.trust(answer.source.type) * if (answer.source.type == ServerType.SOUNDCLOUD && each.album.isBlank() && answer.from.id !in uploaded) 0.5 else 1.0
                    found.getOrPut(mark, ::Found).apply { score += trust / (1 + (seen.size - 1) / RANK_HALF); copies.putIfAbsent(answer.source, each) }
                }
            }
            val from = answers.filter(::isFrom).groupingBy { it.source }.eachCount().maxByOrNull { it.value }?.key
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
        // songs that stand for a list
        private const val STARTS = 5
        private const val AT_ONCE = 6
        private const val FACES_KEPT = 500
        private const val SKIPPED_MS = 500L
        private const val SLOW_MS = 3_000L
        private const val ANSWER_MS = 9_000L
        private const val FACE_MS = 6_000L
    }
}
