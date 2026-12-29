package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.LOCAL_PLAYLIST_PREFIX
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.ServerType
import com.aurora.music.data.artistsMatch
import com.aurora.music.data.isImportedSongId
import com.aurora.music.data.persistBackupFileAtomically
import com.aurora.music.data.readStoreFile
import com.aurora.music.data.recordingTitlesMatch
import com.aurora.music.data.remote.MusicIndex
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.unreadableCopies
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

// what the screens ask of [Dig]
interface DigModel {
    val state: StateFlow<DigState>

    // the first screen is open: finds songs of yours to start from
    fun open()
    fun find(query: String): Flow<List<Song>>
    // [elsewhere] when it was picked outside the dig itself
    fun start(song: Song, elsewhere: Boolean = false)
    fun start(list: DigList)
    // to another song
    fun pick()
    fun set(dial: DigDial, value: Int?)
    fun choose(places: List<DigPlace>)
    fun dig()
    fun answer(liked: Boolean)
    fun undo()
    fun retry()

    // one screen back; false when that leads out of it
    fun back(): Boolean
    fun sourceOf(song: Song): String
}

// from one song, a playlist, an album or an artist to others like it, further with every yes and somewhere else after every no
class Dig(
    private val repository: MusicRepository,
    private val sources: EverySource,
    private val history: PlayHistoryStore,
    private val file: File?,
    private val ear: SongEar,
    private val index: MusicIndex,
    private val explore: () -> ExploreState = { ExploreState() },
    private val now: () -> Long = System::currentTimeMillis,
) : DigModel {
    private val gson = ServerLinks.gson
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // the engine is only touched here, one step at a time
    private val line = Dispatchers.Default.limitedParallelism(1)
    private val turn = CoroutineScope(SupervisorJob() + line)
    private val keeper = SongKeeper(repository, sources)
    private val radios = SongRadios(repository, sources, explore)
    private val saving = Mutex()
    private val _state = MutableStateFlow(DigState())
    override val state: StateFlow<DigState> = _state.asStateFlow()

    @Volatile private var hunt: Hunt? = null
    private var preparing: Job? = null
    private var listing: Job? = null
    private var knowing: Pair<String, Deferred<Known>>? = null
    @Volatile private var past = emptyList<PastAnswer>()
    private val inPlaylists = ConcurrentHashMap<String, Set<String>>()
    // one song after the other, in the order they were liked
    private var keeping: Job? = null
    // where songs go when it starts from one song, which a playlist leaves alone
    @Volatile private var usualPlaces = emptyList<DigPlace>()
    @Volatile private var placesLookedAt = false
    // the listener chose places for this playlist
    @Volatile private var placesPicked = false
    @Volatile private var editable: Boolean? = null
    // the songs that stand for a list, and everything it has
    @Volatile private var roots = emptyList<Song>()
    @Volatile private var inList = emptySet<String>()
    @Volatile private var listArtists = emptySet<String>()
    // who an album or an artist's page is by
    @Volatile private var lead: String? = null
    // after the fields it fills, which would be emptied again otherwise
    private val loading = background.async { load() }

    private class PastAnswer(val song: String?, val artist: String?, val liked: Boolean, val at: Long)
    private class SavedPlace(val kind: String?, val source: String?, val id: String?, val title: String?, val label: String?, val art: String?)
    private class Kept(val similarity: Int? = null, val popularity: Int? = null, val energy: Int? = null, val vocals: Int? = null, val tempo: Int? = null,
        val places: List<SavedPlace>? = null, val answers: List<PastAnswer>? = null)

    private class Known(val taste: ExploreEngine.Taste, val liked: List<Song>) {
        val likedKeys = liked.mapTo(HashSet(), ExploreEngine::trackKey)
    }

    private fun load() {
        val from = file ?: return
        fun read(it: File) = gson.fromJson(it.readText(), Kept::class.java)
        // something held these at an earlier start, and what was saved since began without them
        val earlier = unreadableCopies(from).mapNotNull { copy -> runCatching { read(copy) }.getOrNull()?.let { copy to it } }
        val all = earlier.map { it.second } + listOfNotNull(readStoreFile(from, ::read))
        val kept = all.firstOrNull() ?: return
        past = all.flatMap { it.answers.orEmpty() }.filter { it.song != null && it.artist != null }.distinctBy { it.song to it.at }.takeLast(REMEMBERED)
        val places = kept.places.orEmpty().mapNotNull { p ->
            DigPlace(DigPlace.Kind.entries.firstOrNull { it.name == p.kind } ?: return@mapNotNull null, p.source.orEmpty(), p.id.orEmpty(), p.title.orEmpty(), p.label.orEmpty(), p.art.orEmpty())
        }
        usualPlaces = places
        _state.update { it.copy(dials = DigDials(kept.similarity ?: DigDials().similarity, kept.popularity, kept.energy, kept.vocals, kept.tempo), chosen = if (it.list?.isPlaylist == true) it.chosen else it.chosen.ifEmpty { places }) }
        if (earlier.isNotEmpty() && write(from)) earlier.forEach { it.first.delete() }
    }

    private fun save() {
        val target = file ?: return
        // nothing goes over what is still being read
        background.launch { loading.await(); saving.withLock { write(target) } }
    }

    private fun write(target: File): Boolean {
        val s = _state.value
        val d = s.dials
        val kept = Kept(d.similarity, d.popularity, d.energy, d.vocals, d.tempo, usualPlaces.map { SavedPlace(it.kind.name, it.source, it.id, it.title, it.label, it.art) }, past)
        return runCatching {
            target.parentFile?.mkdirs()
            persistBackupFileAtomically(target, gson.toJson(kept).toByteArray())
        }.isSuccess
    }

    // the plays are gone, and with them what was learned here
    fun clear() {
        past = emptyList()
        file?.let(::unreadableCopies).orEmpty().forEach { it.delete() }
        recheck()
        _state.update { DigState(dials = it.dials, chosen = usualPlaces) }
        save()
    }

    // the library or its accounts changed
    fun recheck() {
        synchronized(this) { knowing?.second?.cancel(); knowing = null }
        placesLookedAt = false
        _state.update { it.copy(suggestions = null, places = null) }
        _state.value.let { s -> (s.seed ?: roots.firstOrNull())?.takeIf { s.stage != DigStage.PICK }?.let(::findPlaces) }
    }

    private fun known(): Deferred<Known> = synchronized(this) {
        val account = repository.libraryIdentity
        knowing?.takeIf { it.first == account && !it.second.isCancelled }?.second ?: background.async {
            val events = history.snapshot()
            val clock = MixClock(now(), TimeZone.getDefault().getOffset(now()).toLong())
            Known(ExploreEngine.Taste(events, clock), quietly(LIBRARY_MS) { repository.starredSongs() }.orEmpty())
        }.also { knowing = account to it }
    }

    override fun open() {
        if (_state.value.suggestions != null) return
        background.launch {
            loading.await()
            val known = known().await()
            val played = known.taste.anchors(count = 12).flatMap { it.songs.take(2) }
            val liked = known.liked.filter(ExploreEngine::isSong).take(12)
            val both = (0 until 24).flatMap { listOfNotNull(liked.getOrNull(it), played.getOrNull(it)) }
            _state.update { s -> s.copy(suggestions = both.filterNot { isImportedSongId(it.id) || repository.isHidden(it) }.distinctBy(ExploreEngine::trackKey).take(SUGGESTED)) }
        }
    }

    override fun find(query: String): Flow<List<Song>> = channelFlow {
        if (query.isBlank()) return@channelFlow
        val from = withContext(Dispatchers.IO) { sources.all().let { all -> all.filter { it.isCatalogue }.distinctBy { it.type } + all.filter { !it.isCatalogue } } }
        val answers = ConcurrentHashMap<Int, List<Song>>()
        send(emptyList())
        from.mapIndexed { i, source ->
            launch {
                val songs = quietly(ANSWER_MS) { source.backend.search(query.trim()).songs.map { repository.filed(it, source.backend) } }.orEmpty()
                answers[i] = songs.filter(ExploreEngine::isSong).take(FOUND)
                val lists = from.indices.mapNotNull { answers[it] }
                send((0 until FOUND).flatMap { rank -> lists.mapNotNull { it.getOrNull(rank) } }.distinctBy(ExploreEngine::trackKey))
            }
        }
    }

    override fun sourceOf(song: Song): String = sources.of(song.id)?.label.orEmpty()

    override fun start(song: Song, elsewhere: Boolean) {
        begin { it.copy(seed = song, seedTraits = DigTraits(similarity = 100), chosen = usualPlaces, fromElsewhere = elsewhere) }
        preparing = background.launch {
            loading.await()
            known()
            findPlaces(song)
            measure(listOf(song))
        }
    }

    override fun start(list: DigList) {
        val places = if (list.isPlaylist) listOfNotNull(placeOf(list) ?: if (list.kind == LIKED) null else newFor(list)) else usualPlaces
        begin { it.copy(list = list, ready = false, chosen = places, fromElsewhere = true) }
        readList(list)
    }

    private fun begin(change: (DigState) -> DigState) {
        stop()
        preparing?.cancel()
        measured = emptyList()
        roots = emptyList()
        inList = emptySet()
        listArtists = emptySet()
        lead = null
        placesPicked = false
        editable = null
        _state.update { change(DigState(DigStage.DIALS, measuring = true, dials = it.dials, places = it.places, suggestions = it.suggestions)) }
    }

    private fun readList(list: DigList) {
        preparing = background.launch {
            loading.await()
            known()
            fun here(change: (DigState) -> DigState) = _state.update { s -> if (s.list === list) change(s) else s }
            here { it.copy(unread = false, measuring = true) }
            val page = async { quietly(LIBRARY_MS) { repository.detail(list.kind, list.id) } }
            val songs = background.songsOf(list, repository) { page.await() }
            val standing = standFor(songs, ROOTS)
            if (standing.isEmpty()) return@launch here { it.copy(unread = true, measuring = false) }
            inList = songs.mapTo(HashSet(), ::seenAs)
            listArtists = songs.mapTo(HashSet()) { ExploreEngine.artistKey(it.artist) }
            lead = if (list.kind == ALBUM || list.kind == ARTIST) leadOf(list, songs) else null
            roots = standing
            here { it.copy(ready = true, listSize = songs.size) }
            findPlaces(standing.first())
            launch { editable = page.await()?.info?.editable; settle() }
            measure(standing.take(MEASURED))
        }
    }

    // the artist themselves, or whoever most of an album is by; one by many has no such artist
    private fun leadOf(list: DigList, songs: List<Song>): String? =
        ExploreEngine.artistKey(list.title).takeIf { list.kind == ARTIST && it in listArtists }
            ?: songs.groupingBy { ExploreEngine.artistKey(it.artist) }.eachCount().entries.firstOrNull { it.value * 2 > songs.size }?.key

    // where the songs it starts from sit on the dials; for several that is the middle
    private suspend fun measure(songs: List<Song>) {
        val finds = songs.map { DigEngine.Find(ExploreEngine.trackKey(it), it, ExploreEngine.artistKey(it.artist)) }
        val from = _state.value.let { it.seed to it.list }
        fun <T : Comparable<T>> middle(of: (DigEngine.Find) -> T?) = finds.mapNotNull(of).sorted().let { it.getOrNull(it.size / 2) }
        fun show(done: Boolean) = _state.update { s ->
            if (s.seed !== from.first || s.list !== from.second) s
            else s.copy(measuring = !done, seedTraits = DigTraits(100, middle { it.popularity }, middle { it.sound?.energy }, middle { it.sound?.vocals }, middle { it.bpm }, finds.singleOrNull()?.let { f -> f.plays.takeIf { !f.guessed } }))
        }
        coroutineScope {
            for (find in finds) launch {
                val counting = launch { count(find, asking = true).on(find); show(false) }
                // the count can bring the length, and with it the part to listen to
                if (find.seconds <= 0) counting.join()
                launch { find.sound = listen(find); find.heard = true; show(false) }
            }
        }
        measured = finds
        show(true)
    }
    @Volatile private var measured = emptyList<DigEngine.Find>()

    override fun pick() {
        stop()
        preparing?.cancel()
        _state.update { it.copy(stage = DigStage.PICK, fromElsewhere = false) }
    }

    private fun findPlaces(sample: Song) {
        if (_state.value.places != null) return settle()
        if (listing?.isActive == true) return
        listing = background.launch {
            val places = keeper.places(sample)
            _state.update { it.copy(places = places) }
            settle()
        }
    }

    // what is chosen has to be there, and nothing chosen yet becomes the usual
    @Synchronized private fun settle() {
        // the update can run twice, and sets this itself
        val lookedAt = placesLookedAt
        _state.update { s ->
            val places = s.places ?: return
            val there = places.associateBy { it.key }
            fun List<DigPlace>.still() = mapNotNull { if (it.kind == DigPlace.Kind.NEW) it else there[it.key] }
            val chosen = when {
                s.list?.isPlaylist == true -> if (placesPicked) s.chosen else defaultsFor(s.list, places, there)
                lookedAt -> s.chosen
                else -> s.chosen.still().ifEmpty { listOfNotNull(usual(s.seed?.id ?: s.list?.id.orEmpty(), places)) }.also { usualPlaces = it; placesLookedAt = true }
            }
            s.copy(chosen = chosen)
        }
        _state.value.chosen.forEach(::read)
    }

    // the playlist itself where it can be added to, or else a new one next to it
    private fun defaultsFor(list: DigList, places: List<DigPlace>, there: Map<String, DigPlace>): List<DigPlace> {
        if (list.kind == LIKED) return listOfNotNull(usual(list.id, places))
        val own = placeOf(list)?.takeIf { editable != false }
        // a service that didn't list its playlists can't say no
        val fits = own?.let { there[it.key] ?: it.takeIf { places.none { p -> p.kind == DigPlace.Kind.PLAYLIST && p.source == own.source } } }
        val new = newFor(list)
        return listOf(fits ?: made[new.key]?.let { there[it.key] } ?: new.also { made.remove(it.key) })
    }

    private fun newFor(list: DigList) = DigPlace(DigPlace.Kind.NEW, title = list.around.ifBlank { list.title })

    private fun placeOf(list: DigList): DigPlace? {
        if (list.kind != "playlist") return null
        val ours = list.id.substringAfter(MERGE_NAMESPACE_SEP).startsWith(LOCAL_PLAYLIST_PREFIX)
        val source = if (ours) null else sources.of(list.id) ?: return null
        return DigPlace(DigPlace.Kind.PLAYLIST, source?.key ?: SongKeeper.OURS, list.id, list.title, source?.label ?: "Aurora", list.art)
    }

    // the hearts of where [id] is from, or else of an account
    private fun usual(id: String, places: List<DigPlace>): DigPlace? {
        val hearts = places.filter { it.kind == DigPlace.Kind.LIKED }
        val own = sources.all().filter { it.isOwn }.mapTo(HashSet()) { it.key }
        return hearts.firstOrNull { it.source == sources.of(id)?.key } ?: hearts.firstOrNull { it.source in own }
    }

    private fun read(place: DigPlace) {
        if (place.kind != DigPlace.Kind.PLAYLIST || inPlaylists.containsKey(place.key)) return
        background.launch { inPlaylists[place.key] = keeper.held(place).mapTo(HashSet(), ExploreEngine::trackKey); hunt?.kick?.trySend(Unit) }
    }

    override fun set(dial: DigDial, value: Int?) {
        _state.update { it.copy(dials = it.dials.with(dial, value), end = null) }
        val dials = _state.value.dials
        hunt?.let { h -> turn.launch { h.engine.dials = dials; _state.update { it.copy(ifLiked = null, ifDisliked = null) }; h.goOn() } }
        save()
    }

    // never while [settle] is at it, which would put its own guess over the choice
    @Synchronized override fun choose(places: List<DigPlace>) {
        placesPicked = true
        if (_state.value.list?.isPlaylist != true) { usualPlaces = places; placesLookedAt = true }
        _state.update { it.copy(chosen = places) }
        places.forEach(::read)
        save()
    }

    override fun dig() {
        val from = _state.value.let { s -> if (s.list == null) listOfNotNull(s.seed) else roots }.ifEmpty { return }
        stop()
        val engine = DigEngine(from, { artist -> artist in listArtists || tasteNow?.knows(artist) == true }, learned(), ::isKnown, lead)
        engine.dials = _state.value.dials
        for (known in measured) engine.origins.firstOrNull { it.key == known.key }?.let {
            it.copies.putAll(known.copies)
            it.plays = known.plays
            it.guessed = known.guessed
            it.sound = known.sound
            it.counted = known.counted
            it.heard = known.heard
        }
        val h = Hunt(engine)
        hunt = h
        _state.update { it.copy(stage = DigStage.DECK, card = null, ifLiked = null, ifDisliked = null, answers = emptyList(), seen = 0, end = null, deaf = false) }
        h.job = background.launch {
            try {
                loading.await()
                knownNow = quietly(LIBRARY_MS) { known().await() }
                h.run()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                AppLog.w("Dig", "failed: ${e.message}")
                _state.update { s -> if (hunt === h && s.card == null) s.copy(end = DigEnd.NO_ANSWER) else s }
            }
        }
    }

    @Volatile private var knownNow: Known? = null
    private val tasteNow: ExploreEngine.Taste? get() = knownNow?.taste

    private fun isKnown(find: DigEngine.Find): Boolean {
        val known = knownNow
        val dismissed = explore().dismissed
        return inList.isNotEmpty() && seenAs(find.song) in inList || known != null && (known.taste.hasHeard(find.song) || find.key in known.likedKeys) || repository.isHidden(find.song) ||
            ExploreEngine.SONG_MARK + find.key in dismissed || Explore.ARTIST_MARK + find.artist in dismissed ||
            _state.value.chosen.any { inPlaylists[it.key]?.contains(find.key) == true }
    }

    private fun learned(): DigPast = past.let { all ->
        DigPast(all.mapNotNullTo(HashSet()) { it.song }, all.filter { it.liked }.groupingBy { it.artist.orEmpty() }.eachCount(), all.filter { !it.liked }.groupingBy { it.artist.orEmpty() }.eachCount())
    }

    private fun stop() {
        hunt?.job?.cancel()
        hunt = null
    }

    override fun retry() = _state.value.list?.takeIf { _state.value.unread }?.let(::readList) ?: dig()

    override fun back(): Boolean = when (_state.value.stage) {
        DigStage.PICK -> false
        DigStage.DIALS -> if (_state.value.fromElsewhere) false else { pick(); true }
        DigStage.DECK -> { stop(); _state.update { it.copy(stage = DigStage.DIALS, card = null, ifLiked = null, ifDisliked = null, end = null) }; true }
    }

    override fun answer(liked: Boolean) {
        val h = hunt ?: return
        var given: DigCard? = null
        var places = emptyList<DigPlace>()
        _state.update { s ->
            val card = s.card ?: return
            given = card
            places = s.chosen
            s.copy(card = if (liked) s.ifLiked else s.ifDisliked, ifLiked = null, ifDisliked = null,
                answers = s.answers + DigAnswer(card, liked, if (liked) s.chosen.associate { it.key to DigSaved.SAVING } else emptyMap()))
        }
        val card = given ?: return
        val next = _state.value.card
        turn.launch {
            h.engine.finds[card.key]?.let { h.engine.judge(it, liked) }
            h.engine.show(next?.let { h.engine.finds[it.key] })
            h.goOn()
        }
        past = (past + PastAnswer(card.key, ExploreEngine.artistKey(card.song.artist), liked, now())).takeLast(REMEMBERED)
        save()
        if (liked) keep(card, places, h)
    }

    private fun keep(card: DigCard, places: List<DigPlace>, h: Hunt) {
        val before = keeping
        keeping = background.launch {
            before?.join()
            val copies = withContext(line) { h.engine.finds[card.key]?.copies.orEmpty().toMap() }
            for (chosen in places) {
                // a playlist that was new for the song before this one exists by now
                val place = made[chosen.key] ?: chosen
                val outcome = keeper.keep(card.song, copies, place)
                outcome.place?.let { new ->
                    made[chosen.key] = new
                    inPlaylists[new.key] = setOf(card.key)
                    fun List<DigPlace>.renewed() = map { if (it.key == chosen.key) new else it }
                    usualPlaces = usualPlaces.renewed()
                    _state.update { s -> s.copy(chosen = s.chosen.renewed(), places = s.places?.let { it + new }) }
                    save()
                }
                note(card, chosen.key, (made[chosen.key] ?: chosen).key, outcome.saved)
            }
        }
    }
    private val made = ConcurrentHashMap<String, DigPlace>()

    private fun note(card: DigCard, asked: String, place: String, saved: DigSaved) = _state.update { s ->
        s.copy(answers = s.answers.map { if (it.card.key == card.key) it.copy(saved = it.saved - asked + (place to saved)) else it })
    }

    override fun undo() {
        val h = hunt ?: return
        var taken: DigAnswer? = null
        _state.update { s ->
            val last = s.answers.lastOrNull() ?: return
            taken = last
            s.copy(card = last.card, ifLiked = null, ifDisliked = null, answers = s.answers.dropLast(1), end = null)
        }
        val answer = taken ?: return
        turn.launch {
            h.engine.takeBack()
            h.engine.show(h.engine.finds[answer.card.key])
            h.goOn()
        }
        past = past.dropLastWhile { it.song == answer.card.key }
        save()
        if (!answer.liked) return
        val before = keeping
        val now = _state.value
        keeping = background.launch {
            before?.join()
            // it may have been chosen away since
            val all = (now.places.orEmpty() + now.chosen + made.values).associateBy { it.key }
            answer.saved.keys.mapNotNull { made[it] ?: all[it] }.forEach { keeper.drop(answer.card.song, it) }
        }
    }

    // the highest count that came by for each song; one page brings those of its neighbours too
    private val countsSeen = ConcurrentHashMap<String, Pair<Song, Long>>()
    private fun seenAs(song: Song) = ExploreEngine.artistKey(song.artist) + "|" + Versions.tune(song.title)

    private class Counted(val plays: Long?, val seconds: Int, val answered: Boolean, val guessed: Boolean = false) {
        fun on(find: DigEngine.Find) {
            find.plays = plays
            find.guessed = guessed
            if (find.seconds <= 0) find.seconds = seconds
            find.counted = true
        }
    }

    // what is known without asking anybody
    private fun countOf(song: Song): Counted? {
        val source = sources.of(song.id)
        val seen = countsSeen[seenAs(song)]
        source?.reach(song.id)?.let { if (it > (seen?.second ?: 0)) return Counted(it, 0, true, guessed = it != source.plays(song.id)) }
        return seen?.let { (found, plays) -> Counted(plays, found.durationSec, true) }
    }

    // [asking] may look the song up on youtube music, which only the first song is worth
    private suspend fun count(find: DigEngine.Find, asking: Boolean = false): Counted {
        val song = find.song
        countOf(song)?.let { return it }
        val catalogue = catalogue()
        val there = catalogue?.let { onCatalogue(find, it, asking) } ?: return countUploads(song)
        val (found, plays) = playsOf(there, catalogue) ?: return Counted(null, there.durationSec, false)
        return Counted(maxOf(plays, countsSeen[seenAs(song)]?.second ?: 0).takeIf { it > 0 }, found.durationSec, true)
    }

    // for a song of a source that gives no counts
    private suspend fun countUploads(song: Song): Counted {
        val uploads = uploads() ?: return Counted(null, 0, true)
        val found = quietly(ANSWER_MS) { uploads.named("${ExploreEngine.leadOf(song.artist)} ${Versions.tune(song.title)}") } ?: return Counted(null, 0, false)
        return Counted(found.filter { (each, _) -> Versions.isSame(song, each) && (artistsMatch(song.artist, each.artist) || Versions.names(each, song)) }.maxOfOrNull { it.second }?.takeIf { it > 0 }, 0, true, guessed = true)
    }

    private fun uploads() = sources.all().firstOrNull { it.type == ServerType.SOUNDCLOUD }

    // the catalogue's own song with its count, 0 where it doesn't say; null without an answer
    private suspend fun playsOf(there: Song, catalogue: EverySource.Source): Pair<Song, Long>? {
        catalogue.plays(there.id)?.let { return there to it }
        val album = there.albumId.substringAfter(MERGE_NAMESPACE_SEP)
        val artist = there.artistId.substringAfter(MERGE_NAMESPACE_SEP)
        if (album.isEmpty() && artist.isEmpty()) return there to 0
        val songs = quietly(COUNT_MS) { if (album.isNotEmpty()) index.album(album) else index.artist(artist).songs } ?: return null
        // an album doesn't repeat its artist on every row
        val named = songs.map { (each, plays) -> (if (each.artist.isBlank()) each.copy(artist = there.artist) else each) to plays }.onEach(::remember)
        return named.firstOrNull { there.id.endsWith(it.first.id) } ?: named.firstOrNull { recordingTitlesMatch(there, it.first) } ?: (there to 0)
    }

    private class Compared(val best: Pair<Song, Long>?, val guessed: Boolean, val answered: Boolean) {
        // the artist's own better known version tells how known the song is, and somebody else's that this is a cover or a copy
        fun on(find: DigEngine.Find) {
            find.compared = true
            val (song, plays) = best ?: return
            if (Versions.names(find.song, song)) find.borrowed = true
            if (plays <= (find.plays ?: 0) * OUTSHONE) return
            if (artistsMatch(find.song.artist, song.artist)) { find.plays = plays; find.guessed = guessed } else find.borrowed = true
        }
    }

    // looks for the version of a song that everybody knows
    private suspend fun compare(find: DigEngine.Find): Compared {
        val song = find.song
        val catalogue = catalogue()
        val there = catalogue?.let { onCatalogue(find, it, asking = false) }
        val uploads = uploads()
        val asked = listOf(there?.let { background.async { performances(song, it, catalogue) } }, uploads?.let { background.async { namesakes(song, it, byTitle = there == null && song.album.isNotBlank()) } })
        val (performed, uploaded) = asked.map { it?.await() }
        val found = performed.orEmpty() + uploaded.orEmpty()
        val best = found.firstOrNull { Versions.names(song, it.first) } ?: found.maxByOrNull { it.second }
        return Compared(best, guessed = best != null && best !in performed.orEmpty(), answered = there == null && uploads == null || performed != null || uploaded != null)
    }

    // youtube music lists other versions of its songs, but only those on video with their count
    private suspend fun performances(song: Song, there: Song, catalogue: EverySource.Source): List<Pair<Song, Long>>? {
        val listed = (quietly(ANSWER_MS) { index.versions(there.id.substringAfter(MERGE_NAMESPACE_SEP)) } ?: return null).filter { Versions.isSame(song, it.first) }
        // the original comes first, though not always on an album that says how often it was played
        for ((original, _) in listed.filter { it.second <= 0 && !Versions.isMarked(it.first) }.take(ORIGINALS)) {
            val counted = playsOf(original, catalogue) ?: break
            if (counted.second > 0) return listed + counted
        }
        return listed
    }

    // what soundcloud has under the same title, which says enough for a release youtube music wasn't asked about
    private suspend fun namesakes(song: Song, uploads: EverySource.Source, byTitle: Boolean): List<Pair<Song, Long>>? {
        val title = Versions.tune(song.title).ifEmpty { return emptyList() }
        return quietly(ANSWER_MS) { uploads.named(title) }?.filter { !song.id.endsWith(it.first.id) && Versions.isSame(song, it.first) && Versions.isSure(song, it.first, byTitle) }
    }

    private fun catalogue() = sources.all().firstOrNull { it.type == ServerType.YOUTUBE_MUSIC }

    private suspend fun onCatalogue(find: DigEngine.Find, catalogue: EverySource.Source, asking: Boolean): Song? =
        if (sources.of(find.song.id)?.key == catalogue.key) find.song else find.copies[catalogue.key] ?: if (asking) twin(find, catalogue) else null

    private suspend fun twin(find: DigEngine.Find, source: EverySource.Source): Song? =
        quietly(ANSWER_MS) { source.copyOf(find.song) }?.also { find.copies.putIfAbsent(source.key, it) }

    private fun remember(found: Pair<Song, Long>) {
        // a take of its own says nothing about the song
        if (found.second <= 0 || Versions.isMarked(found.first)) return
        if (countsSeen.size > COUNTS_KEPT) countsSeen.clear()
        // of two copies the one everybody plays says how known a song is
        countsSeen.merge(seenAs(found.first), found) { a, b -> if (a.second >= b.second) a else b }
    }

    private suspend fun listen(find: DigEngine.Find): SoundTraits? = if (!ear.open(_state.value.dials.asksSound)) null else
        quietly(HEAR_MS) { ear.hear(if (find.seconds == find.song.durationSec) find.song else find.song.copy(durationSec = find.seconds)) }

    private inner class Hunt(val engine: DigEngine) {
        val kick = Channel<Unit>(Channel.CONFLATED)
        var job: Job? = null
        private var since = now()
        // asked for the song to show, and then for the one after it, so dials that fit nothing don't go on asking for ever
        private val spent = IntArray(5)
        // times the asking went on because it had brought nothing to show
        private var legs = 0
        // artists whose page was read
        private val dived = HashSet<String>()
        // songs in a row whose count nobody gave
        private var refused = 0
        private var uncompared = 0
        private var radios = 0
        private var dives = 0
        private var counts = 0
        private var compares = 0
        private var sounds = 0
        private var answered = 0
        private val busy = HashSet<String>()
        // failed answers in a row, by source
        private val silent = HashMap<String, Int>()

        fun goOn() {
            since = now()
            legs = 0
            spent.fill(0)
            kick.trySend(Unit)
        }

        suspend fun run() = coroutineScope {
            val asked = withContext(Dispatchers.IO) { this@Dig.radios.asked() }
            while (true) {
                val idle = withContext(line) { deal(this@coroutineScope, asked) }
                withContext(line) { show(idle) }
                // an empty table is looked at again soon, a full one when something changes
                if (idle || _state.value.let { it.card != null && it.ifLiked != null && it.ifDisliked != null }) kick.receive()
                else withTimeoutOrNull(LOOK_MS) { kick.receive() }
            }
        }

        // hands out what is worth asking next; true when nothing is left to wait for
        private fun deal(scope: CoroutineScope, asked: List<EverySource.Source>): Boolean {
            val sounding = ear.open(engine.dials.asksSound)
            engine.deaf = !sounding
            engine.countless = refused >= REFUSED || catalogue() == null && uploads() == null
            val plan = engine.plan()
            val roots = engine.roots + engine.judged.filter { it.liked }.map { it.find }.reversed()
            for (root in roots) for (source in asked) {
                if (radios >= RADIOS_WIDE) break
                if (!isSpeaking(source) || !worthAsking(root, source) || !engine.ask(root, source.key)) continue
                radio(scope, root, source)
            }
            // a shown song is looked around before its answer, so either way there is something next
            val wanted = plan.radios.take(plan.must) + if (plan.enough) emptyList() else plan.radios.drop(plan.must)
            for (find in wanted) {
                if (radios >= RADIOS || spent[0] >= RADIOS_MOST) break
                val source = sources.of(find.song.id)?.takeIf(::isSpeaking) ?: continue
                if (!engine.ask(find, source.key)) continue
                spent[0]++
                radio(scope, find, source)
            }
            // the way to what few people play is through the artists, whose pages say how many listen
            val catalogue = catalogue()
            if ((engine.dials.popularity ?: 100) <= NICHE && refused < REFUSED && catalogue != null) for (find in roots.take(1) + listOfNotNull(engine.shown) + roots.drop(1) + if (plan.enough) emptyList() else plan.radios) {
                if (dives >= DIVES || spent[3] >= DIVES_MOST) break
                if (find !in roots && (if (sources.of(find.song.id)?.key == catalogue.key) find.song else find.copies[catalogue.key])?.artistId.isNullOrBlank()) continue
                if (!engine.ask(find, "artist")) continue
                dives++
                spent[3]++
                dive(scope, find)
            }
            // asked for one at a time as far as the dial doesn't need them
            for (find in if (engine.dials.popularity != null) plan.counts.take(if (plan.enough) SHOWN else COUNTED) else listOfNotNull(engine.shown).filter { !it.counted }) {
                // a service that keeps refusing is left alone, and the rest goes by what is known
                if (refused >= REFUSED) { find.counted = true; continue }
                if (counts >= COUNTS || spent[1] >= COUNTS_MOST) break
                if (!busy.add("n" + find.key)) continue
                counts++
                spent[1]++
                var counted: Counted? = null
                work(scope, { counted = count(find) }) {
                    counts--
                    // one that comes after the comparison knows less
                    counted?.let { if (!find.compared) it.on(find); refused = if (it.answered) 0 else refused + 1 }
                }
            }
            for (find in plan.versions.take(if (plan.enough) 1 else SHOWN * 2)) {
                if (uncompared >= REFUSED) { find.compared = true; continue }
                if (compares >= VERSIONS || spent[4] >= VERSIONS_MOST) break
                if (!busy.add("v" + find.key)) continue
                compares++
                spent[4]++
                var compared: Compared? = null
                work(scope, { compared = compare(find) }) {
                    compares--
                    compared?.let { it.on(find); uncompared = if (it.answered) 0 else uncompared + 1 }
                }
            }
            if (sounding) for (find in plan.sounds.filter { it === engine.shown || engine.dials.popularity == null || it.counted }.take(if (engine.dials.asksSound) HEARD else SHOWN)) {
                if (sounds >= SOUNDS || spent[2] >= SOUNDS_MOST) break
                if (!busy.add("s" + find.key)) continue
                sounds++
                spent[2]++
                var sound: SoundTraits? = null
                work(scope, { sound = listen(find) }) {
                    sounds--
                    find.sound = sound
                    find.heard = true
                }
            }
            return radios + dives + counts + compares + sounds == 0
        }

        // one that keeps refusing isn't pressed any further
        private fun isSpeaking(source: EverySource.Source) = (silent[source.key] ?: 0) < REFUSED

        // a server says little about a song it doesn't have
        private fun worthAsking(find: DigEngine.Find, source: EverySource.Source) = source.isCatalogue || sources.of(find.song.id)?.key == source.key || find.copies.containsKey(source.key)

        private fun radio(scope: CoroutineScope, find: DigEngine.Find, source: EverySource.Source) {
            radios++
            var songs: List<Song>? = null
            var asked = false
            work(scope, {
                val own = (if (this@Dig.radios.isFrom(find.song, source)) find.song else find.copies[source.key] ?: twin(find, source))?.takeIf { this@Dig.radios.speaksFor(it, source) }
                asked = own != null
                songs = if (own == null) emptyList() else quietly(ANSWER_MS) { this@Dig.radios.after(own, source) }
            }) {
                radios--
                if (asked && songs != null) answered++
                if (asked) silent[source.key] = if (songs != null) 0 else (silent[source.key] ?: 0) + 1
                engine.hear(find, songs.orEmpty(), source.key, Explore.trust(source.type))
                engine.finds.values.forEach { if (!it.counted) countOf(it.song)?.on(it) }
            }
        }

        // the songs of the least known artists that listeners of this one play as well
        private fun dive(scope: CoroutineScope, find: DigEngine.Find) {
            val catalogue = catalogue()
            // looking a song up is a search, and those are few
            val asking = find in engine.origins || engine.judged.any { it.liked && it.find === find }
            var songs = emptyList<Pair<Song, Long>>()
            var answer = true
            work(scope, {
                val id = catalogue?.let { onCatalogue(find, it, asking) }?.artistId.orEmpty().substringAfter(MERGE_NAMESPACE_SEP)
                val page = if (id.isEmpty()) null else quietly(ANSWER_MS) { index.artist(id) }.also { answer = it != null }
                val few = DigScale.playsAt(engine.dials.popularity ?: NICHE)
                val near = page?.related.orEmpty().filter { ExploreEngine.artistKey(it.name) != engine.home && synchronized(dived) { it.id !in dived } }
                // of those that are small enough the first ones are the most alike
                val next = near.filter { it.audience <= few * REACH }.ifEmpty { near.sortedBy { it.audience } }.take(DIVE_TO)
                songs = next.map { artist -> background.async { quietly(ANSWER_MS) { synchronized(dived) { dived += artist.id }; index.artist(artist.id) }?.songs.orEmpty() } }.awaitAll()
                    .let { lists -> (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } } }
                    .map { (song, plays) -> repository.filed(catalogue!!.known(song), catalogue.backend) to plays }
            }) {
                dives--
                if (!answer) refused++
                if (catalogue == null || songs.isEmpty()) return@work
                songs.forEach(::remember)
                engine.hear(find, songs.map { it.first }, catalogue.key, Explore.trust(catalogue.type), top = DIVED_FROM)
                songs.forEach { (song, plays) -> engine.finds[ExploreEngine.trackKey(song)]?.let { if (!it.counted && plays > 0) { it.plays = plays; it.counted = true } } }
                answered++
            }
        }

        private fun work(scope: CoroutineScope, ask: suspend () -> Unit, done: () -> Unit) {
            scope.launch(Dispatchers.IO) {
                ask()
                withContext(line) { done() }
                kick.trySend(Unit)
            }
        }

        private fun show(idle: Boolean) {
            if (hunt !== this) return
            val before = _state.value
            // an answer that was just given is on its way here
            if (before.answers.size != engine.judged.size || before.card?.key != engine.shown?.key) return
            var card = engine.shown
            if (card == null) {
                val waited = now() - since
                val all = engine.best(NEXT)
                val top = all.firstOrNull()?.score ?: 0.0
                // with everything in sight measured, more waiting rarely brings a better one
                val late = idle || waited > PATIENCE_MS || waited > SETTLED_MS && all.all { engine.ready(it.find) }
                // one that was measured goes before one that only might fit
                card = (all.firstOrNull { engine.ready(it.find) && it.score >= DigEngine.GOOD && it.score >= top * 0.8 } ?:
                    (if (late) all.firstOrNull { engine.ready(it.find) && it.score >= DigEngine.FAIR && it.score >= top / 3 } else null) ?:
                    if (idle && legs >= LEGS || waited > PATIENCE_MS * 2) engine.best(ALL).firstOrNull { it.score >= DigEngine.FAIR && engine.isSure(it.find) } else null)?.find
                engine.show(card)
                if (card != null) { legs = 0; spent.fill(0); kick.trySend(Unit) }
            }
            fun next(liked: Boolean) = if (card == null) null else engine.after(liked, NEXT).let { all ->
                all.firstOrNull { engine.ready(it.find) && it.score >= DigEngine.FAIR && it.score >= all.first().score / 2 }?.find
            }
            val yes = next(true)
            val no = next(false)
            // goes on for as long as it takes to have something, but only a little for what comes after it
            val further = idle && (yes == null || no == null) && legs < if (card == null) LEGS else 1
            if (further) { legs++; spent.fill(0); kick.trySend(Unit) }
            val end = if (card != null || !idle || further) null else if (answered == 0) DigEnd.NO_ANSWER else DigEnd.NOTHING_LEFT
            _state.update { s ->
                if (hunt !== this || s.answers.size != before.answers.size || s.card?.key != before.card?.key) s.also { if (before.card == null) engine.show(null) }
                else s.copy(card = card?.let(::of), ifLiked = yes?.let(::of), ifDisliked = no?.let(::of), seen = engine.finds.size - engine.origins.size, end = end, deaf = engine.deaf && engine.dials.asksSound)
            }
        }

        private fun of(find: DigEngine.Find): DigCard {
            val (near, steps) = engine.cameFrom(find)
            return DigCard(find.key, find.song, engine.traits(find), sourceOf(find.song), near, steps)
        }
    }

    private suspend fun <T : Any> quietly(ms: Long, block: suspend () -> T?): T? = background.within(ms, block)

    private companion object {
        const val ANSWER_MS = 9_000L
        const val COUNT_MS = 8_000L
        const val HEAR_MS = 25_000L
        const val LIBRARY_MS = 30_000L
        const val PATIENCE_MS = 9_000L
        const val SETTLED_MS = 3_000L
        const val LOOK_MS = 1_000L
        const val RADIOS = 3
        const val RADIOS_WIDE = 6
        const val DIVES = 1
        const val DIVES_MOST = 2
        const val DIVE_TO = 2
        const val DIVED_FROM = 8
        // below this the dial asks for what few people know
        const val NICHE = 60
        const val REACH = 3
        const val COUNTS = 3
        const val SOUNDS = 3
        const val RADIOS_MOST = 6
        const val COUNTS_MOST = 12
        const val COUNTS_KEPT = 5_000
        const val LEGS = 4
        const val ORIGINALS = 3
        const val VERSIONS = 3
        const val VERSIONS_MOST = 12
        // so many times the plays make another version the one people know
        const val OUTSHONE = 3
        const val SOUNDS_MOST = 12
        const val REFUSED = 4
        const val COUNTED = 8
        const val HEARD = 6
        const val SHOWN = 3
        const val NEXT = 6
        const val ALL = 160
        const val FOUND = 12
        const val SUGGESTED = 24
        const val REMEMBERED = 2_000
        const val LIKED = "liked"
        const val ALBUM = "album"
        const val ARTIST = "artist"
        const val ROOTS = 12
        const val MEASURED = 4
    }
}
