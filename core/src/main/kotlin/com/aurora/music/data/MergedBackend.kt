package com.aurora.music.data

import com.aurora.music.data.merged.FeatureBorrower
import com.aurora.music.data.merged.MergeMatcher
import com.aurora.music.data.merged.SourceRouter
import com.aurora.music.data.merged.SourceRouter.Companion.SEP
import com.aurora.music.data.merged.SourceRouter.Companion.COPY_TIMEOUT_MS
import com.aurora.music.data.merged.SourceRouter.Companion.SOURCE_TIMEOUT_MS
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

// composite backend merging several live backends ids namespaced per source so calls route back
class MergedBackend(
    val sources: List<MediaBackend>,
    override val session: Session,
    private val priority: () -> List<String> = { DEFAULT_SOURCE_PRIORITY },
    // the downloads that could be this song, so a play doesn't walk all of them
    private val downloads: (Song) -> List<Song> = { emptyList() },
    private val catalogueMatch: () -> CatalogueMatchPrefs = { CatalogueMatchPrefs() },
    // a library view over some of the sources; it offers no further views or catalogue feeds
    private val nested: Boolean = false,
    // a source found down in one view stays skipped in the others; keyed by namespace because view indices differ
    private val downUntil: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
    // every account signed in here, also those left out of the merge
    private val accounts: List<Session> = emptyList(),
) : MediaBackend {

    private val router = SourceRouter(sources, session, nested, downUntil)
    private val matcher = MergeMatcher(router, priority, downloads, catalogueMatch)
    private val features = FeatureBorrower(router)

    private fun Song.wrap(i: Int) = router.wrap(this, i)
    private fun Album.wrap(i: Int) = router.wrap(this, i)
    private fun Artist.wrap(i: Int) = router.wrap(this, i)
    private fun Playlist.wrap(i: Int) = router.wrap(this, i)
    private fun HomeData.wrapHome(i: Int) = router.wrapHome(this, i)

    private fun readsDevice(source: MediaBackend) = source.session.type == ServerType.LOCAL && (source as? LocalBackend)?.readsDevice != false
    // a library of its own beyond aurora's playlists: the device's files or a server; without one the library is every source
    private val ownLibrary = sources.any { !router.isCatalogue(it) && (it as? LocalBackend)?.readsDevice != false }
    private val libraryLabel = if (sources.any(::readsDevice)) LOCAL_AND_SERVERS else "Library"

    override val homeFeeds: List<HomeFeedChoice> get() = router.choices(::HomeFeedChoice, "library", "Library", "discovery")
    // with no library of its own there is nothing to search beyond the catalogues
    override val searchSources: List<SearchSourceChoice> get() = router.choices(::SearchSourceChoice, "library", libraryLabel, "discovery")
        .let { all -> if (ownLibrary) all else all.filter { it.id != "library" }.takeIf { it.size > 1 || it.singleOrNull()?.id == "soundcloud" }.orEmpty() }
    override val libraryViews: List<LibraryViewChoice> = router.choices(::LibraryViewChoice, "library", libraryLabel, "youtube").let { groups ->
        if (groups.isEmpty()) emptyList()
        else listOf(allLibraryView) + groups.filter { ownLibrary || it.id != "library" }
    }

    // home is every source together; with the device's files merged it can also show only the device and servers
    override val localHome: HomeFeedChoice? get() = if (nested || sources.none(::readsDevice) || sources.none(router::isCatalogue)) null
        else HomeFeedChoice(LOCAL_HOME_FEED, if (sources.any { !router.isCatalogue(it) && it.session.type != ServerType.LOCAL }) LOCAL_AND_SERVERS else "On This Device")

    /** The files on this device, by the ids they have here: the part that needs no connection. */
    val onDevice: MergedBackend? by lazy {
        sources.filter(::readsDevice).takeIf { it.isNotEmpty() }
            ?.let { MergedBackend(it, session, priority, downloads, catalogueMatch, nested = true, downUntil = downUntil) }
    }
    fun holds(id: String): Boolean = router.unwrap(id) != null

    val sourceViews: List<String> get() = router.namespaces

    private val views = HashMap<String, MediaBackend>()

    // views reuse the same namespaced ids, so anything they hand out still routes through this backend
    override fun libraryView(view: String): MediaBackend {
        if (nested || view == ALL_LIBRARY_VIEW) return this
        return synchronized(views) {
            views.getOrPut(view) {
                val picked = when (view) {
                    "library" -> if (ownLibrary) sources.filterNot(router::isCatalogue) else emptyList()
                    LOCAL_HOME_FEED -> sources.filterNot(router::isCatalogue)
                    in router.namespaces -> listOf(sources[router.namespaces.indexOf(view)])
                    else -> listOfNotNull(sources.getOrNull(router.catalogueFor(view)))
                }
                if (picked.isEmpty()) this else MergedBackend(picked, session, priority, downloads, catalogueMatch, nested = true, downUntil = downUntil)
            }
        }
    }

    override suspend fun home(feed: String): HomeData {
        if (feed == LOCAL_HOME_FEED) return homeOf(ownOnly = true)
        val index = router.catalogueFor(feed)
        return if (index >= 0) sources[index].home().wrapHome(index) else home()
    }

    override suspend fun homePage(feed: String, continuation: String): HomeData {
        val index = router.catalogueFor(feed)
        return if (index >= 0) sources[index].homePage(continuation).wrapHome(index) else HomeData()
    }

    override suspend fun playbackCandidates(song: Song): List<Song> = matcher.playbackCandidates(song)
    override suspend fun sourceCopies(song: Song, playing: Song): List<SourceCopy> = matcher.copies(song, playing)
    override val linksSongs: Boolean get() = sources.any { it.linksSongs }
    override suspend fun songLink(song: Song): String? = router.unwrap(song.id)?.let { (i, id) -> sources[i].songLink(song.copy(id = id)) }
    override suspend fun songLinks(song: Song): List<SongLink> = coroutineScope {
        matcher.copies(song) { it.linksSongs }.map { copy ->
            async { attempt(null) { songLink(copy.song) }?.let { SongLink(copy.label, sourceType(copy.song), it) } }
        }.awaitAll().filterNotNull().distinctBy { it.url }
    }
    // a playlist belongs to one source; an album may be on every one that links
    override fun linksCollection(kind: String, id: String): Boolean =
        if (kind == "album") linksSongs else router.unwrap(id)?.let { (i, own) -> sources[i].linksCollection(kind, own) } == true
    override suspend fun collectionLink(kind: String, id: String): String? = router.unwrap(id)?.let { (i, own) -> sources[i].collectionLink(kind, own) }
    override suspend fun collectionLinks(kind: String, id: String): List<SongLink> {
        val (owner, own) = router.unwrap(id) ?: return emptyList()
        val labels = sourceLabels(sources)
        if (kind != "album") return listOfNotNull(sources[owner].collectionLink(kind, own)?.let { SongLink(labels[owner], sources[owner].session.type, it) })
        val album = if (sources.indices.none { it != owner && sources[it].linksSongs }) null else sources[owner].detail(kind, own)
        return coroutineScope {
            sources.mapIndexed { i, source ->
                async {
                    if (i != owner && (album == null || !source.linksSongs || router.isDown(i))) null else attempt(null) {
                        withTimeoutOrNull(COPY_TIMEOUT_MS) {
                            (if (i == owner) own else findAlbumTwin(source, album!!)?.id)?.let { source.collectionLink(kind, it) }
                        }
                    }?.let { SongLink(labels[i], source.session.type, it) }
                }
            }.awaitAll().filterNotNull().distinctBy { it.url }
        }
    }
    override suspend fun searchOwnSource(song: Song, query: String): List<Song> {
        val (i, _) = router.unwrap(song.id) ?: return search(query).songs
        return sources[i].search(query).songs.map { it.wrap(i) }
    }

    override fun playbackSourceIdentity(song: Song): PlaybackSourceIdentity? {
        song.playbackSource?.let { return it }
        val (index, id) = router.unwrap(song.id) ?: return null
        val album = router.unwrap(song.albumId)?.takeIf { it.first == index }?.second.orEmpty()
        return sources[index].playbackSourceIdentity(song.copy(id = id, albumId = album))
    }

    override fun playbackCollectionIdentity(kind: String, id: String, name: String?): PlaybackCollectionIdentity? {
        val (index, original) = router.unwrap(id) ?: return null
        return sources[index].playbackCollectionIdentity(kind, original, name)
    }

    override suspend fun ping(): Boolean = router.fanOut { listOf(it.ping()) }.any { it.firstOrNull() == true }

    private suspend fun sourceHome(idx: Int, ownOnly: Boolean): HomeData? = if (ownOnly && router.isCatalogue(sources[idx])) null
        else router.reach(idx) { withTimeoutOrNull(SOURCE_TIMEOUT_MS) { sources[idx].home() } }

    private suspend fun homeOf(ownOnly: Boolean): HomeData =
        matcher.mergeHomes(coroutineScope { sources.indices.map { async { sourceHome(it, ownOnly) } }.awaitAll() })

    override suspend fun home(): HomeData = homeOf(ownOnly = false)

    // what home(feed) returns, built up as each source answers; the last emission is the whole of it
    fun homeUpdates(feed: String): Flow<HomeData> = flow {
        if (router.catalogueFor(feed) >= 0) {
            emit(home(feed))
            return@flow
        }
        val ownOnly = feed == LOCAL_HOME_FEED
        coroutineScope {
            val landed = Channel<Pair<Int, HomeData?>>(sources.size)
            sources.indices.forEach { idx -> launch { landed.send(idx to sourceHome(idx, ownOnly)) } }
            val homes = arrayOfNulls<HomeData>(sources.size)
            repeat(sources.size) { count ->
                val (idx, data) = landed.receive()
                homes[idx] = data
                if (data != null && count < sources.lastIndex) emit(matcher.mergeHomes(homes.asList()))
            }
            emit(matcher.mergeHomes(homes.asList()))
        }
    }

    override suspend fun allAlbums(): List<Album> = matcher.dedupAlbums(wrapAll(longLists("albums") { it.allAlbums() }) { a, i -> a.wrap(i) })
    override suspend fun allArtists(): List<Artist> = matcher.dedupArtists(wrapAll(longLists("artists") { it.allArtists() }) { a, i -> a.wrap(i) })
    private suspend fun <T> longLists(section: String, read: suspend (MediaBackend) -> List<T>): List<List<T>> =
        router.fanOut(router::libraryTimeout, section) { source -> withContext(ListDeadline(router.libraryTimeout(source) - HAND_OVER_MS)) { read(source) } }
    override suspend fun allPlaylists(): List<Playlist> = wrapAll(router.fanOut(router::libraryTimeout, "playlists") { it.allPlaylists() }) { p, i -> p.wrap(i) }
    // a server has a song on its album and once more on a compilation, but what one streaming account keeps twice is two songs
    private fun withoutCopies(songs: List<Song>) = if (sources.size == 1 && router.isCatalogue(sources[0])) songs else matcher.dedupSongs(songs)
    override suspend fun allSongs(): List<Song> = withoutCopies(wrapAll(router.fanOut(router::libraryTimeout, "songs") { it.allSongs() }) { s, i -> s.wrap(i) })
    override suspend fun librarySongs(limit: Int): List<Song> = withoutCopies(wrapAll(router.fanOut(router::libraryTimeout, "songs") { it.librarySongs(limit) }) { s, i -> s.wrap(i) })
    // each source pages independently so a page is only locally deduped; cross-page dupes are rare and harmless
    override suspend fun songsPage(offset: Int, count: Int): List<Song> =
        withoutCopies(wrapAll(router.fanOut(router::libraryTimeout, "songs") { it.songsPage(offset, count) }) { s, i -> s.wrap(i) }).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    override suspend fun starredSongs(): List<Song> =
        matcher.mergeLikedSongs(wrapAll(router.fanOut(router::libraryTimeout, "likes") { it.starredSongs() }) { s, i -> s.wrap(i) })
    /** The liked songs that have arrived after [limitMs], or else the first that do, so a slow source holds back only its own. */
    suspend fun starredSongs(limitMs: Long): List<Song> {
        val landed = MutableStateFlow(emptyMap<Int, List<Song>>())
        // not children of this call, as it would wait for requests that can't be cancelled
        val asking = CoroutineScope(currentCoroutineContext() + SupervisorJob())
        try {
            sources.forEachIndexed { i, source ->
                asking.launch {
                    val liked = router.reach(i, "likes") { withTimeoutOrNull(router.libraryTimeout(source)) { source.starredSongs() } }.orEmpty()
                    landed.update { it + (i to liked) }
                }
            }
            withTimeoutOrNull(limitMs) { landed.first { it.size == sources.size } }
            val songs = landed.first { it.size == sources.size || it.values.any(List<Song>::isNotEmpty) }
            return matcher.mergeLikedSongs(wrapAll(sources.indices.map { songs[it].orEmpty() }) { s, i -> s.wrap(i) })
        } finally { asking.cancel() }
    }
    /** [likes] of several accounts as [starredSongs] lists them, for a list that was put together elsewhere. */
    fun mergeLikedSongs(likes: List<Song>): List<Song> = matcher.mergeLikedSongs(likes)
    // the count matches the merged liked list; a single-source view asks its source directly
    override suspend fun starredCount(): Int = sources.singleOrNull()?.starredCount() ?: starredSongs().size
    override suspend fun starredIds(): Set<String> {
        val answers = askEach("likedIds") { it.starredIds() }
        val ids = answers.flatMapIndexed { i, ids -> ids.orEmpty().map { router.wrapId(i, it) } }.toSet()
        if (null in answers) throw SilentSources(silent(answers), likedIds = ids)
        return ids
    }

    // null for a source that failed, so it doesn't pass for an account without likes. it isn't put aside as dead either:
    // a server can lack this one request and answer all the others
    private suspend fun <T : Any> askEach(section: String? = null, ask: suspend (MediaBackend) -> T): List<T?> =
        router.fanOut(router::libraryTimeout, section) { source -> listOfNotNull(attempt(null) { ask(source) }) }.map { it.firstOrNull() }
    private fun silent(answers: List<Any?>): Set<String> = answers.indices.filter { answers[it] == null }.mapTo(HashSet()) { router.namespaces[it] }

    override fun catalogueSearched(source: String): ServerType? =
        (if (source == SOUNDCLOUD_LONG_FORM) router.soundcloudIndex else router.searchIndex(source)).takeIf { it >= 0 }?.let { sources[it].session.type }
    override fun distinct(results: SearchResults): SearchResults = if (sources.size < 2) results else results.copy(
        songs = matcher.dedupSongs(results.songs), albums = matcher.dedupAlbums(results.albums), artists = matcher.dedupArtists(results.artists))

    override suspend fun search(query: String): SearchResults = search(query, "discovery")

    private val slowSearch = ConcurrentHashMap<Int, Long>()

    // every source is waited for, so one that can't be reached holds up a search once and not each one after it
    private suspend fun searchOne(index: Int, search: suspend () -> SearchResults): SearchResults? {
        val late = (slowSearch[index] ?: 0L) > System.nanoTime() - SLOW_SEARCH_NS
        val found = withTimeoutOrNull(if (late) LATE_SEARCH_MS else SEARCH_MS) { router.reach(index) { search() } }
        if (found == null) slowSearch[index] = System.nanoTime() else slowSearch.remove(index)
        return found
    }

    override suspend fun search(query: String, source: String): SearchResults {
        if (source == SOUNDCLOUD_LONG_FORM) {
            val index = router.soundcloudIndex
            if (index < 0) return SearchResults()
            return SearchResults(songs = sources[index].search(query, source).songs.map { it.wrap(index) })
        }
        val index = router.searchIndex(source)
        if (index >= 0) {
            val result = sources[index].search(query)
            return result.copy(songs = result.songs.map { it.wrap(index) },
                albums = result.albums.map { it.wrap(index) }, artists = result.artists.map { it.wrap(index) },
                playlists = result.playlists.map { it.wrap(index) })
        }
        val results = coroutineScope {
            sources.mapIndexed { idx, src -> async { idx to if (router.isCatalogue(src)) null
                else searchOne(idx) { src.search(query) } } }.awaitAll()
        }
        val songs = ArrayList<Song>(); val albums = ArrayList<Album>(); val artists = ArrayList<Artist>(); val playlists = ArrayList<Playlist>()
        for ((idx, r) in results) {
            if (r == null) continue
            songs += r.songs.map { it.wrap(idx) }
            albums += r.albums.map { it.wrap(idx) }
            artists += r.artists.map { it.wrap(idx) }
            playlists += r.playlists.map { it.wrap(idx) }
        }
        return SearchResults(matcher.dedupSongs(songs), matcher.dedupAlbums(albums), matcher.dedupArtists(artists), playlists)
    }

    // a failed source reaches the caller with the others' answers, so only its songs are asked about again
    override suspend fun likedSongIds(ids: List<String>): Set<String> = supervisorScope {
        val groups = ids.mapNotNull { id -> router.unwrap(id)?.let { (idx, original) -> idx to (id to original) } }.groupBy({ it.first }, { it.second })
        val answers = groups.map { (idx, pairs) -> async { sources[idx].likedSongIds(pairs.map { it.second }).map { router.wrapId(idx, it) } } }
        val liked = HashSet<String>(); val unanswered = HashSet<String>()
        groups.values.zip(answers).forEach { (pairs, answer) ->
            try { liked += answer.await() } catch (e: CancellationException) { throw e } catch (_: Exception) { pairs.mapTo(unanswered) { it.first } }
        }
        if (unanswered.isNotEmpty()) throw PartialLikes(liked, unanswered)
        liked
    }

    // only spotify files playlists in folders, so its tree comes back under its namespace and the other sources stay flat
    private val folderSource: Int get() = sources.indexOfFirst { it.supportsPlaylistFolders }
    override val supportsPlaylistFolders: Boolean get() = folderSource >= 0

    override suspend fun playlistFolders(): PlaylistFolder? {
        val i = folderSource.takeIf { it >= 0 } ?: return null
        return withTimeoutOrNull(router.libraryTimeout(sources[i])) { sources[i].playlistFolders() }?.mapIds { router.wrapId(i, it) }
    }

    override suspend fun createPlaylistFolder(name: String, parentId: String): Boolean =
        if (parentId.isEmpty()) folderSource.takeIf { it >= 0 }?.let { sources[it].createPlaylistFolder(name, "") } ?: false
        else router.route(parentId) { src, _, oid -> src.createPlaylistFolder(name, oid) } ?: false

    override suspend fun renamePlaylistFolder(id: String, name: String): Boolean =
        router.route(id) { src, _, oid -> src.renamePlaylistFolder(oid, name) } ?: false

    override suspend fun deletePlaylistFolder(id: String): Boolean =
        router.route(id) { src, _, oid -> src.deletePlaylistFolder(oid) } ?: false

    override suspend fun movePlaylistToFolder(playlistId: String, folderId: String): Boolean =
        router.route(playlistId) { src, i, oid ->
            val target = if (folderId.isEmpty()) "" else router.unwrap(folderId)?.takeIf { it.first == i }?.second ?: return@route false
            src.movePlaylistToFolder(oid, target)
        } ?: false

    override val supportsFolders: Boolean get() = sources.any { it.supportsFolders }

    override suspend fun browseFolder(folderId: String): FolderContent? {
        if (folderId.isBlank()) {
            val perSource = coroutineScope {
                sources.mapIndexed { i, s ->
                    async { i to if (s.supportsFolders) runCatching { withTimeoutOrNull(SOURCE_TIMEOUT_MS) { s.browseFolder("") } }.getOrNull() else null }
                }.awaitAll()
            }
            val folders = ArrayList<FolderNode>(); val songs = ArrayList<Song>()
            for ((i, c) in perSource) {
                if (c == null) continue
                folders += c.folders.map { FolderNode(router.wrapId(i, it.id), it.name) }
                songs += c.songs.map { it.wrap(i) }
            }
            return FolderContent(id = "", title = "Folders", folders = folders, songs = songs)
        }
        val (i, oid) = router.unwrap(folderId) ?: return null
        val c = runCatching { sources.getOrNull(i)?.browseFolder(oid) }.getOrNull() ?: return null
        return c.copy(
            id = router.wrapId(i, c.id),
            folders = c.folders.map { FolderNode(router.wrapId(i, it.id), it.name) },
            songs = c.songs.map { it.wrap(i) },
        )
    }

    override val supportsServerTagEdit: Boolean get() = sources.any { it.supportsServerTagEdit }
    override suspend fun canMirrorPlays(): Boolean = sources.any { it.canMirrorPlays() }
    override suspend fun readMetadata(songId: String): AudioTags? = router.route(songId) { src, _, oid -> src.readMetadata(oid) }
    override suspend fun updateMetadata(songId: String, tags: AudioTags): Boolean =
        router.route(songId) { src, _, oid -> src.updateMetadata(oid, tags) } ?: false

    override suspend fun songFor(id: String): Song? = router.route(id) { src, i, oid -> src.songFor(oid)?.wrap(i) }
    override suspend fun songWithIds(id: String): Song? = router.route(id) { src, i, oid -> src.songWithIds(oid)?.wrap(i) }
    override suspend fun internetRadioStations(): List<RadioStation> = router.fanOut { it.internetRadioStations() }.flatten()
    override suspend fun radio(seedId: String): List<Song> {
        val ask: suspend (MediaBackend, Int, String) -> List<Song> = { src, i, oid -> src.radio(oid).map { it.wrap(i) } }
        // one source on its own fails as loudly as it does without a merge
        return (if (nested && sources.size == 1) router.routeOrThrow(seedId, ask) else router.route(seedId, ask)).orEmpty()
    }
    override suspend fun autoplayAlternatives(seedIds: List<String>, accepts: (Song) -> Boolean): List<Song> {
        val tried = HashSet<Int>()
        for (seedId in seedIds) {
            val candidates = router.route(seedId) { source, i, id ->
                if (!tried.add(i)) return@route emptyList()
                source.autoplayAlternatives(listOf(id)) { accepts(it.wrap(i)) }.map { it.wrap(i) }
            }.orEmpty()
            if (candidates.isNotEmpty()) return candidates
        }
        return emptyList()
    }

    override val supportsExplore: Boolean get() = router.explorer >= 0

    override suspend fun explore(): ExploreData {
        val index = router.explorer.takeIf { it >= 0 } ?: return ExploreData()
        val data = sources[index].explore()
        return data.copy(sections = HomeData(sections = data.sections).wrapHome(index).sections)
    }

    override suspend fun exploreCategory(params: String): HomeData {
        val index = router.explorer.takeIf { it >= 0 } ?: return HomeData()
        return sources[index].exploreCategory(params).wrapHome(index)
    }

    override suspend fun related(song: Song): HomeData {
        val index = router.explorer.takeIf { it >= 0 } ?: return HomeData()
        val (owner, original) = router.unwrap(song.id) ?: (-1 to song.id)
        return sources[index].related(if (owner == index) song.copy(id = original) else song).wrapHome(index)
    }
    override fun prefersServerRadio(seedId: String): Boolean {
        val (index, original) = router.unwrap(seedId) ?: return if (SEP in seedId) false
            else router.primary?.prefersServerRadio(seedId) ?: false
        return sources[index].prefersServerRadio(original)
    }
    override suspend fun scrobble(id: String) { router.route(id) { src, _, oid -> src.scrobble(oid) } }

    override fun playbackReportTarget(song: Song): PlaybackReportTarget? {
        val provider = song.playbackSource?.providerId ?: return null
        val source = sources.singleOrNull { PlaybackSourceIdentity.fromSession(it.session, "").providerId == provider } ?: return null
        val id = song.playbackSource.songId ?: song.id
        val original = if (SEP in id) {
            val (index, raw) = router.unwrap(id) ?: return null
            if (sources[index] !== source) return null
            raw
        } else id
        return source.playbackReportTarget(song.copy(id = original, playbackSource = song.playbackSource.copy(songId = original)))
    }
    override suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean =
        router.route(id) { src, _, oid -> src.setStarred(oid, starred, kind) } ?: false
    override suspend fun setSpokenFinished(songId: String, finished: Boolean): Boolean =
        router.route(songId) { src, _, oid -> src.setSpokenFinished(oid, finished) } ?: false
    override suspend fun spokenPlace(songId: String, part: com.aurora.music.model.SpokenPart): com.aurora.music.model.SpokenPart? =
        router.route(songId) { src, _, oid -> src.spokenPlace(oid, part) }

    // a follow lives on the source the artist's page comes from; every source's follows come back, deduped by the caller
    override suspend fun followsOnServer(artistId: String): Boolean = router.route(artistId) { src, _, oid -> src.followsOnServer(oid) } ?: false
    override suspend fun followedArtists(): List<Artist> {
        val answers = askEach { it.followedArtists() }
        val artists = wrapAll(answers.map { it.orEmpty() }) { a, i -> a.wrap(i) }
        if (null in answers) throw SilentSources(silent(answers), artists = artists)
        return artists
    }
    override suspend fun setFollowed(artistId: String, followed: Boolean): Boolean =
        router.route(artistId) { src, _, oid -> src.setFollowed(oid, followed) } ?: false

    // the source an id comes from and the id that source knows it by
    fun sourceOf(id: String): Pair<MediaBackend, String>? = router.unwrap(id)?.let { (i, oid) -> sources[i] to oid }

    override val signedIn: Boolean get() = sources.all { it.signedIn }
    override fun signedIn(id: String): Boolean = router.unwrap(id)?.let { (i, oid) -> sources[i].signedIn(oid) } ?: (MERGE_NAMESPACE_SEP !in id && router.primary?.signedIn(id) != false)
    override fun likesLocally(id: String): Boolean = router.unwrap(id)?.let { (i, oid) -> sources[i].likesLocally(oid) } ?: (MERGE_NAMESPACE_SEP !in id && router.primary?.likesLocally(id) == true)

    // liked songs follow the library view or the picked sources they were opened from; any other id is every source together
    private fun likedScope(id: String): MediaBackend {
        if (nested) return this
        if (id in VIEW_IDS) return libraryView(id)
        val keys = likedNamespaces(id) ?: return this
        return synchronized(views) {
            views.getOrPut(id) { MergedBackend(sources.filter { mergeNamespace(it.session) in keys }, session, priority, downloads, catalogueMatch, nested = true, downUntil = downUntil) }
        }
    }

    override suspend fun detail(kind: String, id: String): DetailData? {
        if (kind == "liked") {
            val songs = likedScope(id).starredSongs()
            val subtitle = if (id == ALL_LIKED_ID) "${songs.size} songs from every source" else "${songs.size} songs you love"
            return DetailData(
                DetailInfo("Liked Songs", subtitle, "", accentArgbFor("liked"), false, songs.size, "Liked"),
                songs,
            )
        }
        return router.route(id) { src, i, oid ->
            src.detail(kind, oid)?.let { d ->
                val mixed = if (kind == "playlist") src.playlistEntries(oid)?.let { router.mixed(it, i, accounts) } else null
                d.copy(tracks = mixed ?: d.tracks.map { it.wrap(i) }, albums = d.albums.map { it.wrap(i) },
                    info = if (mixed == null) d.info else d.info.copy(songCount = mixed.size,
                        subtitle = "${mixed.size} song${if (mixed.size == 1) "" else "s"}",
                        artUrl = d.info.artUrl.ifBlank { mixed.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty() }))
            }
        }
    }

    override suspend fun detailPage(kind: String, id: String, offset: Int): List<Song> =
        router.routeOrThrow(id) { src, i, oid -> src.detailPage(kind, oid, offset).map { it.wrap(i) } } ?: emptyList()

    override suspend fun collectionTracks(kind: String, id: String): List<Song> =
        if (kind == "liked") likedScope(id).starredSongs()
        else router.route(id) { src, i, oid ->
            (if (kind == "playlist") src.playlistEntries(oid)?.let { router.mixed(it, i, accounts) } else null) ?: src.collectionTracks(kind, oid).map { it.wrap(i) }
        }
            ?: error("This collection's source is unavailable.")

    override fun sourceType(song: Song): ServerType = router.unwrap(song.id)?.let { sources[it.first].session.type } ?: session.type

    override fun supportsCanvas(song: Song): Boolean = features.supportsCanvas(song)
    override suspend fun canvasUrl(song: Song): String? = features.canvasUrl(song)
    override suspend fun catalogueLyrics(song: Song, from: ServerType): Lyrics? = features.catalogueLyrics(song, from)
    override fun supportsComments(song: Song): Boolean = features.supportsComments(song)
    override fun canPostComments(song: Song, source: ServerType): Boolean = features.canPostComments(song, source)
    override fun canLikeComments(song: Song, source: ServerType): Boolean = features.canLikeComments(song, source)

    override fun supportsReposts(id: String): Boolean = router.unwrap(id)?.let { (i, oid) -> sources[i].supportsReposts(oid) } ?: false
    override suspend fun isReposted(id: String): Boolean = router.route(id) { src, _, oid -> src.isReposted(oid) } ?: false
    // not routed through route(), so a bot check refusal reaches the caller
    override suspend fun setReposted(id: String, reposted: Boolean): Boolean {
        val (i, oid) = router.unwrap(id) ?: return false
        return sources[i].setReposted(oid, reposted)
    }

    override fun commentSources(song: Song): List<ServerType> = features.commentSources(song)
    override suspend fun comments(song: Song, source: ServerType, page: Any?): com.aurora.music.data.CommentPage? =
        features.comments(song, source, page)
    override suspend fun postComment(song: Song, source: ServerType, body: String, timestampMs: Long): com.aurora.music.model.TrackComment? =
        features.postComment(song, source, body, timestampMs)
    override suspend fun likeComment(song: Song, source: ServerType, commentId: String, liked: Boolean): Boolean =
        features.likeComment(song, source, commentId, liked)

    override suspend fun serverLyrics(song: Song): Lyrics? {
        val (i, oid) = router.unwrap(song.id) ?: return router.primary?.serverLyrics(song)
        return sources.getOrNull(i)?.serverLyrics(song.copy(id = oid))
    }

    override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean): String {
        val (i, oid) = router.unwrap(songId) ?: return if (SEP in songId) "" else router.primary?.streamUrl(songId, maxBitrate, lossless) ?: ""
        return sources.getOrNull(i)?.streamUrl(oid, maxBitrate, lossless) ?: ""
    }
    // each source resolves its own download link, such as soundcloud's hls stream behind its play link
    override suspend fun downloadUrl(songId: String, maxBitrate: Int, lossless: Boolean): String {
        val (i, oid) = router.unwrap(songId) ?: return if (SEP in songId) "" else router.primary?.downloadUrl(songId, maxBitrate, lossless) ?: ""
        return sources.getOrNull(i)?.downloadUrl(oid, maxBitrate, lossless) ?: ""
    }
    override fun coverArtUrl(id: String, size: Int): String {
        val (i, oid) = router.unwrap(id) ?: return if (SEP in id) "" else router.primary?.coverArtUrl(id, size) ?: ""
        return sources.getOrNull(i)?.coverArtUrl(oid, size) ?: ""
    }
    override fun refreshed(song: Song): Song = router.refreshed(song) ?: song

    override suspend fun createPlaylist(name: String): Boolean = router.primary?.createPlaylist(name) ?: false
    override val playlistTargets: List<PlaylistTarget> get() = sources.mapIndexedNotNull { i, source ->
        val type = source.session.type
        if (type !in PLAYLIST_HOMES) null else PlaylistTarget(router.namespaces[i], source.session.typeLabel, type)
    }.takeIf { it.size > 1 }.orEmpty()
    override suspend fun createPlaylistIn(target: String, name: String): String? {
        val index = router.namespaces.indexOf(target).takeIf { it >= 0 && sources[it].session.type in PLAYLIST_HOMES } ?: return null
        return sources[index].createPlaylistWithId(name)?.let { router.wrapId(index, it) }
    }
    override suspend fun createPlaylistWithId(name: String): String? {
        val pIdx = sources.indexOfFirst { it === router.primary }
        val pid = router.primary?.createPlaylistWithId(name) ?: return null
        return if (pIdx >= 0) router.wrapId(pIdx, pid) else pid
    }
    override suspend fun createPlaylistWithId(name: String, trackIds: List<String>): String? {
        if (name.isBlank()) return null
        val source = router.primary ?: return null
        val index = sources.indexOfFirst { it === source }
        if (index < 0) return null
        val ids = trackIds.map { router.unwrap(it) ?: return null }
        if (ids.any { it.first != index || it.second.isBlank() }) return null
        val id = source.createPlaylistWithId(name.trim(), ids.map { it.second }) ?: return null
        return router.wrapId(index, id)
    }
    override suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean =
        router.route(id) { src, _, oid -> src.updatePlaylist(oid, name, comment) } ?: false
    override suspend fun deletePlaylist(id: String): Boolean =
        router.route(id) { src, _, oid -> src.deletePlaylist(oid) } ?: false

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val (i, oPid) = router.unwrap(playlistId) ?: return false
        val src = sources.getOrNull(i) ?: return false
        val ids = trackIds.map { router.unwrap(it) ?: return false }
        if (ids.any { it.first != i }) return false
        return src.addToPlaylist(oPid, ids.map { it.second })
    }

    // your own sources together first, then each catalogue on its own
    override fun importStages(): List<ImportStage> = buildList {
        add(ImportStage(ImportSource.LIBRARY) { search(it, "library").songs })
        listOf(router.youtubeIndex, router.spotifyIndex, router.soundcloudIndex, router.appleIndex).filter { it >= 0 }.forEach { i ->
            sources[i].importStages().forEach { stage -> add(ImportStage(stage.source) { q -> stage.search(q).map { it.wrap(i) } }) }
        }
    }

    override suspend fun fileCopy(track: ImportTrack): Song? = sources.indices.firstNotNullOfOrNull { i -> sources[i].fileCopy(track)?.wrap(i) }

    // the on-device library holds mixed playlists; songs from sources outside this merge keep their own namespace
    override suspend fun createMixedPlaylist(name: String, songs: List<Song>): String? {
        val home = sources.indexOfFirst { it.session.type == ServerType.LOCAL && it.acceptsForeignTracks }.takeIf { it >= 0 } ?: return null
        val own = songs.mapNotNull { song ->
            val (i, original) = router.unwrap(song.id) ?: return@mapNotNull song.takeIf { SEP in it.id }
            if (i == home) song.copy(id = original) else song
        }
        return sources[home].createMixedPlaylist(name, own)?.let { router.wrapId(home, it) }
    }

    override suspend fun addSongsToPlaylist(playlistId: String, songs: List<Song>): Boolean {
        val (i, oPid) = router.unwrap(playlistId) ?: return false
        val src = sources.getOrNull(i) ?: return false
        val own = songs.map { song ->
            val own = router.unwrap(song.id)?.takeIf { it.first == i }?.second
            if (own != null) song.copy(id = own) else if (src.acceptsForeignTracks && MERGE_NAMESPACE_SEP in song.id) song else return false
        }
        return src.addSongsToPlaylist(oPid, own)
    }

    override fun playlistAccepts(playlistId: String, songId: String): Boolean {
        val (index, original) = router.unwrap(playlistId) ?: return false
        val source = sources.getOrNull(index) ?: return false
        val (i, id) = router.unwrap(songId) ?: return source.acceptsForeignTracks && MERGE_NAMESPACE_SEP in songId
        return if (i == index) source.playlistAccepts(original, id) else source.acceptsForeignTracks
    }

    // a song can go in its own source's playlists and in any local one
    override suspend fun playlistsForSong(songId: String): List<Playlist> {
        // a song from outside the merge still goes in a local one
        val (index, original) = router.unwrap(songId) ?: return if (SEP !in songId) emptyList() else sources.withIndex().filter { it.value.acceptsForeignTracks }
            .flatMap { (i, source) -> source.allPlaylists().map { it.wrap(i) } }
        val local = sources.withIndex().filter { it.index != index && it.value.acceptsForeignTracks }
            .flatMap { (i, source) -> source.allPlaylists().map { it.wrap(i) } }
        return sources[index].playlistsForSong(original).map { it.wrap(index) } + local
    }

    override suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val (index, original) = router.unwrap(playlistId) ?: return false
        val source = sources.getOrNull(index) ?: return false
        val ids = trackIds.map { id ->
            val own = router.unwrap(id)?.takeIf { it.first == index }?.second
            own ?: if (source.acceptsForeignTracks && MERGE_NAMESPACE_SEP in id) id else return false
        }
        return source.removeFromPlaylist(original, ids)
    }

    override suspend fun profileImageUrl(): String = router.primary?.profileImageUrl() ?: ""

    private fun <T> wrapAll(perSource: List<List<T>>, wrap: (T, Int) -> T): List<T> =
        perSource.flatMapIndexed { i, list -> list.map { wrap(it, i) } }

    private companion object {
        // left of the router's time for turning over what a slow source has listed so far
        const val HAND_OVER_MS = 2_000L
        const val SEARCH_MS = 8_000L
        const val LATE_SEARCH_MS = 1_500L
        const val SLOW_SEARCH_NS = 60_000_000_000L
        val VIEW_IDS = setOf(ALL_LIBRARY_VIEW, "library", "youtube", "spotify", "soundcloud", "apple")
        val PLAYLIST_HOMES = setOf(ServerType.LOCAL, ServerType.SUBSONIC, ServerType.JELLYFIN, ServerType.PLEX)
    }
}

const val MERGE_NAMESPACE_SEP = '\u0001'   // same control char as SourceRouter.SEP

// the prefix a merged library puts on a source's ids; likes are filed per account under the same key,
// and songs from a source outside the merge are wrapped the same way
internal fun providerNamespace(providerId: String): String = "s" + providerId.removePrefix("provider:")
fun mergeNamespace(session: Session): String = providerNamespace(PlaybackSourceIdentity.fromSession(session, "").providerId!!)
fun Song.inNamespace(session: Session): Song = if (MERGE_NAMESPACE_SEP in id) this else copy(id = "${mergeNamespace(session)}$MERGE_NAMESPACE_SEP$id")

// home feed of the device and servers alone, beside the combined home every merged source fills
const val LOCAL_HOME_FEED = "local"
internal const val LOCAL_AND_SERVERS = "Local & Servers"

// liked songs id for every source's likes together, beside the per-view ids
const val ALL_LIKED_ID = ALL_LIBRARY_VIEW

// liked songs id for the picked sources' likes, by merge namespace; all of them is every source
fun likedSourcesId(picked: Collection<String>, all: Collection<String>): String =
    if (picked.containsAll(all)) ALL_LIKED_ID else picked.joinToString(",")

// some sources answered a likes check; the unanswered ids are worth asking again
class PartialLikes(val liked: Set<String>, val unanswered: Set<String>) : Exception("some sources did not answer")

// the same for everything liked or followed: what the other sources said, and the namespaces of the ones that said nothing
class SilentSources(private val namespaces: Set<String>, val likedIds: Set<String> = emptySet(), val artists: List<Artist> = emptyList()) :
    Exception("some sources did not answer") {
    fun covers(id: String): Boolean = id.substringBefore(MERGE_NAMESPACE_SEP, "") in namespaces
}

private val MERGE_NAMESPACE_PATTERN = Regex("s[0-9a-f]{64}")
internal fun likedNamespaces(id: String?): Set<String>? = id?.split(',')?.takeIf { parts -> parts.all(MERGE_NAMESPACE_PATTERN::matches) }?.toSet()

fun stripMergeNamespace(id: String): String {
    val i = id.indexOf(MERGE_NAMESPACE_SEP)
    if (i <= 0) return id
    val prefix = id.substring(0, i)
    return if (prefix.all { it.isDigit() } || prefix.matches(MERGE_NAMESPACE_PATTERN)) id.substring(i + 1) else id
}
