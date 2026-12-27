package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.ExploreGroup
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.ServerType
import com.aurora.music.data.isImportedSongId
import com.aurora.music.data.persistBackupFileAtomically
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.foryou.MixBuilder
import com.aurora.music.foryou.MixClock
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/** What is on the page and what the listener chose for it. */
data class ExploreState(
    val page: ExplorePage? = null,
    val building: Boolean = false,
    val failed: Boolean = false,
    val reach: Reach = Reach.FURTHER,
    val dismissed: Set<String> = emptySet(),
    val off: Set<String> = emptySet(),
    val shelves: Map<String, SourceShelves> = emptyMap(),
    val groups: List<ExploreGroup> = emptyList(),
    /** Goes up when the library or its accounts change; whoever shows the page opens it again then. */
    val era: Int = 0,
) {
    /** The page without what was dismissed since it was built. */
    val shown: ExplorePage? by lazy {
        if (dismissed.isEmpty()) page else page?.let { p ->
            fun gone(song: Song) = Explore.songMark(song) in dismissed || Explore.ARTIST_MARK + ExploreEngine.artistKey(song.artist) in dismissed
            p.copy(map = p.map.filter { Explore.artistMark(it) !in dismissed }, listens = p.listens.filterNot { gone(it.song) },
                releases = p.releases.filter { Explore.ARTIST_MARK + ExploreEngine.artistKey(it.artist) !in dismissed })
        }
    }
}

/** What the page asks of [Explore]. */
interface ExploreModel {
    val state: StateFlow<ExploreState>

    /** The page was opened: shows what is kept, and builds today's when that is older. */
    fun open()

    /** Builds the page again with other artists behind the ones you play most. */
    fun refresh()
    fun setReach(reach: Reach)

    /** Leaves an artist or a song out of the page from now on; the key comes from [Explore.artistMark] or [Explore.songMark]. */
    fun dismiss(mark: String)
    fun bringBack(mark: String)

    /** Which sources Explore asks. The last one stays on. */
    fun setSource(key: String, on: Boolean)

    /** Reads what a source puts forward itself; asked for once its shelves come into view. */
    fun browse(key: String, again: Boolean = false)

    /** One of the moods and genres a source files its playlists under. */
    suspend fun category(params: String): HomeData

    /** A genre on every source: what of it is on your page already, then each catalogue's playlists and albums. */
    suspend fun genre(name: String): GenrePage
}

/**
 * The page that starts from what you play and asks every source, whatever the library merges, who and what is next to it.
 * One page a day is kept on this device. A page that is being built fills in as the sources answer; one that replaces
 * yesterday's comes in whole.
 */
class Explore(
    private val repository: MusicRepository,
    private val sources: EverySource,
    private val history: PlayHistoryStore,
    private val file: File?,
    private val skips: suspend (Long) -> Map<String, Int> = { emptyMap() },
    private val now: () -> Long = System::currentTimeMillis,
    private val offset: (Long) -> Long = { TimeZone.getDefault().getOffset(it).toLong() },
) : ExploreModel {
    private val gson = ServerLinks.gson
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val choicesFile = file?.let { File(it.parentFile, it.nameWithoutExtension + "-choices.json") }
    private val lock = Mutex()
    private val saving = Mutex()
    private var job: Job? = null
    @Volatile private var loaded = false
    @Volatile private var attempted: Pair<String, Long>? = null
    @Volatile private var stale = false
    private val _state = MutableStateFlow(ExploreState())
    override val state: StateFlow<ExploreState> = _state.asStateFlow()

    private fun clock() = now().let { MixClock(it, offset(it)) }
    // merging, another account or one more server make another page
    private fun account() = repository.libraryIdentity + "#" + sources.all().map { it.key }.sorted().joinToString(",").hashCode()

    override fun open() = start(round = null)

    override fun refresh() = start(round = (_state.value.page?.round ?: 0) + 1)

    @Synchronized private fun start(round: Int?) {
        if (job?.isActive == true) return
        job = scope.launch {
            try { show(round) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                AppLog.w("Explore", "failed: ${e.message}")
                publish { it.copy(building = false, failed = it.page == null) }
            }
        }
    }

    /** The library or its accounts changed. */
    fun recheck() {
        synchronized(this) { job?.cancel(); job = null; attempted = null }
        _state.update { it.copy(building = false, failed = false, shelves = emptyMap(), groups = emptyList(), era = it.era + 1) }
    }

    /** Many plays came in at once, so the next visit makes a new page. */
    @Synchronized fun invalidate() {
        stale = true
        recheck()
    }

    /** The plays are gone, and with them the page that was made from them. */
    fun clear() {
        recheck()
        _state.update { it.copy(page = null) }
        file?.delete()
        // a page that was just being written
        background.launch { lock.withLock { if (_state.value.page == null) file?.delete() } }
    }

    override fun setReach(reach: Reach) = choose { it.copy(reach = reach) }
    override fun dismiss(mark: String) = choose { it.copy(dismissed = it.dismissed + mark) }
    override fun bringBack(mark: String) = choose { it.copy(dismissed = it.dismissed - mark) }

    override fun setSource(key: String, on: Boolean) {
        val all = sources.all().map { it.key }
        val off = _state.value.off.let { if (on) it - key else it + key }
        if (all.none { it !in off }) return
        synchronized(this) { job?.cancel(); job = null }
        choose { it.copy(off = off, page = it.page?.let { p -> p.copy(sources = p.sources.map { s -> if (s.key == key) s.copy(on = on) else s }) }) }
        start(round = _state.value.page?.round ?: 0)
    }

    private fun choose(change: (ExploreState) -> ExploreState) {
        _state.update(change)
        background.launch { saving.withLock { saveChoices() } }
    }

    private class Choices(val reach: String? = null, val dismissed: List<String>? = null, val off: List<String>? = null)

    private fun saveChoices() {
        val target = choicesFile ?: return
        val s = _state.value
        runCatching {
            target.parentFile?.mkdirs()
            persistBackupFileAtomically(target, gson.toJson(Choices(s.reach.name, s.dismissed.toList(), s.off.toList())).toByteArray())
        }
    }

    private fun save(page: ExplorePage) {
        val target = file ?: return
        runCatching {
            target.parentFile?.mkdirs()
            persistBackupFileAtomically(target, gson.toJson(SavedPage.of(page)).toByteArray())
        }
    }

    private suspend fun load() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            val choices = runCatching { choicesFile?.takeIf { it.exists() }?.readText()?.let { gson.fromJson(it, Choices::class.java) } }.getOrNull()
            val page = runCatching { file?.takeIf { it.exists() }?.readText()?.let { gson.fromJson(it, SavedPage::class.java) }?.restore() }.getOrNull()
            _state.update { s ->
                s.copy(page = page, reach = Reach.entries.firstOrNull { it.name == choices?.reach } ?: s.reach,
                    dismissed = s.dismissed + choices?.dismissed.orEmpty(), off = s.off + choices?.off.orEmpty())
            }
        }
        loaded = true
    }

    // a build that was called off says nothing more, however far it was
    private suspend fun publish(also: () -> Unit = {}, change: (ExploreState) -> ExploreState) {
        val context = currentCoroutineContext()
        synchronized(this) {
            context.ensureActive()
            also()
            _state.update(change)
        }
    }

    private suspend fun show(round: Int?) = lock.withLock {
        load()
        val account = account()
        val clock = clock()
        val kept = _state.value.page?.takeIf { it.account == account }
        if (kept == null && _state.value.page != null) publish { it.copy(page = null) }
        if (!repository.canExplore) return@withLock
        if (round == null && kept != null && kept.day == clock.day && kept.pending.isEmpty() && !stale) return@withLock
        // a source that is down gets another go later, not on every look at the page
        val attempt = "$account|${clock.day}"
        if (round == null && kept != null && attempted?.let { (k, at) -> k == attempt && now() - at < RETRY_MS } == true) return@withLock
        publish({ attempted = attempt to now() }) { it.copy(building = true, failed = false) }
        // half a page is no better than a new one filling in
        val page = build(account, clock, round ?: 0, live = kept == null || kept.pending.isNotEmpty())
        // yesterday's page is better than an empty one of today
        if (page.isEmpty && kept != null && !kept.isEmpty) publish { it.copy(building = false) }
        else {
            publish({ stale = false }) { it.copy(page = page, building = false, failed = page.isEmpty && page.sources.none { s -> s.on && s.answered }) }
            if (!page.isEmpty) withContext(Dispatchers.IO) { save(page) }
        }
    }

    private suspend fun build(account: String, clock: MixClock, round: Int, live: Boolean): ExplorePage = coroutineScope {
        val started = System.currentTimeMillis()
        val dismissed = _state.value.dismissed
        val noArtists = dismissed.filter { it.startsWith(ARTIST_MARK) }.mapTo(HashSet()) { it.removePrefix(ARTIST_MARK) }
        val hidden: (Song) -> Boolean = { repository.isHidden(it) || songMark(it) in dismissed }
        val all = withContext(Dispatchers.IO) { sources.all() }
        val off = _state.value.off
        val on = all.filter { it.key !in off }.ifEmpty { all }
        val ask = Ask()
        var page = ExplorePage(account, clock.day, round, pending = ExplorePart.entries.toSet(),
            sources = all.map { ExploreSource(it.key, labelOf(it, all), it.type, on = it in on, inLibrary = it.inLibrary) })
        val publishing = Mutex()
        suspend fun put(done: ExplorePart? = null, change: (ExplorePage) -> ExplorePage) = publishing.withLock {
            page = change(page).let { p -> p.copy(pending = if (done == null) p.pending else p.pending - done) }
            if (live) publish { it.copy(page = page) }
        }

        val events = withContext(Dispatchers.IO) { history.snapshot() }
        val extraSkips = quietly(10_000) { skips(clock.now - SKIP_WINDOW) }.orEmpty()
        var taste = withContext(Dispatchers.Default) { ExploreEngine.Taste(events, clock, extraSkips) }
        if (taste.basis == ExploreBasis.NOTHING) {
            // a new listener: what they liked or already own says something too
            val liked = quietly(LIBRARY_MS) { repository.starredSongs() }.orEmpty().ifEmpty { quietly(LIBRARY_MS) { repository.librarySongs(LIBRARY_SAMPLE) }.orEmpty() }
            taste = withContext(Dispatchers.Default) { ExploreEngine.Taste(events, clock, extraSkips, liked) }
        }
        val anchors = taste.anchors(round, dismissed = noArtists)
        put { it.copy(basis = taste.basis, plays = taste.plays, map = ExploreEngine.home(anchors, taste = taste)) }

        // one account per service is enough to ask who is similar, servers answer for what they have
        val catalogues = on.filter { it.isCatalogue }.distinctBy { it.type }
        val servers = on.filter { !it.isCatalogue && it.type != ServerType.LOCAL }

        val albums = async {
            val open = ExploreEngine.openAlbums(taste, OPEN_ALBUMS).map { album ->
                async { ask.gate.withPermit { quietly(ANSWER_MS) { repository.detail("album", album.id) } }?.let { ExploreEngine.started(album, it.tracks, taste) } }
            }.awaitAll().filterNotNull().filterNot { ExploreEngine.artistKey(it.album.artist) in noArtists }.take(STARTED)
            put(ExplorePart.STARTED) { it.copy(started = open) }
        }
        val library = on.filter { it.isOwn }.map { source -> async { ask.of(source, LIBRARY_MS) { it.allAlbums() }.orEmpty() } }

        val pages = async {
            anchors.associate { a -> a.key to async { artistPage(a, catalogues, ask) } }.mapNotNull { (key, page) -> page.await()?.let { key to it } }.toMap().also { found ->
                val year = Instant.ofEpochMilli(clock.now + clock.offsetMs).atZone(ZoneOffset.UTC)
                val releases = ExploreEngine.releases(anchors, found, taste, year.year, year.monthValue)
                put(ExplorePart.RELEASES) { it.copy(releases = releases) }
            }
        }

        val echoes = anchors.flatMap { a ->
            catalogues.map { source -> async { echo(a, source, trust(source.type), ask) } } + servers.filter { s -> a.songs.any { sources.of(it.id)?.key == s.key } }
                .map { source -> async { echo(a, source, trust(source.type), ask) } }
        }
        // the map fills in as the sources answer, a few artists at a time
        val heardBack = ArrayList<Echo>()
        echoes.forEachIndexed { i, wait ->
            wait.await()?.let { heardBack += it }
            if (live && (i + 1) % catalogues.size.coerceAtLeast(3) == 0 && i < echoes.lastIndex) {
                val map = ExploreEngine.home(anchors, taste = taste) + ExploreEngine.neighbours(anchors, heardBack, taste, noArtists, hidden)
                put { it.copy(map = map) }
            }
        }
        val near = ExploreEngine.neighbours(anchors, heardBack, taste, noArtists, hidden)
        val known = pages.await()
        val home = ExploreEngine.home(anchors, known, taste, hidden)
        val genres = ExploreEngine.genres(anchors, known.values.flatMap { it.songs }, heardBack, GENRES)
        put(ExplorePart.MAP) { it.copy(map = home + near, genres = genres, listens = ExploreEngine.listens(home + near, dismissed)) }
        put(ExplorePart.LISTENS) { it }

        val shelves = library.awaitAll()
        // a device without music is no source
        val bare = on.filter { it.isOwn }.zip(shelves).filter { (source, albums) -> source.type == ServerType.LOCAL && !source.inLibrary && albums.isEmpty() }.mapTo(HashSet()) { it.first.key }
        val owned = shelves.flatten().filterNot { ExploreEngine.artistKey(it.artist) in noArtists }.map(repository::filed)
        put(ExplorePart.WAITING) { it.copy(waiting = ExploreEngine.waiting(owned, home + near, taste, clock.day * 31 + round, WAITING)) }

        val faces = async { near.sortedByDescending { it.strength }.take(FACES).map { artist -> async { artist.key to face(artist, ask) } }.awaitAll().toMap() }
        val steps = ArrayList<Pair<Song, List<Song>>>()
        val walks = trailStarts(anchors, near).map { (anchor, first) -> async { walk(anchor, first, near, taste, noArtists, hidden, ask) } }.awaitAll()
        val trails = walks.mapNotNull { (songs, heard) -> steps += heard; songs.takeIf { it.size >= TRAIL_MIN }?.let(::Trail) }
        val inside = (home + near).mapTo(HashSet()) { it.key }
        // whoever a trail stops at is on the map, so a line to someone past them has where to start
        val stops = ExploreEngine.outer(trails.flatMap { t -> t.songs.zipWithNext { a, b -> a to listOf(b) } }, inside, taste, noArtists, hidden)
        val outer = (stops + ExploreEngine.outer(steps, inside, taste, noArtists, hidden)).distinctBy { it.key }.take(OUTER)
        put(ExplorePart.TRAILS) { it.copy(trails = trails) }
        albums.await()
        val seen = faces.await()
        put { p ->
            val map = home + near.map { a -> a.copy(art = seen[a.key].orEmpty()) } + outer
            val silent = ask.silent
            p.copy(map = map, listens = ExploreEngine.listens(map, dismissed), sources = p.sources.filter { it.key !in bare }.map { it.copy(answered = it.key !in silent) }, pending = emptySet())
        }
        AppLog.d("Explore", "built ${page.map.size} artists, ${page.listens.size} songs, ${page.trails.size} trails, ${page.releases.size} releases, ${page.started.size} started, " +
            "${page.waiting.size} waiting from ${heardBack.size} answers of ${on.size} sources in ${System.currentTimeMillis() - started}ms")
        page
    }

    private fun labelOf(source: EverySource.Source, all: List<EverySource.Source>): String =
        if (all.count { it.type == source.type } > 1 && source.isOwn) "${source.label} · ${source.session.username}" else source.label

    private suspend fun echo(anchor: Anchor, source: EverySource.Source, trust: Double, ask: Ask): Echo? {
        val own = anchor.songs.firstOrNull { !isImportedSongId(it.id) && sources.of(it.id)?.key == source.key }
        val seed = own ?: ask.of(source, ANSWER_MS) { b ->
            // the same recording there starts that source's radio, or else another song of the artist
            val song = anchor.songs.first()
            val found = b.search("${anchor.name} ${song.title}").songs.take(15)
            val key = ExploreEngine.trackKey(song)
            found.firstOrNull { ExploreEngine.trackKey(it) == key } ?: found.firstOrNull { ExploreEngine.artistKey(it.artist) == anchor.key }
        } ?: return null
        val songs = ask.of(source, ANSWER_MS) { b -> b.radio(seed.id).take(RADIO).map { repository.filed(it, b) } } ?: return null
        return Echo(anchor.key, source.key, trust, songs)
    }

    // the first catalogue that has the artist, those that date their albums first
    private suspend fun artistPage(anchor: Anchor, catalogues: List<EverySource.Source>, ask: Ask): ExploreEngine.ArtistPage? {
        for (source in catalogues.filter { it.type != ServerType.SOUNDCLOUD }.sortedBy { PAGE_ORDER.indexOf(it.type) }) {
            val page = ask.of(source, ANSWER_MS) { b ->
                val artist = b.search(anchor.name).artists.take(8).firstOrNull { ExploreEngine.artistKey(it.name) == anchor.key } ?: return@of null
                b.detail("artist", artist.id)?.let { d ->
                    ExploreEngine.ArtistPage(artist.id, d.info.artUrl.ifBlank { artist.imageUrl }, d.tracks.take(20).map { repository.filed(it, b) }, d.albums.map(repository::filed))
                }
            }
            if (page != null) return page
        }
        return null
    }

    private suspend fun face(artist: MapArtist, ask: Ask): String {
        val source = artist.artistId.takeIf { it.isNotBlank() }?.let(sources::of) ?: return ""
        return ask.of(source, FACE_MS) { it.detail("artist", artist.artistId)?.info?.artUrl }.orEmpty()
    }

    // three artists you play that have someone next to them, each trail leaving through somebody else
    private fun trailStarts(anchors: List<Anchor>, near: List<MapArtist>): List<Pair<Anchor, MapArtist>> {
        val used = HashSet<String>()
        return anchors.filter { it.songs.any { s -> !isImportedSongId(s.id) } }.mapNotNull { a ->
            near.filter { it.near.firstOrNull() == a.key && it.key !in used }.ifEmpty { near.filter { a.key in it.near && it.key !in used } }
                .maxByOrNull { it.strength }?.let { used += it.key; a to it }
        }.take(TRAILS)
    }

    // the songs of the trail, and what played next to each of its later steps
    private suspend fun walk(anchor: Anchor, first: MapArtist, near: List<MapArtist>, taste: ExploreEngine.Taste, dismissed: Set<String>, hidden: (Song) -> Boolean, ask: Ask): Pair<List<Song>, List<Pair<Song, List<Song>>>> {
        val heard = ArrayList<Pair<Song, List<Song>>>()
        val start = anchor.songs.firstOrNull { !isImportedSongId(it.id) }?.let { s -> quietly(ANSWER_MS) { repository.songFor(s.id) } }
        val songs = ArrayList(listOfNotNull(start))
        var step: Song = first.songs.firstOrNull() ?: return songs to heard
        val inside = near.mapTo(HashSet()) { it.key }
        val walked = hashSetOf(anchor.key)
        while (true) {
            songs += step
            walked += ExploreEngine.artistKey(step.artist)
            if (songs.size >= TRAIL) break
            val source = sources.of(step.id) ?: break
            val from = step
            val next = ask.of(source, ANSWER_MS) { b -> b.radio(from.id).take(RADIO).map { repository.filed(it, b) } } ?: break
            heard += step to next
            step = ExploreEngine.nextStep(next, walked, inside, taste, dismissed, hidden) ?: break
        }
        return songs to heard
    }

    /** The questions of one build: so many at a time, and who never answered any. */
    private inner class Ask {
        val gate = Semaphore(AT_ONCE)
        private val asked = ConcurrentHashMap.newKeySet<String>()
        private val answered = ConcurrentHashMap.newKeySet<String>()
        val silent: Set<String> get() = asked - answered

        suspend fun <T : Any> of(source: EverySource.Source, ms: Long, block: suspend (MediaBackend) -> T?): T? = gate.withPermit {
            asked += source.key
            // having nothing to say is an answer too
            quietly(ms) { block(source.backend).also { answered += source.key } }
        }
    }

    override fun browse(key: String, again: Boolean) {
        val known = _state.value.shelves[key]
        if (known != null && (known.loading || !again)) return
        _state.update { it.copy(shelves = it.shelves + (key to SourceShelves(loading = true))) }
        background.launch {
            val source = sources.all().firstOrNull { it.key == key }
            var groups = emptyList<ExploreGroup>()
            val sections = source?.let { from ->
                quietly(BROWSE_MS) {
                    val home = if (from.backend.supportsExplore) from.backend.explore().let { groups = it.groups; HomeData(sections = it.sections) } else from.backend.home()
                    // what was played there last is no news
                    repository.filed(home, from.backend).sections.filterNot { it.id.substringAfter(MERGE_NAMESPACE_SEP) in PERSONAL }.take(SHELVES)
                }
            }
            _state.update { s ->
                s.copy(shelves = s.shelves + (key to SourceShelves(sections.orEmpty(), failed = sections.isNullOrEmpty())), groups = groups.ifEmpty { s.groups })
            }
        }
    }

    override suspend fun category(params: String): HomeData {
        val source = withContext(Dispatchers.IO) { sources.all() }.firstOrNull { it.backend.supportsExplore } ?: return HomeData()
        return withContext(Dispatchers.Default) { repository.filed(source.backend.exploreCategory(params), source.backend) }
    }

    override suspend fun genre(name: String): GenrePage = coroutineScope {
        val s = _state.value
        val wanted = MixBuilder.styles(name).keys
        val yours = s.page?.map.orEmpty().sortedBy { it.ring }.flatMap { it.songs }.filter { MixBuilder.styles(it.genre).keys.any(wanted::contains) }
            .filterNot(repository::isHidden).distinctBy(ExploreEngine::trackKey).take(GENRE_SONGS)
        val on = withContext(Dispatchers.IO) { sources.all() }.filter { it.key !in s.off && it.isCatalogue }.distinctBy { it.type }
        val answers = on.map { source ->
            async {
                quietly(ANSWER_MS) { source.backend.search(name) }?.let { found ->
                    val items = found.playlists.take(12).map(HomeFeedItem::Collection) + found.albums.take(8).map { HomeFeedItem.Record(repository.filed(it)) }
                    HomeFeedSection("genre-${source.key}", source.label, items = items)
                }
            }
        }.awaitAll()
        if (yours.isEmpty() && answers.all { it == null }) throw java.io.IOException("No source answered")
        GenrePage(yours, answers.filterNotNull().filter { it.items.isNotEmpty() })
    }

    // some sources block instead of suspending, so the wait is bounded rather than the work itself
    private suspend fun <T : Any> quietly(ms: Long, block: suspend () -> T?): T? {
        val work = background.async { block() }
        return try { withTimeoutOrNull(ms) { work.await() } }
        catch (_: CancellationException) {
            // a time limit of the source itself ends its answer, not this
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) { null } finally { if (!work.isCompleted) work.cancel() }
    }

    companion object {
        const val ARTIST_MARK = "artist:"

        // a server without recommendations of its own answers with whatever it has
        internal fun trust(type: ServerType) = when (type) {
            ServerType.YOUTUBE_MUSIC, ServerType.SPOTIFY, ServerType.APPLE_MUSIC -> 1.0
            ServerType.SOUNDCLOUD -> 0.6
            else -> 0.25
        }

        fun artistMark(artist: MapArtist) = ARTIST_MARK + artist.key
        fun songMark(song: Song) = ExploreEngine.SONG_MARK + ExploreEngine.trackKey(song)
        private const val AT_ONCE = 6
        private const val BROWSE_MS = 20_000L
        private const val SHELVES = 8
        private const val GENRE_SONGS = 16
        private val PERSONAL = setOf("history", "stream", "am-played", "am-added")
        private const val ANSWER_MS = 9_000L
        private const val FACE_MS = 6_000L
        private const val LIBRARY_MS = 60_000L
        private const val LIBRARY_SAMPLE = 500
        private const val RETRY_MS = 15 * 60_000L
        private const val SKIP_WINDOW = 90 * MixClock.DAY
        private const val RADIO = 40
        private const val OPEN_ALBUMS = 16
        private const val STARTED = 8
        private const val WAITING = 14
        private const val GENRES = 14
        private const val FACES = 18
        private const val TRAILS = 3
        private const val TRAIL = 7
        private const val TRAIL_MIN = 4
        private const val OUTER = 18
        private val PAGE_ORDER = listOf(ServerType.SPOTIFY, ServerType.APPLE_MUSIC, ServerType.YOUTUBE_MUSIC)
    }
}
