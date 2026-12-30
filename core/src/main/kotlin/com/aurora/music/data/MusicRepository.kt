package com.aurora.music.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticLevel
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.aurora.music.util.TrackMatch
import com.aurora.music.util.accentArgbFor
import com.aurora.music.util.tryLoad
import java.util.concurrent.ConcurrentHashMap

const val DOWNLOADED_ALBUM = "downloaded-album"

data class HomeData(
    val newReleases: List<Album> = emptyList(),
    val recentlyPlayed: List<Album> = emptyList(),
    val mostPlayed: List<Album> = emptyList(),
    val random: List<Album> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val starred: List<Song> = emptyList(),
    val sections: List<HomeFeedSection> = emptyList(),
    val continuation: String? = null,
)

// a partial home fills only what the screen lacks, so a reload never shrinks it
fun HomeData.filledFrom(partial: HomeData) = copy(
    newReleases = newReleases.ifEmpty { partial.newReleases },
    recentlyPlayed = recentlyPlayed.ifEmpty { partial.recentlyPlayed },
    mostPlayed = mostPlayed.ifEmpty { partial.mostPlayed },
    random = random.ifEmpty { partial.random },
    playlists = playlists.ifEmpty { partial.playlists },
    artists = artists.ifEmpty { partial.artists },
    starred = starred.ifEmpty { partial.starred },
    sections = sections.ifEmpty { partial.sections },
)

// a favourites tap plays the whole list from the same recording once it has landed, else the capped row
fun starredQueue(all: List<Song>, shown: List<Song>, tapped: Song): Pair<List<Song>, Int> {
    val key = TrackMatch.key(tapped.artist, tapped.title)
    // a live version can have the same name, and is another recording
    fun apart(song: Song) = abs(song.durationSec - tapped.durationSec)
    val at = all.indexOfFirst { it.id == tapped.id }.takeIf { it >= 0 } ?: all.indices
        .filter { apart(all[it]) <= TrackMatch.DURATION_TOLERANCE_SEC && TrackMatch.key(all[it].artist, all[it].title) == key }.minByOrNull { apart(all[it]) }
    return if (at != null) all to at else shown to shown.indexOf(tapped).coerceAtLeast(0)
}

data class HomeFeedSection(val id: String, val title: String, val subtitle: String = "", val items: List<HomeFeedItem>)

fun HomeData.withSpokenShelfTitles(audiobooks: String, podcasts: String): HomeData = copy(
    sections = sections.map { shelf ->
        when (stripMergeNamespace(shelf.id)) {
            "abs-book" -> shelf.copy(title = audiobooks)
            "abs-podcast" -> shelf.copy(title = podcasts)
            else -> shelf
        }
    },
)

// a mood or genre a streaming catalogue curates playlists for; params open its page
data class ExploreCategory(val title: String, val params: String, val colorArgb: Long = 0)
data class ExploreGroup(val title: String, val categories: List<ExploreCategory>)
data class ExploreData(val groups: List<ExploreGroup> = emptyList(), val sections: List<HomeFeedSection> = emptyList())

sealed interface HomeFeedItem {
    data class Track(val song: Song) : HomeFeedItem
    data class Record(val album: Album) : HomeFeedItem
    data class Collection(val playlist: Playlist) : HomeFeedItem
    data class Performer(val artist: Artist) : HomeFeedItem

    val key: String get() = when (this) {
        is Track -> "song:${song.id}"
        is Record -> "album:${album.id}"
        is Collection -> "playlist:${playlist.id}"
        is Performer -> "artist:${artist.id}"
    }
}

data class SearchResults(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    // by song id, the line a lyrics search found
    val lyricLines: Map<String, String> = emptyMap(),
)

data class DetailData(val info: DetailInfo, val tracks: List<Song>, val albums: List<Album> = emptyList())

data class FolderNode(val id: String, val name: String)

data class FolderContent(
    val id: String,
    val title: String,
    val folders: List<FolderNode> = emptyList(),
    val songs: List<Song> = emptyList(),
)

data class DownloadRow(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String,
    val coverUrl: String,
    val accentArgb: Long,
    // the songs that are on the device, and all the album or playlist lists
    val saved: Int = 0,
    val total: Int = 0,
)

data class DownloadedLibrary(val songs: List<Song> = emptyList(), val collections: List<DownloadRow> = emptyList())

// next is where to go on when the songs stop before the library does: at the cap, or (failed) at a page nobody could read
class LibraryWalk(val songs: List<Song>, val next: Int? = null, val failed: Boolean = false)

// server-agnostic facade online delegates to backend offline serves downloaded files
class MusicRepository(
    private val backendProvider: () -> MediaBackend?,
    private val downloadManager: DownloadManager,
    private val offlineProvider: () -> Boolean = { false },
    private val currentServerIdProvider: () -> String = { "" },
    private val smartPlaylistsProvider: () -> List<SmartPlaylist> = { emptyList() },
    private val smartEngine: SmartPlaylistEngine? = null,
    private val cachedSongsProvider: () -> List<Song> = { emptyList() },
    private val coverUrl: (String, String, String, String, Int) -> String = { original, _, _, _, _ -> original },
    // every account a song can be liked on; the app adds signed-in accounts outside the library
    private val likeSourcesProvider: suspend () -> List<MediaBackend> = { backendProvider()?.let { (it as? MergedBackend)?.sources ?: listOf(it) }.orEmpty() },
    private val trackChoices: TrackChoices? = null,
    private val hiddenSongs: () -> HiddenSongs = { HiddenSongs.NONE },
    private val mixes: suspend (String) -> DetailData? = { null },
    // aurora's own playlists, for copies that must never be written to an account
    private val ownPlaylists: LocalStore? = null,
    // reads map and dedup here, one at a time, so callers can stay on the main thread
    private val mapping: CoroutineContext = Dispatchers.Default.limitedParallelism(1),
    private val onPlaylistDeleted: suspend (account: String, id: String) -> Unit = { _, _ -> },
    private val localPlaybackCopy: (Song) -> Song? = { null },
    private val unsentPlaces: UnsentPlaces? = null,
    // offline mode while the device's own library leads: its files stay, and of the servers merged into it only what was downloaded
    private val serversLeftOut: () -> Boolean = { false },
    // whether all of a song is kept under the address it has, so it plays without a connection
    private val keptWhole: (Song) -> Boolean = { false },
    // the source of an id the library doesn't hold: explore lists every source, and what it finds opens and plays like the rest
    private val outside: (String) -> MediaBackend? = { null },
    private val playlistCovers: PlaylistCovers? = null,
) {
    private val backend: MediaBackend? get() = backendProvider()
    private fun sourceFor(id: String): MediaBackend? = (if (MERGE_NAMESPACE_SEP in id) outside(id) else null) ?: backend
    private val offline: Boolean get() = offlineProvider() && backend?.supportsOfflineBrowsing != true
    private val everyDownload: Boolean get() = offline || serversLeftOut()
    val isOffline: Boolean get() = offline
    private data class CollectionKey(val source: MediaBackend, val kind: String, val id: String)
    private val collectionIdentities = LinkedHashMap<CollectionKey, PlaybackCollectionIdentity>()
    private var identityDownloads: Map<String, DownloadedSong>? = null
    private var downloadsByUri: Map<String, DownloadedSong> = emptyMap()

    @Synchronized private fun downloadedCopy(song: Song): DownloadedSong? {
        val latest = downloadManager.downloads.value
        if (identityDownloads !== latest) {
            downloadsByUri = latest.values.groupBy { fileUri(it.audioPath) }.mapNotNull { (uri, copies) ->
                copies.singleOrNull()?.let { uri to it }
            }.toMap()
            identityDownloads = latest
        }
        return downloadsByUri[song.streamUrl]
    }

    fun playbackSourceIdentity(song: Song): PlaybackSourceIdentity? {
        downloadedCopy(song)?.let { return (it.playbackSource ?: PlaybackSourceIdentity()).copy(source = com.aurora.music.data.rules.RuleSource.DOWNLOAD) }
        song.playbackSource?.let { return it }
        val source = when {
            song.isRadio() -> com.aurora.music.data.rules.RuleSource.RADIO
            song.isPodcast() -> com.aurora.music.data.rules.RuleSource.PODCAST
            song.streamUrl.startsWith("file:") || song.streamUrl.startsWith("content:") -> com.aurora.music.data.rules.RuleSource.LOCAL_FILE
            song.streamUrl.startsWith("http:") || song.streamUrl.startsWith("https:") || song.streamUrl.startsWith("aurora-yt:") || song.streamUrl.startsWith("aurora-sc:") -> com.aurora.music.data.rules.RuleSource.STREAM
            else -> return null
        }
        return PlaybackSourceIdentity(source = source)
    }

    /** [song] at the address it streams from today: one that was listed, queued or saved earlier still has the quality chosen then. */
    fun refreshed(song: Song): Song {
        val source = backend ?: return song
        // a queue outlives its account and the merged library it came from
        if (MERGE_NAMESPACE_SEP in song.id && source !is MergedBackend) return song
        val identity = playbackSourceIdentity(song)
        if (identity?.providerId != null && identity.providerId != source.playbackSourceIdentity(song.copy(playbackSource = null, streamUrl = ""))?.providerId) return song
        val today = source.refreshed(song)
        if (today.streamUrl == song.streamUrl) return song
        // a copy that needs no data stays, unless a better one can be fetched
        val best = everyDownload || qualityAt(song.streamUrl) >= qualityAt(today.streamUrl)
        return if (best && keptWhole(song.copy(playbackSource = identity))) song else today
    }

    // the bitrate a server converts to at this address; nothing beats an original
    private fun qualityAt(address: String): Int =
        if ("format=raw" in address) Int.MAX_VALUE else CONVERTED.find(address)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private fun artwork(song: Song): Song = song.copy(artworkUrl = coverUrl(song.artworkUrl, song.artist, song.album, song.title, song.durationSec))
    private fun artwork(album: Album): Album = album.copy(artworkUrl = coverUrl(album.artworkUrl, album.artist, album.title, "", 0))

    // [source] can be the account itself or a merged library the id is from
    private fun coverKey(id: String, source: MediaBackend?): String {
        val (account, own) = when {
            source is MergedBackend -> source.sourceOf(id) ?: (null to id)
            source != null && MERGE_NAMESPACE_SEP in id && id.startsWith(ownPrefix(source).orEmpty()) -> source to stripMergeNamespace(id)
            else -> source to id
        }
        return PlaylistCovers.key(account?.let { runCatching { PlaylistCovers.namespace(it.session) }.getOrNull() }, own)
    }

    private fun coverKey(collection: DownloadedCollection): String {
        val namespace = collection.sourceProviderId?.let(::providerNamespace)
        val open = if (MERGE_NAMESPACE_SEP in collection.id) backend
            else ((backend as? MergedBackend)?.sources ?: listOfNotNull(backend)).firstOrNull { source -> runCatching { mergeNamespace(source.session) == namespace }.getOrDefault(false) }
        return if (open != null) coverKey(collection.id, open) else PlaylistCovers.key(namespace, collection.id)
    }

    /** The cover the listener gave this playlist, if that is the one to show. */
    fun ownCover(id: String): String? = playlistCovers?.url(coverKey(id, backend))

    // the cover the listener gave a playlist takes the place of the one its source has
    private fun covered(playlist: Playlist, source: MediaBackend?): Playlist =
        playlistCovers?.url(coverKey(playlist.id, source))?.let { playlist.copy(coverUrl = it) } ?: playlist

    private fun identity(song: Song, source: MediaBackend): PlaybackSourceIdentity? =
        if (downloadedCopy(song) != null || song.playbackSource != null) playbackSourceIdentity(song) else source.playbackSourceIdentity(song)

    private fun tag(song: Song, source: MediaBackend): Song = artwork(song.copy(playbackSource = identity(song, source)))

    private suspend fun sourceSongs(view: String? = null, block: suspend (MediaBackend) -> List<Song>): List<Song> {
        val source = viewOf(view) ?: return emptyList()
        return withContext(mapping) { block(source).map { tag(it, source) } }
    }

    val libraryViews: List<LibraryViewChoice> get() {
        if (!offline) return backend?.libraryViews.orEmpty()
        return offlineSources(::LibraryViewChoice).let { if (it.isEmpty()) it else listOf(allLibraryView) + it }
    }

    // one view for each source of a merged library, to page every one at its own pace
    val sourceViews: List<String?> get() = (backend as? MergedBackend)?.takeUnless { offline }?.sourceViews ?: listOf(null)

    // null is the whole backend; a view narrows a composite one to the library the user picked
    private fun viewOf(view: String?): MediaBackend? = backend?.let { b -> if (view == null) b else b.libraryView(view) }

    // rows of one library mean nothing in another: every id changes with the account and with merging
    val libraryIdentity: String get() = backend?.let { (if (it is MergedBackend) "merged|" else "") + it.session.accountKey() }.orEmpty()

    // whether every source behind the view can be reached; most of them answer a failed request with an empty list
    suspend fun answers(view: String? = null): Boolean = offline || withContext(mapping) {
        val sources = viewOf(view)?.let { b -> (b as? MergedBackend)?.sources ?: listOf(b) }.orEmpty()
        sources.map { async { canReach(it) } }.awaitAll().all { it }
    }

    /** Asked on a connection without internet: a server at home still answers there, the streaming services can't. */
    suspend fun ownServerAnswers(): Boolean = withContext(mapping) {
        val servers = backend?.let { (it as? MergedBackend)?.sources ?: listOf(it) }.orEmpty()
            .filter { it.session.type.supportsMergedLibrary && !it.session.type.isCatalogue && it.session.type != ServerType.LOCAL }
        servers.map { async { canReach(it) } }.awaitAll().any { it }
    }

    private suspend fun canReach(source: MediaBackend): Boolean =
        tryLoad { withTimeoutOrNull(PING_MS) { source.ping() } }.getOrNull() == true

    @Synchronized private fun rememberCollection(source: MediaBackend, kind: String, id: String, identity: PlaybackCollectionIdentity?) {
        if (identity == null) return
        collectionIdentities[CollectionKey(source, kind, id)] = identity
        while (collectionIdentities.size > 128) collectionIdentities.remove(collectionIdentities.keys.first())
    }

    @Synchronized fun playbackCollectionIdentity(kind: String, id: String): PlaybackCollectionIdentity? {
        if (kind == "smart") {
            val smart = smartPlaylistsProvider().firstOrNull { it.id == id } ?: return null
            return PlaybackCollectionIdentity(PlaybackSourceIdentity.scoped("aurora-smart", "playlist", id), smart.name)
        }
        if (kind == com.aurora.music.foryou.MIX_KIND) return com.aurora.music.foryou.mixCollection(id)
        if (kind != "playlist") return null
        if (offline) return downloadManager.collections.value.filter { it.kind == kind && it.id == id }.singleOrNull()?.let {
            it.playbackCollection ?: PlaybackCollectionIdentity(name = it.title)
        } ?: backend?.takeIf { onDevice(id) }?.let { collectionIdentities[CollectionKey(it, kind, id)] }
        return backend?.let { collectionIdentities[CollectionKey(it, kind, id)] }
    }

    // offline shows every servers downloads online scopes to the active server
    private fun visibleDownloads(): List<DownloadedSong> {
        return downloadManager.downloads.value.values.filter(::ownsDownload)
    }

    private fun visibleCollections(): List<DownloadedCollection> {
        return downloadManager.collections.value.filter(::ownsCollection)
    }

    private fun sourceOwner(id: String): DownloadOwner? {
        val source = sourceFor(id) ?: return null
        return DownloadOwner(source.playbackSourceIdentity(Song(id, "", "", "", "", 0))?.providerId, source.session.server)
    }

    private fun ownsDownload(download: DownloadedSong): Boolean = everyDownload ||
        sourceOwner(download.id)?.matches(
            DownloadOwner(download.playbackSource?.providerId, download.serverId.orEmpty())) == true

    private fun ownsCollection(collection: DownloadedCollection): Boolean = everyDownload || belongsToActiveSource(collection)

    fun isActivePlaylistDownload(id: String): Boolean =
        downloadManager.collections.value.any { it.id == id && it.kind == "playlist" && belongsToActiveSource(it) }

    private fun belongsToActiveSource(collection: DownloadedCollection): Boolean {
        if (sourceOwner(collection.id)?.matches(DownloadOwner(collection.sourceProviderId, collection.serverId.orEmpty())) == true) return true
        val savedIdentity = collection.playbackCollection?.id ?: return false
        return savedIdentity == backend?.playbackCollectionIdentity(collection.kind, collection.id)?.id
    }

    fun downloadedIds(): Set<String> = visibleDownloads().mapTo(linkedSetOf()) { it.id }

    // likes learned online reach the active source's downloads; a starred list can be partial, so callers only add from one
    fun markDownloadsLiked(ids: Collection<String>, liked: Boolean) {
        if (offline) return
        downloadManager.markLiked(ids.filter { id -> downloadManager.get(id)?.let(::ownsDownload) == true }, liked)
    }

    fun isDownloaded(id: String): Boolean = downloadManager.get(id)?.let(::ownsDownload) == true

    fun removeDownload(id: String): Boolean {
        val download = downloadManager.get(id)?.takeIf(::ownsDownload) ?: return false
        return downloadManager.removeDownload(download)
    }

    /** Removes the downloads of [ids] this library may remove in one go, and says how many went. */
    fun removeDownloads(ids: Collection<String>): Int {
        val own = ids.filter(::isDownloaded)
        downloadManager.removeDownloads(own)
        return own.size
    }

    // true when some stayed because a downloaded album or playlist lists them
    fun removeLooseDownloads(kind: String, id: String, songIds: Collection<String>): Boolean =
        downloadManager.removeLoose(OfflineBatchKey(backend?.session?.accountKey().orEmpty(), kind, id), songIds) { songId, owner ->
            everyDownload || sourceOwner(songId)?.matches(owner) == true
        }

    fun removeDownloadedCollection(id: String, kind: String): Boolean {
        val collection = downloadManager.collections.value.firstOrNull { it.id == id && it.kind == kind }
            ?.takeIf(::ownsCollection) ?: return false
        return downloadManager.removeCollection(collection, ::ownsDownload)
    }

    fun downloadedSongs(): List<Song> = visibleDownloads()
        .sortedBy { it.title }.map { artwork(it.toSong(downloadManager.fileUri)) }

    // the device's own files in a merged library need no connection; the library's view holds them, as it does online
    private fun deviceIn(view: String?): MergedBackend? =
        (backend as? MergedBackend)?.onDevice?.takeIf { (DownloadSource.forView(view) ?: DownloadSource.SERVER) == DownloadSource.SERVER }
    private fun onDevice(id: String): Boolean = deviceIn(null)?.holds(id) == true

    // offline gets one view per source that has something to play; a single source needs no switch
    private fun <T> offlineSources(choice: (String, String) -> T): List<T> {
        val own = deviceIn(null) != null
        val sources = visibleDownloads().mapTo(sortedSetOf()) { DownloadSource.of(it) }.apply { if (own) add(DownloadSource.SERVER) }
        return sources.takeIf { it.size > 1 }.orEmpty().map { choice(it.viewId, if (own && it == DownloadSource.SERVER) LOCAL_AND_SERVERS else it.label) }
    }

    private fun inView(download: DownloadedSong, view: String?): Boolean =
        DownloadSource.forView(view)?.let { it == DownloadSource.of(download) } ?: true

    // every download, so only right while offline; every caller checks that first
    @Volatile private var offlineRows: Pair<Map<String, DownloadedSong>, List<Pair<DownloadedSong, Song>>>? = null

    // offline lists only what was downloaded; fully cached tracks still play when something asks for them by id
    private fun offlineSongs(view: String? = null): List<Song> {
        val latest = downloadManager.downloads.value
        val rows = offlineRows?.takeIf { it.first === latest }?.second
            ?: latest.values.map { it to artwork(it.toSong(downloadManager.fileUri)) }.sortedBy { it.second.title }
                .also { offlineRows = latest to it }
        return rows.filter { inView(it.first, view) }.map { it.second }
    }

    private class OfflineLibrary(val view: String?, val saved: Map<String, DownloadedSong>, val files: List<List<Song>>, val songs: List<Song>)
    @Volatile private var offlineLibrary: OfflineLibrary? = null

    // the downloads and the device's own files, which stay the same lists until a download or a scan ends
    private suspend fun offlineLibrary(view: String? = null): List<Song> {
        val own = deviceIn(view) ?: return offlineSongs(view)
        val saved = downloadManager.downloads.value
        val files = own.sources.map { it.allSongs() }
        offlineLibrary?.let { last ->
            if (last.view == view && last.saved === saved && last.files.size == files.size && files.indices.all { last.files[it] === files[it] }) return last.songs
        }
        val all = SearchResults(own.allSongs().map { tag(it, own) } + offlineSongs(view))
        return (backend?.distinct(all) ?: all).songs.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            .also { offlineLibrary = OfflineLibrary(view, saved, files, it) }
    }

    /** [song] as it plays without a connection: a file on this device, its download, or a copy that is kept whole. */
    fun withoutConnection(song: Song): Song? = when {
        song.streamUrl.startsWith("file:") || song.streamUrl.startsWith("content:") -> song
        else -> downloadManager.get(song.id)?.let { artwork(it.toSong(downloadManager.fileUri)) } ?: song.takeIf(keptWhole)
    }

    private suspend fun deviceDetail(kind: String, id: String): DetailData? =
        backend?.takeIf { onDevice(id) }?.let { onlineDetail(it, kind, id) }?.let { it.copy(tracks = it.tracks.mapNotNull(::withoutConnection)) }

    private fun cachedSongs(): List<Song> = cachedSongsProvider().map { song ->
        song.copy(id = "cached:${song.streamUrl.substringAfter("://")}",
            playbackSource = song.playbackSource?.let { it.copy(songId = it.songId ?: song.id) })
    }

    // downloads from liked songs, or of songs liked anywhere before they were saved
    private suspend fun offlineLiked(view: String?): List<Song> {
        val selected = likedNamespaces(view)
        val saved = offlineSongs(view).filter { song ->
            song.liked && (selected == null || song.id.substringBefore(MERGE_NAMESPACE_SEP) in selected ||
                song.playbackSource?.providerId?.let(::providerNamespace) in selected)
        }
        val own = deviceIn(view)?.takeIf { selected == null || it.sources.any { source -> mergeNamespace(source.session) in selected } }
        val likes = own?.let { device -> device.starredSongs().map { tag(it, device) } }.orEmpty() + saved
        return (backend as? MergedBackend)?.mergeLikedSongs(likes) ?: likes
    }

    private suspend fun offlineArtists(view: String?): List<Artist> {
        val saved = offlineSongs(view).filter { it.artistId.isNotBlank() }
            .groupBy { it.artistId }.map { (id, songs) -> Artist(id, songs.first().artist, songs.first().artworkUrl, 0) }
        val all = SearchResults(artists = deviceIn(view)?.allArtists().orEmpty() + saved)
        return (if (all.artists.size == saved.size) all else backend?.distinct(all) ?: all).artists.sortedBy { it.name }
    }

    private suspend fun offlinePlaylists(view: String?): List<Playlist> {
        val byId = downloadManager.downloads.value
        val saved = downloadManager.collections.value.filter { col ->
            col.kind == "playlist" && (col.trackIds.firstNotNullOfOrNull { byId[it] }?.let { inView(it, view) }
                ?: (view == null || view == ALL_LIBRARY_VIEW))
        }.map { Playlist(it.id, it.title, it.subtitle, downloadedCover(it), it.trackIds.size, accentArgbFor(it.id)) }
        return (deviceIn(view)?.let { own -> own.allPlaylists().map { covered(it, own) } }.orEmpty() + saved).distinctBy { it.id }
    }

    private suspend fun offlineAlbums(view: String? = null): List<Album> {
        val saved = offlineSongs(view).filter { it.albumId.isNotBlank() }
            .groupBy { it.playbackSource?.providerId to it.albumId }.map { (_, songs) ->
                val first = songs.first()
                Album(first.playbackSource?.albumId ?: first.albumId, first.album, first.artist, first.artworkUrl, songs.maxOf { it.year }, songs.size,
                    releaseType = first.spokenPart?.let { if (it.isPodcast) "Podcast" else "Audiobook" }.orEmpty(),
                    durationSec = songs.sumOf { it.durationSec })
            }
        val all = SearchResults(albums = deviceIn(view)?.allAlbums().orEmpty().map { artwork(it) } + saved)
        return (if (all.albums.size == saved.size) all else backend?.distinct(all) ?: all).albums.sortedBy { it.title }
    }

    private fun fileUri(path: String): String = if (path.isBlank()) "" else downloadManager.fileUri(path)

    private fun downloadedCover(collection: DownloadedCollection): String =
        (if (collection.kind == "playlist") playlistCovers?.url(coverKey(collection)) else null) ?: fileUri(collection.coverPath)

    // a downloaded playlist has a copy of its cover. [stays] is a change on this device only, [worn] the picture it had here before
    private suspend fun refreshDownloadedCover(id: String, key: String, image: CoverImage?, stays: Boolean, worn: CoverImage?) {
        val saved = downloadManager.collections.value.filter { it.kind == "playlist" && coverKey(it) == key }.filter { copy ->
            // the source's own cover is still right then, but a plex login that is gone can't find the one kept here
            !stays || image != null && coverSource(id)?.first?.session?.type == ServerType.PLEX || worn != null && withContext(Dispatchers.IO) {
                runCatching { java.io.File(copy.coverPath).readBytes().contentEquals(worn.jpeg) }.getOrDefault(false)
            }
        }.ifEmpty { return }
        val art = if (image != null) "" else attempt("") { sourceFor(id)?.let { onlineDetail(it, "playlist", id) }?.info?.artUrl.orEmpty() }
        withContext(Dispatchers.IO) { saved.forEach { downloadManager.changeCover(it, image?.jpeg, art) } }
    }

    fun downloadedLibrary(view: String? = null): DownloadedLibrary {
        val selected = DownloadSource.forView(view)
        val visible = visibleDownloads().filter { inView(it, view) && it.hasAudioFile() }
        val ids = visible.mapTo(HashSet()) { it.id }
        val collections = visibleCollections().filter { col ->
            selected == null || col.trackIds.any(ids::contains) ||
                col.trackIds.none(downloadManager.downloads.value::containsKey) && DownloadSource.of(null, col.serverId) == selected
        }
        val everywhere = downloadManager.downloads.value
        val colRows = collections.map { col ->
            val tracks = col.trackIds.distinct()
            DownloadRow(col.id, col.kind, col.title, col.subtitle, downloadedCover(col), accentArgbFor(col.id),
                saved = tracks.count { it in ids || everywhere[it]?.hasAudioFile() == true }, total = tracks.size)
        }
        val recordedTracks = collections.flatMap { it.trackIds }.toSet()
        val colIds = collections.map { it.id }.toSet()
        val inferred = visible
            .filter { it.id !in recordedTracks && it.albumId.isNotBlank() && it.albumId !in colIds }
            .groupBy { it.albumId }
            .map { (aid, songs) ->
                val f = songs.first()
                // opens only the tracks that were downloaded rather than the whole album
                DownloadRow(aid, DOWNLOADED_ALBUM, f.album.ifBlank { "Album" }, f.artist, fileUri(f.coverPath), accentArgbFor(aid))
            }
        val songs = visible.map { download ->
            // Older indexes have no download date; the audio file was written when the transfer finished.
            artwork(download.toSong(downloadManager.fileUri).copy(dateAddedSec = java.io.File(download.audioPath).lastModified() / 1000))
        }
        return DownloadedLibrary(songs.asReversed(), (colRows + inferred).sortedBy { it.title })
    }

    // every track downloaded on its own, also reachable through its album row
    private fun looseDownloads(collections: List<DownloadedCollection> = visibleCollections(), visible: List<DownloadedSong> = visibleDownloads()): List<DownloadedSong> {
        val recorded = collections.flatMap { it.trackIds }.toSet()
        return visible.filter { it.id !in recorded }
    }

    private fun downloadedAlbumTracks(albumId: String, collections: List<DownloadedCollection> = visibleCollections()): List<DownloadedSong> =
        looseDownloads(collections).filter { it.albumId == albumId }

    private suspend fun orderedDownloadedAlbum(tracks: List<DownloadedSong>, savedOrder: List<String> = emptyList()): List<Song> {
        val positions = savedOrder.withIndex().associate { it.value to it.index }
        val recovered = downloadManager.recoverAlbumPositions(tracks.filter { it.id !in positions })
        return tracks.map { artwork((recovered[it.id] ?: it).toSong(downloadManager.fileUri)) }
            .sortedWith(compareBy<Song> { positions[it.id] ?: Int.MAX_VALUE }
                .thenBy { it.discNumber.coerceAtLeast(1) }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy { it.title })
    }

    private suspend fun offlineAlbumTracks(id: String): List<Song> {
        val tracks = visibleDownloads().filter { it.albumId == id || it.playbackSource?.albumId == id }
        val first = tracks.firstOrNull() ?: return emptyList()
        val manifest = visibleCollections().firstOrNull { album ->
            album.kind == "album" && (album.id == first.albumId || album.id == id) &&
                when {
                    album.sourceProviderId != null && first.playbackSource?.providerId != null ->
                        album.sourceProviderId == first.playbackSource.providerId
                    !album.serverId.isNullOrBlank() && !first.serverId.isNullOrBlank() -> album.serverId == first.serverId
                    else -> true
                }
        }
        return orderedDownloadedAlbum(tracks, manifest?.trackIds.orEmpty())
    }

    private fun downloadedAlbums(): List<Album> = visibleDownloads()
        .filter { it.albumId.isNotBlank() }
        .groupBy { it.albumId }
        .map { (albumId, songs) ->
            val first = songs.first()
            Album(id = albumId, title = first.album.ifBlank { "Album" }, artist = first.artist, artworkUrl = first.toSong(downloadManager.fileUri).artworkUrl, year = songs.maxOf { it.year }, songCount = songs.size, durationSec = songs.sumOf { it.durationSec })
        }
        .sortedBy { it.title }

    val homeFeeds: List<HomeFeedChoice> get() = if (offline) offlineSources(::HomeFeedChoice) else backend?.homeFeeds.orEmpty()
    val localHome: HomeFeedChoice? get() = if (offline) null else backend?.localHome

    suspend fun playbackCandidates(song: Song): List<Song> = if (offline) emptyList() else backend?.playbackCandidates(song).orEmpty().map { artwork(it) }

    suspend fun sourceCopies(song: Song, playing: Song = song): List<SourceCopy> = if (offline) emptyList()
        else withContext(mapping) { backend?.sourceCopies(song, playing).orEmpty().map { it.copy(song = artwork(it.song)) } }
    val linksSongs: Boolean get() = !offline && backend?.linksSongs == true
    suspend fun songLinks(song: Song): List<SongLink> = if (!linksSongs) emptyList() else withContext(Dispatchers.IO) { backend?.songLinks(song).orEmpty() }
    // the link on the song's own source, without looking for the song on the others
    suspend fun ownLink(song: Song): String? = if (!linksSongs) null else withContext(Dispatchers.IO) { backend?.songLink(song) }
    // a mix aurora saved under one catalogue exists only in the app
    fun linksCollection(kind: String, id: String): Boolean =
        !offline && (kind == "album" || kind == "playlist") && !id.startsWith(LOCAL_PLAYLIST_PREFIX) && backend?.linksCollection(kind, id) == true
    suspend fun collectionLinks(kind: String, id: String): List<SongLink> =
        if (!linksCollection(kind, id)) emptyList() else withContext(Dispatchers.IO) { backend?.collectionLinks(kind, id).orEmpty() }

    suspend fun searchOwnSource(song: Song, query: String): List<Song> = withContext(mapping) {
        val source = backend?.takeUnless { offline } ?: return@withContext emptyList()
        source.searchOwnSource(song, query).map { tag(it, source) }
    }

    suspend fun home(feed: String = "library"): HomeData = withContext(mapping) {
        if (offline) {
            val albums = offlineAlbums(feed)
            val saved = HomeData(newReleases = albums, recentlyPlayed = albums, starred = offlineSongs(feed))
            val own = deviceIn(feed) ?: return@withContext saved
            val shelves = tagHome(own.home(), own)
            return@withContext shelves.copy(newReleases = shelves.newReleases.ifEmpty { albums }, recentlyPlayed = albums.filterNot { onDevice(it.id) },
                starred = shelves.starred + saved.starred)
        }
        val source = backend ?: return@withContext HomeData()
        tagHome(source.home(feed), source)
    }

    // home as its sources answer; the last emission is what home() returns
    fun homeUpdates(feed: String = "library"): Flow<HomeData> = flow {
        val source = backend
        if (offline || source !is MergedBackend) emit(home(feed))
        else source.homeUpdates(feed).collect { emit(tagHome(it, source)) }
    }.flowOn(mapping)

    // home's starred row is capped for display; playing it asks for the whole list
    suspend fun homeStarred(feed: String = "library"): List<Song> =
        if (offline) withContext(mapping) { deviceIn(feed)?.let { own -> own.starredSongs().map { tag(it, own) } }.orEmpty() + offlineSongs(feed) }
        else sourceSongs(feed) { it.starredSongs() }

    /** Explore reads every source there is, so all it needs is a library to start from and a connection. */
    val canExplore: Boolean get() = !offline && backend != null && !spokenOnly

    // what a source outside the library lists, dressed like the library's own
    internal fun filed(song: Song, source: MediaBackend): Song = tag(song, source)
    internal fun filed(album: Album): Album = artwork(album)
    internal fun filed(playlist: Playlist, source: MediaBackend): Playlist = covered(playlist, source)
    internal fun filed(shelves: HomeData, source: MediaBackend): HomeData = tagHome(shelves, source)

    suspend fun canMirrorPlays(): Boolean = !offline && backend?.canMirrorPlays() == true

    suspend fun related(song: Song): HomeData = withContext(mapping) {
        val source = backend?.takeIf { !offline && song.id.isNotEmpty() } ?: return@withContext HomeData()
        tagHome(source.related(song), source)
    }

    suspend fun homePage(continuation: String, feed: String = "library"): HomeData = withContext(mapping) {
        if (offline) return@withContext HomeData()
        val source = backend ?: return@withContext HomeData()
        tagHome(source.homePage(feed, continuation), source)
    }

    private fun tagHome(data: HomeData, source: MediaBackend) = data.copy(
        newReleases = data.newReleases.map { artwork(it) },
        recentlyPlayed = data.recentlyPlayed.map { artwork(it) },
        mostPlayed = data.mostPlayed.map { artwork(it) },
        random = data.random.map { artwork(it) },
        starred = data.starred.map { tag(it, source) },
        sections = data.sections.map { section -> section.copy(items = section.items.map {
            when (it) {
                is HomeFeedItem.Track -> HomeFeedItem.Track(tag(it.song, source))
                is HomeFeedItem.Record -> HomeFeedItem.Record(artwork(it.album))
                is HomeFeedItem.Collection -> HomeFeedItem.Collection(covered(it.playlist, source))
                else -> it
            }
        }) },
        playlists = data.playlists.map { covered(it, source) },
    )

    suspend fun allAlbums(view: String? = null): List<Album> = withContext(mapping) {
        if (offline) offlineAlbums(view) else viewOf(view)?.allAlbums().orEmpty().map { artwork(it) }
    }

    suspend fun allArtists(view: String? = null): List<Artist> = withContext(mapping) {
        if (offline) offlineArtists(view) else viewOf(view)?.allArtists().orEmpty()
    }

    suspend fun allPlaylists(view: String? = null): List<Playlist> = withContext(mapping) {
        if (offline) offlinePlaylists(view)
        else viewOf(view)?.allPlaylists().orEmpty().map { covered(it, backend) } + if (view == null || view == ALL_LIBRARY_VIEW) savedMixes() else emptyList()
    }

    // a merged or on-device library lists aurora's playlists through its local source already
    private fun keepsOwn(source: MediaBackend) = source is MergedBackend || source.acceptsForeignTracks

    private fun ownPrefix(source: MediaBackend): String? = runCatching { mergeNamespace(source.session) + MERGE_NAMESPACE_SEP }.getOrNull()

    // a saved mix as a source on its own sees it: the tracks filed under its namespace, by their own ids
    private fun ownTracks(playlist: LocalPlaylist, source: MediaBackend): List<Song> {
        val prefix = ownPrefix(source) ?: return emptyList()
        val saved = playlist.foreign.orEmpty().associateBy { it.id }
        return playlist.trackIds.orEmpty().mapNotNull { id ->
            val song = saved[id]?.toSong() ?: return@mapNotNull null
            if (id.startsWith(prefix)) tag(source.refreshed(song.copy(id = id.removePrefix(prefix))), source)
            else if (playlist.home == prefix) outside(id)?.let { tag(song, it) } else null
        }
    }

    private fun savedMix(kind: String, id: String): LocalPlaylist? {
        if (kind != "playlist" || !id.startsWith(LOCAL_PLAYLIST_PREFIX) || backend?.let(::keepsOwn) != false) return null
        return ownPlaylists?.playlist(id)?.takeIf { it.origin == ORIGIN_MIX }
    }

    private fun savedMixes(): List<Playlist> {
        val source = backend?.takeUnless(::keepsOwn) ?: return emptyList()
        return ownPlaylists?.playlists().orEmpty().filter { it.origin == ORIGIN_MIX }.mapNotNull { p ->
            val tracks = ownTracks(p, source).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Playlist(p.id, p.title.orEmpty(), p.subtitle.orEmpty().ifBlank { "${tracks.size} song${if (tracks.size == 1) "" else "s"}" },
                tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty(), tracks.size, accentArgbFor(p.id)).let { covered(it, source) }
        }
    }

    suspend fun allSongs(): List<Song> = withContext(mapping) {
        if (offline) offlineLibrary() else sourceSongs { it.allSongs() }
    }

    suspend fun librarySongs(limit: Int = 2000): List<Song> = withContext(mapping) {
        if (offline) offlineLibrary() else sourceSongs { it.librarySongs(limit) }
    }

    suspend fun songsPage(offset: Int, count: Int = 100, view: String? = null): List<Song> = withContext(mapping) {
        if (offline) offlineLibrary(view).drop(offset).take(count) else sourceSongs(view) { it.songsPage(offset, count) }
    }

    suspend fun allLibrarySongs(cap: Int = 10000, pageSize: Int = 200, view: String? = null): List<Song> = walkLibrary(cap, pageSize, view).songs

    // a merged library matches its sources page by page only, so copies of a song on different pages are still in there
    private fun oneOfEach(source: MediaBackend, songs: List<Song>): List<Song> = source.distinct(SearchResults(songs)).songs

    /** What a library brings behind a queue of its first songs: the [more] that aren't there yet, and the [order] of all, by the ids they have in the queue. */
    class Following(val more: List<Song>, val order: List<String>)

    // a song can be there under an id the library doesn't list: another source's copy, or a download from before the sources were merged
    suspend fun following(queued: List<Song>, library: List<Song>): Following = withContext(mapping) {
        val listed = library.mapTo(HashSet()) { it.id }
        val ids = queued.mapTo(HashSet()) { it.id }
        val others = queued.filter { it.id !in listed }.groupBy { TrackMatch.key(it.artist, it.title) }
        val merged = ((backend as? MergedBackend)?.sources?.size ?: 0) > 1
        val songs = library.filter { it.id.isNotEmpty() }
        val copies = HashMap<String, String>()
        if (others.isNotEmpty()) songs.filter { it.id !in ids }.groupBy { TrackMatch.key(it.artist, it.title) }.forEach { (key, versions) ->
            copies += nearest(others[key] ?: return@forEach, versions, merged)
        }
        val more = songs.filter { it.id !in ids && it.id !in copies }
        Following(more, songs.map { copies[it.id] ?: it.id })
    }

    // which of these [versions] each queued copy is, the ones nearest in length first
    private fun nearest(queued: List<Song>, versions: List<Song>, merged: Boolean): Map<String, String> {
        val apart = queued.flatMap { copy ->
            versions.mapNotNull { song ->
                val seconds = if (stripMergeNamespace(copy.id) == stripMergeNamespace(song.id)) -1 else abs(copy.durationSec - song.durationSec)
                Triple(copy.id, song.id, seconds).takeIf { seconds < 0 || merged && seconds <= TrackMatch.DURATION_TOLERANCE_SEC }
            }
        }
        val copies = HashMap<String, String>()
        apart.sortedBy { it.third }.forEach { (copy, song) -> if (song !in copies && copy !in copies.values) copies[song] = copy }
        return copies
    }

    // walks the whole library via the paging path (guaranteed to traverse every source, unlike a
    // one-shot request which some servers cap). deduped, capped so a pathological library can't run away.
    suspend fun walkLibrary(cap: Int = 10000, pageSize: Int = 200, view: String? = null, from: Int = 0): LibraryWalk = withContext(mapping) {
        if (offline) return@withContext LibraryWalk(offlineLibrary(view).drop(from))
        val b = viewOf(view) ?: return@withContext LibraryWalk(emptyList())
        val out = LinkedHashMap<String, Song>()
        var offset = from
        while (out.size < cap) {
            val chunk = readPage(b, offset, pageSize) ?: return@withContext LibraryWalk(oneOfEach(b, out.values.toList()), offset, failed = true)
            val before = out.size
            for (s in chunk) if (s.id.isNotEmpty()) out.putIfAbsent(s.id, tag(s, b))
            if (out.size == before) return@withContext LibraryWalk(oneOfEach(b, out.values.toList())) // malformed servers that ignore paging must not loop forever
            offset += pageSize
        }
        LibraryWalk(oneOfEach(b, out.values.toList()), offset)
    }

    private var rulesLibrary: Triple<Any, Long, List<Song>>? = null

    // several smart playlists are often opened one after the other, so what was just read serves them all
    private suspend fun rulesLibrary(): List<Song> {
        val key = searchLibraryKey
        rulesLibrary?.let { (of, at, songs) -> if (of == key && System.currentTimeMillis() - at < RULES_LIBRARY_MS) return songs }
        val walk = walkLibrary(cap = 50_000, pageSize = 500)
        if (!walk.failed) rulesLibrary = Triple(key, System.currentTimeMillis(), walk.songs)
        return walk.songs
    }

    // null when the page can't be read. an empty one is only the end when a source that can be reached says so twice
    private suspend fun readPage(source: MediaBackend, offset: Int, count: Int): List<Song>? {
        repeat(PAGE_TRIES) { failures ->
            delay(PAGE_RETRY_MS * failures)
            val page = tryLoad { source.songsPage(offset, count) }.getOrNull()
            if (!page.isNullOrEmpty()) return page
            if (page != null && canReach(source)) tryLoad { source.songsPage(offset, count) }.getOrNull()?.let { return it }
        }
        return null
    }

    /** Every song, once where merged sources share it. Fails when none of them can be read. */
    suspend fun wholeLibrary(): List<Song> =
        // the walk passes over what it can't read, so when it finds nothing the plain request says why
        allLibrarySongs(cap = Int.MAX_VALUE, pageSize = 500).ifEmpty { librarySongs(500) }

    suspend fun starredSongs(): List<Song> = if (offline) withContext(mapping) { offlineLiked(null) } else sourceSongs { it.starredSongs() }

    /** In a merged library only what is there after [limitMs], unless that is nothing yet. */
    suspend fun starredSongs(limitMs: Long): List<Song> = sourceSongs { (it as? MergedBackend)?.starredSongs(limitMs) ?: it.starredSongs() }

    suspend fun starredCount(view: String? = null): Int = withContext(mapping) {
        if (offline) offlineLiked(view).size else (viewOf(view)?.starredCount() ?: 0)
    }

    suspend fun starredIds(): Set<String> = withContext(mapping) { backend?.starredIds() ?: emptySet() }

    suspend fun likeSources(): List<MediaBackend> = if (offline) emptyList() else likeSourcesProvider()
    // the merged library's own sources; a single backend has none to pick between
    val mergedSources: List<MediaBackend> get() = if (offline) emptyList() else (backend as? MergedBackend)?.sources.orEmpty()
    val activeSession: Session? get() = backend?.session

    suspend fun followedArtists(): List<Artist> = if (offline) emptyList() else backend?.followedArtists().orEmpty()
    suspend fun setFollowed(artistId: String, followed: Boolean): Boolean = !offline && backend?.setFollowed(artistId, followed) == true

    // the account an artist belongs to, and the service's name when that service keeps the follow
    suspend fun followPlace(artistId: String): FollowPlace? {
        val b = backend?.takeUnless { offline || artistId.isEmpty() } ?: return null
        val (source, raw) = (b as? MergedBackend)?.let { it.sourceOf(artistId) ?: return null } ?: (b to artistId)
        val server = attempt(false) { b.followsOnServer(artistId) }
        val session = source.session
        return FollowPlace(mergeNamespace(session), session.type, session.isGuest, raw, session.typeLabel.takeIf { server })
    }

    // every account in this library by merge namespace, with how its ids are written here
    fun followAccounts(): Map<String, (String) -> String> {
        val b = backend?.takeUnless { offline } ?: return emptyMap()
        val merged = b as? MergedBackend ?: return mapOf(mergeNamespace(b.session) to { id: String -> id })
        return merged.sources.map { mergeNamespace(it.session) }.associateWith { ns -> { id: String -> "$ns$MERGE_NAMESPACE_SEP$id" } }
    }

    fun supportsCanvas(song: Song): Boolean = !offline && backend?.supportsCanvas(song) == true
    suspend fun canvasUrl(song: Song): String? = if (offline) null else backend?.canvasUrl(song)

    fun commentSources(song: Song): List<ServerType> = if (offline) emptyList() else backend?.commentSources(song).orEmpty()
    fun canPostComments(song: Song, source: ServerType): Boolean = !offline && backend?.canPostComments(song, source) == true
    fun canLikeComments(song: Song, source: ServerType): Boolean = !offline && backend?.canLikeComments(song, source) == true

    fun supportsReposts(id: String): Boolean = !offline && backendSongId(id)?.let { backend?.supportsReposts(it) } == true
    suspend fun isReposted(id: String): Boolean = supportsReposts(id) && backend?.isReposted(backendSongId(id) ?: id) == true
    suspend fun setReposted(id: String, reposted: Boolean): Boolean =
        supportsReposts(id) && backend?.setReposted(backendSongId(id) ?: id, reposted) == true

    // guest sources hide likes, playlist edits and their personal library
    fun canLike(id: String): Boolean = id.isNotEmpty() && !id.startsWith(com.aurora.music.ai.DJ_SPEECH_PREFIX) && sourceFor(id)?.signedIn(backendSongId(id) ?: id) != false
    // a guest catalogue keeps song likes on this device, so the heart still shows for its songs
    fun likesLocally(id: String): Boolean = !offline && id.isNotEmpty() && backend?.likesLocally(backendSongId(id) ?: id) == true
    fun canLikeSong(id: String): Boolean = keptByAurora(id) || canLike(id) || likesLocally(id)
    fun signedIn(view: String? = null): Boolean {
        val source = viewOf(view)
        if (view == ALL_LIBRARY_VIEW) {
            if (offline) return true
            if (source is MergedBackend) return source.sources.any { it.signedIn }
        }
        return source?.signedIn != false
    }
    fun sourceType(song: Song): ServerType? = backend?.sourceType(song)
    suspend fun comments(song: Song, source: ServerType, page: Any? = null): com.aurora.music.data.CommentPage? =
        if (offline) null else backend?.comments(song, source, page)
    suspend fun postComment(song: Song, source: ServerType, body: String, timestampMs: Long): com.aurora.music.model.TrackComment? =
        if (offline || body.isBlank()) null else backend?.postComment(song, source, body.trim(), timestampMs)
    suspend fun likeComment(song: Song, source: ServerType, commentId: String, liked: Boolean): Boolean =
        !offline && backend?.likeComment(song, source, commentId, liked) == true

    // the likes ledger knows the songs of accounts outside the library
    suspend fun likedSongIds(ids: List<String>): Set<String> =
        if (offline) emptySet() else withContext(mapping) {
            ids.filter { MERGE_NAMESPACE_SEP !in it || outside(it) == null }.takeIf { it.isNotEmpty() }?.let { backend?.likedSongIds(it) }.orEmpty()
        }

    // right after a switch the previous account's library may still be the one that answers
    suspend fun profileImageUrl(account: Session): String =
        if (offline) "" else backend?.takeIf { it.session.accountKey() == account.accountKey() }?.profileImageUrl().orEmpty()

    suspend fun songFor(id: String): Song? = withContext(mapping) {
        if (isImportedSongId(id)) return@withContext null
        val source = backend
        downloadManager.get(id)?.let { download ->
            val song = download.toSong(downloadManager.fileUri)
            val storedProvider = download.playbackSource?.providerId
            val requestedProvider = source?.playbackSourceIdentity(song.copy(playbackSource = null, streamUrl = ""))?.providerId
            val sameSource = if (storedProvider != null) storedProvider == requestedProvider
                else !download.serverId.isNullOrBlank() && download.serverId == source?.session?.server
            if (everyDownload || sameSource) return@withContext artwork(song)
        }
        if (offline) return@withContext (offlineSongs() + cachedSongs()).firstOrNull { it.id == id }
            ?: source?.takeIf { onDevice(id) }?.let { own -> own.songFor(id)?.let { tag(it, own) } }
        if (source == null) return@withContext null
        val owner = sourceFor(id) ?: source
        owner.songFor(id)?.let { tag(it, owner) }
    }

    // for a song that is about to be looked up
    suspend fun withServerIds(subject: RatingSubject): RatingSubject {
        if (offline || subject.kind != RatingKind.SONG || subject.itemId.isEmpty() || subject.mbid.isNotEmpty() || subject.partId.isNotEmpty()) return subject
        val id = backendSongId(subject.itemId) ?: return subject
        val song = tryLoad { withTimeoutOrNull(IDS_MS) { sourceFor(id)?.songWithIds(id) } }.getOrNull() ?: return subject
        // a queue outlives its account, and another server can have a different song under the same id
        if (song.title != subject.title || song.artist != subject.artist) return subject
        return subject.copy(mbid = song.mbid, partId = song.trackMbid)
    }

    /**
     * Songs as another device knows them, looked up here; null for one that isn't. One library can be merged and the other a single source,
     * and the same server can have another address there, so ids that name no source of this one are tried with each.
     * Without their servers all downloads count, under the id each had in the library it was saved from.
     */
    suspend fun songsFrom(elsewhere: List<Song>): List<Song?> {
        val merged = backend as? MergedBackend
        val found: MutableMap<String, Song> = ConcurrentHashMap()
        if (everyDownload) {
            val saved = withContext(mapping) { (offlineSongs() + cachedSongs()).groupBy { stripMergeNamespace(it.id) } }
            elsewhere.forEach { song ->
                val copies = saved[stripMergeNamespace(song.id)].orEmpty().sortedByDescending { it.id == song.id }
                // in a merged library an id without its source can be another server's song
                val own = copies.firstOrNull { isSong(it, song) } ?: copies.firstOrNull { it.id == song.id && (merged == null || MERGE_NAMESPACE_SEP in it.id) }
                if (own != null) found[song.id] = own
            }
        }
        val wanted = elsewhere.filter { it.id !in found }.distinctBy { it.id }
        // every device numbers its own files itself
        val device = if (merged != null) deviceIn(null)?.sources?.firstOrNull() else backend?.takeIf { it.session.type == ServerType.LOCAL }
        // the device that asks gives up in the end, so a server that doesn't answer costs only its own songs
        withTimeoutOrNull(FIND_MS) {
            // what came from one source over there comes from one source here
            wanted.groupBy { it.id.substringBefore(MERGE_NAMESPACE_SEP, "") }.forEach { (source, songs) ->
                launch {
                    val id = songs[0].id
                    when {
                        merged == null -> Lookup(found, if (source.isEmpty()) null else "", sure = source.isEmpty() && device == null).find(songs)
                        merged.holds(id) -> Lookup(found, null, sure = !onDevice(id)).find(songs)
                        else -> firstWith(songs, merged.sourceViews.map { Lookup(found, "$it$MERGE_NAMESPACE_SEP", sure = false) })?.find(songs)
                    }
                }
            }
        }
        // and so does every server, which shows when most songs of a list are others here
        val plain = if (merged != null || backend?.session?.type?.isCatalogue != false) emptyList()
            else wanted.filter { MERGE_NAMESPACE_SEP !in it.id && it.id in found }
        val others = plain.filterNot { isSong(found.getValue(it.id), it) }
        if (plain.size > 2 && others.size * 2 > plain.size) others.forEach { found.remove(it.id) }
        if (device != null) wanted.filter { it.id !in found }.forEach { song ->
            val file = withContext(mapping) { findTwin(device, song) } ?: return@forEach
            songFor(if (merged != null) file.inNamespace(device.session).id else file.id)?.let { found[song.id] = it }
        }
        return elsewhere.map { found[it.id] }
    }

    // one source, asked for eight songs at a time: under their own ids, or under those it would have with this [prefix].
    // when [sure] is false they can be other songs
    private inner class Lookup(private val found: MutableMap<String, Song>, private val prefix: String?, private val sure: Boolean) {
        private val gate = Semaphore(8)

        suspend fun find(songs: List<Song>) = coroutineScope {
            val left = songs.filter { it.id !in found }
            val first = async { any(left.take(8)) }
            val quick = withTimeoutOrNull(PROBE_MS) { first.await() } != null
            // one that keeps us waiting for nothing isn't there
            if (first.await() || quick) any(left.drop(8))
        }

        suspend fun any(songs: List<Song>): Boolean = coroutineScope {
            songs.map { song ->
                async {
                    val id = prefix?.let { it + stripMergeNamespace(song.id) } ?: song.id
                    val own = gate.withPermit { tryLoad { songFor(id) }.getOrNull() }?.takeIf { sure || isSong(it, song) }
                    own?.let { found[song.id] = it } != null
                }
            }.awaitAll().any { it }
        }
    }

    // the source that has some of these songs has the others too
    private suspend fun firstWith(songs: List<Song>, sources: List<Lookup>): Lookup? = coroutineScope {
        val some = songs.chunked((songs.size + 7) / 8) { it[0] }
        val asked = sources.map { it to async(start = CoroutineStart.LAZY) { it.any(some) } }
        suspend fun first() = asked.firstOrNull { (_, any) -> withTimeoutOrNull(PROBE_MS) { any.await() } == true }?.first
        // one that is slow to start can still have them when no other does
        (first() ?: first()).also { coroutineContext.cancelChildren() }
    }

    private fun isSong(found: Song, wanted: Song) = found.title.equals(wanted.title, true) || sameRecording(wanted, found)

    // the same recording on the active source, for a song known only by name or from a source that isn't active now
    suspend fun findOnActive(song: Song): Song? = withContext(mapping) {
        val source = backend?.takeUnless { offline } ?: return@withContext null
        findTwin(source, song)?.let { tag(it, source) }
    }

    val searchSources: List<SearchSourceChoice> get() = if (offline) emptyList() else backend?.searchSources.orEmpty()

    suspend fun enrichSearchDurations(results: SearchResults): SearchResults = kotlinx.coroutines.coroutineScope {
        val source = backend ?: return@coroutineScope results
        if (offline) return@coroutineScope results
        val gate = kotlinx.coroutines.sync.Semaphore(4)
        val durations = results.songs.filter { it.durationSec <= 0 }.distinctBy { it.id }.take(20).map { song ->
            async {
                gate.acquire()
                try {
                    val duration = kotlinx.coroutines.withTimeoutOrNull(4_000) { source.songFor(song.id)?.durationSec } ?: 0
                    song.id to duration
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { song.id to 0 }
                finally { gate.release() }
            }
        }.awaitAll().toMap()
        results.copy(songs = results.songs.map { song ->
            durations[song.id]?.takeIf { it > 0 }?.let { song.copy(durationSec = it) } ?: song
        })
    }

    // the streaming catalogue a search source asks, or null when it looks through your own library
    fun searchedCatalogue(sourceId: String): ServerType? = if (offline) null else backend?.catalogueSearched(sourceId)

    // changes when what [searchLibrary] would read comes from somewhere else
    val searchLibraryKey: Any get() = if (offline) Triple(downloadManager.downloads.value, downloadManager.collections.value, backend) else backend ?: Unit

    private val searchedView: String? get() = LOCAL_HOME_FEED.takeIf { !offline && backend is MergedBackend }

    // your own library, without the catalogues merged beside it, for searching in memory
    suspend fun searchLibrary(cap: Int = 50_000): SearchResults = kotlinx.coroutines.coroutineScope {
        val view = searchedView
        val albums = async { attempt(emptyList()) { allAlbums(view) } }
        val artists = async { attempt(emptyList()) { allArtists(view) } }
        val playlists = async { attempt(emptyList()) { allPlaylists(view) } }
        val found = SearchResults(allLibrarySongs(cap, 500, view), albums.await(), artists.await(), playlists.await())
        // pages are only merged one by one, so a song two sources share can be in there twice
        if (offline) found else withContext(mapping) { viewOf(view)?.distinct(found) ?: found }
    }

    suspend fun searchPlaylists(): List<Playlist> = attempt(emptyList()) { allPlaylists(searchedView) }

    // one entry for what several merged sources have
    fun distinct(results: SearchResults): SearchResults = if (offline) results else backend?.distinct(results) ?: results

    /** [song] from a library read earlier, with the address it would get now: the quality limit and the copies on this device change under it. */
    fun withCurrentAddress(song: Song, maxBitrate: Int): Song {
        val source = backend?.takeUnless { offline } ?: return song
        // a copy on this device says nothing about the quality the server has
        val original = maxBitrate == 0 || song.streamUrl.startsWith("http") && song.bitrateKbps in 1..maxBitrate
        val address = source.streamUrl(song.id, maxBitrate, original)
        // files and catalogues have only the one
        if (!address.startsWith("http")) return song
        val found = song.copy(streamUrl = address, playbackSource = null)
        // with its own server, as another one can have a download of a different song under the same id
        val streamed = found.copy(playbackSource = source.playbackSourceIdentity(found))
        val now = localPlaybackCopy(streamed.copy(id = stripMergeNamespace(song.id))) ?: streamed
        return if (now.streamUrl == song.streamUrl) song else now.copy(id = song.id, playbackSource = identity(now.copy(id = song.id), source))
    }

    suspend fun search(query: String): SearchResults = search(query, "discovery")

    suspend fun search(query: String, sourceId: String): SearchResults = withContext(mapping) {
        if (offline) {
            if (sourceId == SOUNDCLOUD_LONG_FORM) return@withContext SearchResults()
            val q = query.trim()
            val songs = offlineSongs().filter { it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true) }
            val albums = downloadedAlbums().filter { it.title.contains(q, true) || it.artist.contains(q, true) }
            val saved = SearchResults(songs = songs, albums = albums, artists = emptyList())
            val own = deviceIn(null) ?: return@withContext saved
            val found = own.search(query, "library")
            val both = found.copy(playlists = found.playlists.map { covered(it, own) }, songs = found.songs.map { tag(it, own) } + songs, albums = found.albums.map { artwork(it) } + albums)
            return@withContext backend?.distinct(both) ?: both
        }
        val source = backend ?: return@withContext SearchResults()
        val started = System.nanoTime()
        source.search(query, sourceId).also { found ->
            Diagnostics.action { "searched ${AppLog.name(query)} (${query.length} letters) in $sourceId: ${found.songs.size} songs, ${found.albums.size} albums, " +
                "${found.artists.size} artists, ${found.playlists.size} playlists in ${(System.nanoTime() - started) / 1_000_000} ms" }
        }.let { it.copy(songs = it.songs.map { song -> tag(song, source) }, albums = it.albums.map { album -> artwork(album) },
            playlists = it.playlists.map { list -> covered(list, source) }) }
    }

    suspend fun scrobble(id: String) {
        if (offline) return
        sourceFor(id)?.scrobble(backendSongId(id) ?: return)
    }

    fun playbackReportTarget(song: Song): PlaybackReportTarget? {
        if (song.isRadio() || song.isPodcast() || song.id.startsWith("aurora-mix:")) return null
        // where a book was left is worth telling later
        if (offline && (song.spokenPart == null || unsentPlaces == null)) return null
        val source = sourceFor(song.id) ?: return null
        val original = if (song.id.startsWith("cached:")) {
            cachedSongsProvider().singleOrNull { "cached:${it.streamUrl.substringAfter("://")}" == song.id }
                ?: song.takeIf { it.playbackSource?.songId != null } ?: return null
        } else song
        val target = source.playbackReportTarget(original) ?: return null
        return if (original.spokenPart == null) target else unsentPlaces?.keeping(target, original, offlineProvider) ?: target
    }

    /** [part] with the place its server has for it now. A queue or a download still has the one from back then. */
    suspend fun spokenPlace(songId: String, part: com.aurora.music.model.SpokenPart): com.aurora.music.model.SpokenPart? = withContext(mapping) {
        if (offlineProvider()) null else backendSongId(songId)?.let { backend?.spokenPlace(it, part) }
    }

    private fun backendSongId(id: String): String? {
        if (!id.startsWith("cached:")) return id
        val cached = cachedSongsProvider().singleOrNull { "cached:${it.streamUrl.substringAfter("://")}" == id } ?: return null
        val provider = cached.playbackSource?.providerId ?: return null
        if (backend?.playbackSourceIdentity(cached)?.providerId != provider) return null
        return cached.id
    }

    suspend fun internetRadioStations(): List<RadioStation> =
        if (offline) emptyList() else backend?.internetRadioStations().orEmpty()

    suspend fun radio(seedId: String): List<Song> {
        if (offline) return emptyList()
        val id = radioSeedId(seedId) ?: return emptyList()
        val source = sourceFor(id) ?: return emptyList()
        return withContext(mapping) { source.radio(id).map { tag(it, source) } }
    }

    suspend fun autoplayAlternatives(seeds: List<Song>, accepts: (Song) -> Boolean): List<Song> {
        if (offline) return emptyList()
        return sourceSongs { source ->
            val ids = seeds.mapNotNull { radioSeedId(it.id) }
                .filter { source is MergedBackend || MERGE_NAMESPACE_SEP !in it }.distinct()
            if (ids.isEmpty()) emptyList() else source.autoplayAlternatives(ids, accepts)
        }
    }

    fun prefersServerRadio(seedId: String): Boolean {
        if (offline) return false
        val id = radioSeedId(seedId) ?: return false
        return sourceFor(id)?.prefersServerRadio(id) == true
    }

    // a song filed under a source's merge namespace (from an imported playlist, say) goes back to that
    // source by its own id once the source plays on its own; a merged library routes the prefix itself
    private fun radioSeedId(seedId: String): String? {
        val id = backendSongId(seedId) ?: return null
        val source = backend ?: return id
        if (source is MergedBackend || MERGE_NAMESPACE_SEP !in id) return id
        val own = mergeNamespace(source.session) + MERGE_NAMESPACE_SEP
        return if (id.startsWith(own)) id.removePrefix(own) else id
    }

    // a library view creates in that library's own account, or in the self-hosted one picked from its targets
    suspend fun createPlaylist(name: String, view: String? = null, description: String = "", target: String? = null): Boolean {
        val source = viewOf(view) ?: return false
        val id = (if (target != null) source.createPlaylistIn(target, name) else source.createPlaylistWithId(name)) ?: return false
        if (description.isNotBlank() && !source.updatePlaylist(id, null, description)) {
            com.aurora.music.util.AppLog.w("Playlists", "created $id but its description was not saved")
        }
        Diagnostics.action { "made a playlist in ${source.session.type}" }
        playlistChangeEvents.tryEmit(id)
        return true
    }

    fun playlistTargets(view: String? = null): List<PlaylistTarget> = if (offline) emptyList() else viewOf(view)?.playlistTargets.orEmpty()

    private val playlistDeletionEvents = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 16)
    val playlistDeletions: kotlinx.coroutines.flow.Flow<String> = playlistDeletionEvents
    private val playlistChangeEvents = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 16)
    val playlistChanges: kotlinx.coroutines.flow.Flow<String> = playlistChangeEvents
    // the ids of playlists that came from another device, for a page that has one of them open
    val copiedPlaylists = kotlinx.coroutines.flow.MutableSharedFlow<Set<String>>(extraBufferCapacity = 4)

    fun playlistEditor(song: Song): PlaylistMembershipEditor? {
        if (offline) return null
        val source = playlistHome(song.id) ?: return null
        val id = backendSongId(song.id) ?: return null
        // a guest on its own has no playlists; merged, its songs still go in local ones
        val foreign = lentTo(source, id)
        if (!foreign && !source.signedIn(id) && source.libraryViews.isEmpty()) return null
        val expectedProvider = source.playbackSourceIdentity(song.copy(id = id, playbackSource = null, streamUrl = ""))?.providerId
        if (!foreign && song.playbackSource?.providerId != null && song.playbackSource.providerId != expectedProvider) return null
        return PlaylistMembershipEditor(source, id, song.copy(id = id), isActive = { !offline && playlistHome(song.id) === source },
            onChanged = { playlistChangeEvents.tryEmit(it) }, dressed = { covered(it, source) })
    }

    // a merged library has aurora's own playlists, which keep songs of any source
    private fun lentTo(source: MediaBackend, id: String) = source === backend && source is MergedBackend && MERGE_NAMESPACE_SEP in id && outside(id) != null

    // where a song can be put in a playlist: this library, or the account it came from
    private fun playlistHome(id: String): MediaBackend? {
        val source = sourceFor(id)
        return if (source === backend || backend is MergedBackend) backend else source?.takeIf { it.signedIn(id) }
    }

    /** For adding several songs at once; null when none of them can go in a playlist right now. */
    fun playlistEditor(songs: List<Song>): PlaylistSongsEditor? {
        if (offline) return null
        val source = backend ?: return null
        val own = songs.mapNotNull { song ->
            val id = backendSongId(song.id) ?: return@mapNotNull null
            val foreign = lentTo(source, id)
            if (!foreign && !source.signedIn(id) && source.libraryViews.isEmpty()) return@mapNotNull null
            val provider = song.playbackSource?.providerId
            if (!foreign && provider != null && provider != source.playbackSourceIdentity(song.copy(id = id, playbackSource = null, streamUrl = ""))?.providerId) return@mapNotNull null
            song.copy(id = id)
        }.distinctBy { it.id }
        if (own.isEmpty()) return null
        return PlaylistSongsEditor(source, own, skipped = songs.size - own.size, isActive = { !offline && backend === source },
            onChanged = { playlistChangeEvents.tryEmit(it) }, dressed = { covered(it, source) })
    }

    fun playlistAccepts(playlistId: String, song: Song): Boolean = backend?.playlistAccepts(playlistId, song.id) == true

    /** Adds to a playlist that is open; a saved mix lives with aurora, so its songs never go to the account. */
    suspend fun addSongsToPlaylist(playlistId: String, songs: List<Song>): Boolean {
        val source = backend ?: return false
        if (offline || songs.isEmpty()) return false
        val added = if (savedMix("playlist", playlistId) != null) {
            val filed = filedForMix(source, songs) ?: return false
            ownPlaylists?.addTracks(playlistId, filed.map { it.id }, filed.map { it.toSavedTrack() })
            true
        } else source.addSongsToPlaylist(playlistId, songs)
        Diagnostics.action { "add ${songs.size} songs to a playlist of ${source.session.type}: ${if (added) "done" else "refused"}" }
        if (added) playlistChangeEvents.tryEmit(playlistId)
        return added
    }

    /** Takes every copy of [songs] out of a playlist. */
    suspend fun removeFromPlaylist(playlistId: String, songs: List<Song>): PlaylistWrite {
        val source = backend ?: return PlaylistWrite(0, complete = false)
        if (offline) return PlaylistWrite(0, complete = false)
        val removed = if (savedMix("playlist", playlistId) != null) {
            val filed = filedForMix(source, songs) ?: return PlaylistWrite(0, complete = false)
            ownPlaylists?.removeTracks(playlistId, filed.map { it.id })
            songs.size
        } else writeInBatches(songs) { batch -> source.removeFromPlaylist(playlistId, batch.map { it.id }) }
        Diagnostics.action { "take ${songs.size} songs out of a playlist of ${source.session.type}: $removed done" }
        if (removed > 0) playlistChangeEvents.tryEmit(playlistId)
        return PlaylistWrite(removed, complete = removed == songs.size)
    }

    // a source on its own files its songs under the namespace a merged library would give them
    private fun filedForMix(source: MediaBackend, songs: List<Song>): List<Song>? {
        val prefix = ownPrefix(source) ?: return null
        return songs.map { if (MERGE_NAMESPACE_SEP in it.id) it else it.copy(id = prefix + it.id) }
    }

    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val added = backend?.addToPlaylist(playlistId, trackIds) ?: false
        Diagnostics.action { "add ${trackIds.size} songs to a playlist: ${if (added) "done" else "refused"}" }
        if (added) playlistChangeEvents.tryEmit(playlistId)
        return added
    }

    /** A new playlist with all of [songs], kept on this device when they come from more than one source. */
    suspend fun createPlaylistFromSongs(name: String, songs: List<Song>): Boolean {
        val source = backend ?: return false
        val own = songs.mapNotNull { song -> backendSongId(song.id)?.let { song.copy(id = it) } }.ifEmpty { return false }
        val first = own.take(WRITE_BATCH)
        val rest = own.drop(WRITE_BATCH)
        val id = source.createPlaylistWithId(name, first.map { it.id }) ?: source.createMixedPlaylist(name, first) ?: return false
        val added = writeInBatches(rest) { source.addSongsToPlaylist(id, it) }
        Diagnostics.action { "made a playlist with ${songs.size} songs in ${source.session.type}: ${first.size + added} added" }
        playlistChangeEvents.tryEmit(id)
        return added == rest.size && own.size == songs.size
    }

    // a frozen copy of a mix: always one of aurora's own playlists, never a playlist on the account
    suspend fun savePlaylistCopy(name: String, songs: List<Song>): String? {
        if (offline || songs.isEmpty()) return null
        val source = backend ?: return null
        val store = ownPlaylists ?: return null
        val id = source.createMixedPlaylist(name, songs)?.also { store.setOrigin(it.substringAfterLast(MERGE_NAMESPACE_SEP), ORIGIN_MIX) } ?: run {
            val filed = filedForMix(source, songs) ?: return null
            store.createPlaylist(name.trim()).also { made -> store.addTracks(made, filed.map { it.id }, filed.map { it.toSavedTrack() }); store.setOrigin(made, ORIGIN_MIX, ownPrefix(source)) }
        }
        playlistChangeEvents.tryEmit(id)
        return id
    }

    /** All of a collection as an M3U file, or null for an empty one. Throws when some of it can't be loaded. */
    suspend fun exportPlaylist(kind: String, id: String): String? {
        val page = detail(kind, id) ?: throw java.io.IOException()
        val tracks = if (everyDownload || page.tracks.size >= page.info.songCount) page.tracks else ownerSongs(id) { it.collectionTracks(kind, id) }
        return tracks.takeIf { it.isNotEmpty() }?.let { M3u.write(it) }
    }

    // each track is looked for in your own sources first, then the catalogues; a mixed local playlist keeps every match
    suspend fun importTracks(list: ImportedPlaylist, extra: List<ImportStage>, onProgress: (ImportProgress) -> Unit = {}): ImportResult {
        if (offline) throw ImportException(ImportFailure.OFFLINE)
        if (list.tracks.isEmpty()) throw ImportException(ImportFailure.EMPTY)
        val source = backend ?: throw ImportException(ImportFailure.NOT_SAVED)
        val own = source.importStages()
        val stages = own + extra.filter { e -> own.none { it.source == e.source } }
        // files the list names that you already have go in as they are; only the rest is searched for
        val files = list.tracks.map { source.fileCopy(it) }
        val direct = files.count { it != null }
        val searched = PlaylistMatcher.matchAll(list.tracks.filterIndexed { i, _ -> files[i] == null }, stages) { done, _ ->
            onProgress(ImportProgress.Matching(direct + done, list.tracks.size))
        }.iterator()
        val matches = list.tracks.mapIndexed { i, track -> files[i]?.let { ImportMatch(track, it, ImportSource.LIBRARY, 0) } ?: searched.next() }
        if (backend !== source || offline) throw ImportException(ImportFailure.NOT_SAVED)
        onProgress(ImportProgress.Saving)
        val name = list.name.trim()
        var kept = matches.filter { it.song != null }
        var ownOnly = false
        val id = source.createMixedPlaylist(name, kept.map { it.song!! }) ?: run {
            ownOnly = kept.any { it.stage != 0 }
            kept = kept.filter { it.stage == 0 }
            source.createPlaylistWithId(name, kept.map { it.song!!.id })
        } ?: throw ImportException(ImportFailure.NOT_SAVED)
        playlistChangeEvents.tryEmit(id)
        val found = kept.groupingBy { it.source ?: ImportSource.OTHER }.eachCount()
        val missing = matches.filter { m -> kept.none { it === m } }.map { it.track }
        return ImportResult(id, name, list.tracks.size, found, missing, ownOnly)
    }

    suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean {
        val updated = if (savedMix("playlist", id) != null) { ownPlaylists?.updatePlaylist(id, name, comment); true }
            else backend?.updatePlaylist(id, name, comment) ?: false
        Diagnostics.action { "change a playlist's details: ${if (updated) "done" else "refused"}" }
        if (updated) playlistChangeEvents.tryEmit(id)
        return updated
    }

    /** Where a cover for this playlist ends up, or null when it can't get one right now. [shown] is the one it has. */
    suspend fun coverHome(id: String, shown: String = ""): CoverHome? {
        if (playlistCovers == null || offline && !onDevice(id) && savedMix("playlist", id) == null) return null
        val kept = playlistCovers.has(coverKey(id, backend))
        if (savedMix("playlist", id) != null) return CoverHome(removable = kept)
        val (source, own) = coverSource(id) ?: return null
        return attempt(null) { source.playlistCoverHome(own, shown) }?.let { it.copy(removable = it.removable || kept) }
    }

    // the account itself, so a merged library can say which of them it is
    private fun coverSource(id: String): Pair<MediaBackend, String>? {
        val source = backend ?: return null
        return if (source is MergedBackend) source.sourceOf(id) else source to id
    }

    /** Null takes the cover away again. A service that holds covers gets it, for the others it stays on this device. */
    suspend fun setPlaylistCover(id: String, image: CoverImage?): Boolean {
        val covers = playlistCovers ?: return false
        val home = coverHome(id) ?: return false
        val key = coverKey(id, backend)
        // one that never reached the service goes from here, and what the service has shows again
        val here = home.service == null || home.stays || image == null && covers.has(key)
        val worn = attempt(null) { covers.image(key) }
        val done = if (here) { covers.set(key, image); true } else {
            val (source, own) = coverSource(id) ?: return false
            attempt(false) { source.setPlaylistCover(own, image) }.also { if (it) covers.sent(key, image) }
        }
        Diagnostics.action { "change a playlist's cover ${if (here) "on this device" else "for ${home.service}"}: ${if (done) "done" else "refused"}" }
        if (done) {
            attempt(Unit) { refreshDownloadedCover(id, key, image, here, worn) }
            playlistChangeEvents.tryEmit(id)
        }
        return done
    }

    /** The cover of this playlist came from another device; [worn] is the one it had here before. */
    suspend fun coverArrived(id: String, worn: CoverImage?) {
        val key = PlaylistCovers.key(null, id)
        attempt(Unit) { refreshDownloadedCover(id, key, playlistCovers?.image(key), stays = true, worn = worn) }
    }

    suspend fun deletePlaylist(id: String): Boolean {
        val source = backend ?: return false
        val deleted = if (savedMix("playlist", id) != null) { ownPlaylists?.deletePlaylist(id); true } else source.deletePlaylist(id)
        Diagnostics.action { "delete a playlist of ${source.session.type}: ${if (deleted) "done" else "refused"}" }
        if (deleted) {
            attempt(Unit) { playlistCovers?.forget(coverKey(id, source)) }
            onPlaylistDeleted(source.session.accountKey(), id)
            playlistDeletionEvents.tryEmit(id)
            playlistChangeEvents.tryEmit(id)
        }
        return deleted
    }

    // folders exist only online and only in a library whose source files playlists in them
    fun supportsPlaylistFolders(view: String? = null): Boolean = !offline && viewOf(view)?.supportsPlaylistFolders == true

    suspend fun playlistFolders(view: String? = null): com.aurora.music.data.PlaylistFolder? =
        if (!supportsPlaylistFolders(view)) null else withContext(mapping) { viewOf(view)?.playlistFolders() }

    suspend fun createPlaylistFolder(name: String, parentId: String, view: String? = null): Boolean =
        name.isNotBlank() && folderEdit(view) { it.createPlaylistFolder(name.trim(), parentId) }

    suspend fun renamePlaylistFolder(id: String, name: String, view: String? = null): Boolean =
        name.isNotBlank() && folderEdit(view) { it.renamePlaylistFolder(id, name.trim()) }

    suspend fun deletePlaylistFolder(id: String, view: String? = null): Boolean = folderEdit(view) { it.deletePlaylistFolder(id) }

    suspend fun movePlaylistToFolder(playlistId: String, folderId: String, view: String? = null): Boolean =
        folderEdit(view) { it.movePlaylistToFolder(playlistId, folderId) }

    private suspend fun folderEdit(view: String?, edit: suspend (MediaBackend) -> Boolean): Boolean {
        val source = viewOf(view)?.takeIf { supportsPlaylistFolders(view) } ?: return false
        return edit(source).also { done ->
            Diagnostics.action { "change the playlist folders of ${source.session.type}: ${if (done) "done" else "refused"}" }
            if (done) playlistChangeEvents.tryEmit("")
        }
    }

    private val likeNotes = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Song, Boolean>>(extraBufferCapacity = 16)
    // likes given away from the hearts, so the hearts can follow
    val likesElsewhere: kotlinx.coroutines.flow.Flow<Pair<Song, Boolean>> = likeNotes

    // a song's own heart, set by something else than a heart on screen
    suspend fun like(song: Song, liked: Boolean): Boolean = setStarred(song.id, liked).also { done -> if (done) likeNotes.tryEmit(song to liked) }

    // playlists arent server-starrable handled locally by the caller
    suspend fun setStarred(id: String, starred: Boolean, kind: String = "song"): Boolean {
        if (offline || savedMix(kind, id) != null) return false
        val done = sourceFor(id)?.setStarred(backendSongId(id) ?: return false, starred, kind) ?: false
        Diagnostics.action { "${if (starred) "like" else "unlike"} a $kind: ${if (done) "done" else "refused"}" }
        return done
    }

    private fun librarySources(): List<MediaBackend> = ((backend as? MergedBackend)?.sources ?: listOfNotNull(backend))
        .filterNot { it is LocalBackend && !it.readsDevice }

    // an Audiobookshelf server is among the library's sources, or is all there is
    val hasSpokenSource: Boolean get() = librarySources().any { it.session.type == ServerType.AUDIOBOOKSHELF }
    // a book or a show, as audiobookshelf has nothing else; a downloaded one knows it without its server
    fun isSpokenAlbum(id: String): Boolean =
        sourceFor(id)?.let { (it as? MergedBackend)?.sourceOf(id)?.first ?: it }?.session?.type == ServerType.AUDIOBOOKSHELF ||
            downloadManager.downloads.value.values.any { it.spokenPart != null && (it.albumId == id || it.playbackSource?.albumId == id) }
    val spokenOnly: Boolean get() = librarySources().let { all -> all.isNotEmpty() && all.all { it.session.type == ServerType.AUDIOBOOKSHELF } }

    suspend fun setSpokenFinished(song: Song, finished: Boolean): Boolean {
        if (offline) return false
        val done = backend?.setSpokenFinished(backendSongId(song.id) ?: return false, finished) ?: false
        if (done) spokenChangeEvents.tryEmit(song.albumId)
        return done
    }

    // the book or show whose listened-to marks just changed, so a page showing it reloads
    private val spokenChangeEvents = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 16)
    val spokenChanges: kotlinx.coroutines.flow.Flow<String> = spokenChangeEvents

    suspend fun detail(kind: String, id: String): DetailData? = withContext(mapping) {
        val started = System.nanoTime()
        try {
            loadDetail(kind, id).also { found ->
                Diagnostics.note(DiagnosticArea.LIBRARY, if (found == null) DiagnosticLevel.WARN else DiagnosticLevel.INFO) {
                    "opened a $kind: ${found?.let { "${it.tracks.size} songs" } ?: "nothing found"} in ${(System.nanoTime() - started) / 1_000_000} ms"
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            Diagnostics.write(DiagnosticArea.LIBRARY, DiagnosticLevel.WARN, "a $kind could not be opened", e)
            throw e
        }
    }

    private suspend fun loadDetail(kind: String, id: String): DetailData? {
        if (kind == "downloaded") {
            val tracks = looseDownloads().map { artwork(it.toSong(downloadManager.fileUri)) }
            return DetailData(DetailInfo("Downloaded Songs", "Downloaded", tracks.firstOrNull()?.artworkUrl.orEmpty(), accentArgbFor(id), false, tracks.size, "Downloaded"), tracks)
        }
        if (kind == DOWNLOADED_ALBUM) {
            val tracks = orderedDownloadedAlbum(downloadedAlbumTracks(id))
            val first = tracks.firstOrNull() ?: return null
            return DetailData(DetailInfo(first.album.ifBlank { "Album" }, "${first.artist} • Downloaded", first.artworkUrl, accentArgbFor(id), false, tracks.size, "Downloaded"), tracks)
        }
        if (kind == com.aurora.music.foryou.MIX_KIND) return mixes(id)
        if (kind == "smart") {
            val sp = smartPlaylistsProvider().firstOrNull { it.id == id } ?: return null
            val liked = if (sp.rules.orEmpty().none { it.field == "liked" }) emptySet() else attempt(emptyList()) { starredSongs(LIKES_WAIT_MS) }.mapTo(HashSet()) { it.id }
            val tracks = smartEngine?.evaluate(sp, rulesLibrary(), liked).orEmpty()
            return DetailData(
                DetailInfo(sp.name ?: "Smart Playlist", "Smart Playlist • ${tracks.size} songs", tracks.firstOrNull()?.artworkUrl ?: "", accentArgbFor(id), false, tracks.size, "Smart Playlist"),
                tracks,
            )
        }
        (if (offline) deviceDetail(kind, id) else sourceFor(id)?.let { onlineDetail(it, kind, id) })?.let { return it }
        if (everyDownload) {
            return when (kind) {
                "liked" -> offlineLiked(id).let { tracks ->
                    DetailData(DetailInfo("Liked Songs", "${tracks.size} ${if (tracks.any { onDevice(it.id) }) "" else "downloaded "}songs you love", "",
                        accentArgbFor("liked"), false, tracks.size, "Liked"), tracks)
                }
                "album" -> offlineAlbumTracks(id).takeIf { it.isNotEmpty() }?.let { tracks ->
                    val f = tracks.first()
                    val label = com.aurora.music.model.releaseTypeLabel(com.aurora.music.model.inferReleaseType(tracks.size, tracks.sumOf { it.durationSec }))
                    DetailData(DetailInfo(f.album.ifBlank { "Album" }, "${f.artist} • Downloaded", f.artworkUrl, accentArgbFor(id), false, tracks.size, label), tracks)
                }
                "artist" -> offlineSongs().filter { it.artistId == id }.takeIf { it.isNotEmpty() }?.let { tracks ->
                    DetailData(DetailInfo(tracks.first().artist, "${tracks.size} downloaded tracks", tracks.first().artworkUrl, accentArgbFor(id), true, tracks.size, "Artist"), tracks)
                }
                "playlist" -> downloadManager.collections.value.firstOrNull { it.id == id && it.kind == kind }?.let { col ->
                    val byId = downloadManager.downloads.value
                    val tracks = col.trackIds.mapNotNull { trackId ->
                        val entry = byId[trackId] ?: return@mapNotNull null
                        val matches = when {
                            MERGE_NAMESPACE_SEP in trackId -> true
                            col.sourceProviderId != null && entry.playbackSource?.providerId != null ->
                                col.sourceProviderId == entry.playbackSource.providerId
                            !col.serverId.isNullOrBlank() && !entry.serverId.isNullOrBlank() -> col.serverId == entry.serverId
                            else -> true
                        }
                        if (matches) entry.toSong(downloadManager.fileUri) else null
                    }
                    DetailData(DetailInfo(col.title, col.subtitle, downloadedCover(col), accentArgbFor(id), false, col.trackIds.size, "Playlist"), tracks)
                }
                else -> null
            }
        }
        return null
    }

    private suspend fun onlineDetail(source: MediaBackend, kind: String, id: String): DetailData? {
        savedMix(kind, id)?.let { p ->
            val tracks = ownTracks(p, source)
            return DetailData(DetailInfo(p.title.orEmpty(), "${tracks.size} song${if (tracks.size == 1) "" else "s"}",
                playlistCovers?.url(coverKey(id, source)) ?: tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty(),
                accentArgbFor(id), false, tracks.size, "Playlist", editableDescription = p.subtitle.orEmpty(), description = p.subtitle.orEmpty()), tracks)
        }
        val result = source.detail(kind, id) ?: return null
        rememberCollection(source, kind, id, source.playbackCollectionIdentity(kind, id, result.info.title))
        val tracks = result.tracks.map { tag(it, source) }
        val art = when (kind) {
            "album" -> coverUrl(result.info.artUrl, result.tracks.firstOrNull()?.artist.orEmpty(), result.info.title, "", 0)
            "liked" -> ""
            "playlist" -> playlistCovers?.url(coverKey(id, source)) ?: result.info.artUrl.ifBlank { tracks.firstOrNull()?.artworkUrl.orEmpty() }
            else -> result.info.artUrl
        }
        return result.copy(info = result.info.copy(artUrl = art), tracks = tracks, albums = result.albums.map { artwork(it) })
    }

    internal suspend fun syncPlaylistDownload(source: MediaBackend, id: String, stillWanted: suspend () -> Boolean): List<Song> = withContext(mapping) {
        if (backend !== source || offline) return@withContext emptyList()
        val detail = onlineDetail(source, "playlist", id) ?: return@withContext emptyList()
        val tracks = if (detail.tracks.size < detail.info.songCount) {
            source.collectionTracks("playlist", id).map { tag(it, source) }
        } else detail.tracks
        // The full track list can exclude unavailable entries counted in the server's total.
        if (!stillWanted() || backend !== source || offline) return@withContext emptyList()
        if (downloadManager.reconcilePlaylistDownload(source, id, detail.info.title, detail.info.subtitle, detail.info.artUrl, tracks)) tracks else emptyList()
    }

    // throws when the page can't be had right now; empty means the list ends here
    suspend fun detailPage(kind: String, id: String, offset: Int): List<Song> =
        if (offline) throw java.io.IOException("Offline") else ownerSongs(id) { it.detailPage(kind, id, offset) }

    suspend fun collectionOffline(kind: String, id: String, detail: DetailData, account: String?): PlaylistOffline = withContext(mapping) {
        val source = backend?.takeIf { account == null || it.session.accountKey() == account }?.let { sourceFor(id) }
        val offlineView = everyDownload
        var listingFailed = false
        val tracks = if (source == null || offlineView || detail.tracks.size >= detail.info.songCount || savedMix(kind, id) != null)
            detail.tracks
        else try {
            source.collectionTracks(kind, id).map { tag(it, source) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            listingFailed = true
            detail.tracks
        }
        val songs = if (kind == "liked") {
            if (!offlineView && source != null && sourceFor(id) === source) {
                val saved = tracks.mapNotNull { song ->
                    val provider = sourceOwner(song.id)?.providerId
                    provider?.let { downloadManager.getByOriginalId(stripMergeNamespace(song.id), it) }?.id
                        ?: downloadManager.get(song.id)?.takeIf(::ownsDownload)?.id
                }
                downloadManager.markLiked(saved, true)
            }
            tracks.map { if (it.liked) it else it.copy(liked = true) }
        } else tracks
        val batch = OfflineBatchKey(account ?: source?.session?.accountKey().orEmpty(), kind, id)
        PlaylistOffline(songs, detail.info.songCount, listingFailed, downloadManager, source.takeUnless { offlineView }, localPlaybackCopy, batchKey = batch, info = detail.info) {
            source != null && sourceFor(id) === source && !everyDownload
        }
    }

    suspend fun collectionTracks(kind: String, id: String): List<Song> = withContext(mapping) { playable(kind, id, allTracks(kind, id)) }

    // everything the page of a collection lists once all of it is loaded, with the songs hidden there
    suspend fun allTracks(kind: String, id: String): List<Song> = withContext(mapping) {
        if (everyDownload || kind == "smart" || kind == com.aurora.music.foryou.MIX_KIND || savedMix(kind, id) != null) detail(kind, id)?.tracks.orEmpty()
        else ownerSongs(id) { it.collectionTracks(kind, id) }
    }

    private suspend fun ownerSongs(id: String, block: suspend (MediaBackend) -> List<Song>): List<Song> {
        val source = sourceFor(id) ?: return emptyList()
        return withContext(mapping) { block(source).map { tag(it, source) } }
    }

    /** What a collection adds to the queue: all of a list that loads in parts, without what is hidden in it. Throws when some of it can't be loaded. */
    suspend fun queueTracks(kind: String, id: String, loaded: DetailData? = null): List<Song> = withContext(mapping) {
        val page = loaded ?: loadDetail(kind, id) ?: error("Could not load this collection. Reconnect and retry.")
        // an artist queues what their page plays, not every album
        val whole = everyDownload || kind == "artist" || page.tracks.size >= page.info.songCount
        playable(kind, id, if (whole) page.tracks else ownerSongs(id) { it.collectionTracks(kind, id) })
    }

    // songs hidden in a playlist stay listed but are left out when it plays
    fun playable(kind: String, id: String, songs: List<Song>, picked: Song? = null): List<Song> =
        visible(trackChoices?.visible(kind, id, songs, picked) ?: songs)

    fun visible(songs: List<Song>): List<Song> = hiddenSongs().visible(songs)

    fun isHidden(song: Song): Boolean = hiddenSongs().hides(song)

    val supportsFolders: Boolean get() = (if (offline) deviceIn(null) else backend)?.supportsFolders == true

    val supportsServerTagEdit: Boolean get() = !offline && backend?.supportsServerTagEdit == true

    suspend fun readMetadata(songId: String): AudioTags? =
        if (offline) null else backend?.readMetadata(songId)

    // moves on when the tags of a song on a server were edited here
    @Volatile var tagEdits = 0
        private set

    suspend fun updateMetadata(songId: String, tags: AudioTags): Boolean =
        (!offline && backend?.updateMetadata(songId, tags) == true).also { if (it) tagEdits++ }

    suspend fun browseFolder(folderId: String): FolderContent? = withContext(mapping) {
        val source = (if (offline) deviceIn(null) else backend) ?: return@withContext null
        source.browseFolder(folderId)?.let { it.copy(songs = it.songs.map { song -> tag(song, source) }) }
    }

    private companion object {
        const val PROBE_MS = 5_000L
        const val IDS_MS = 3_000L
        const val FIND_MS = 90_000L
        const val PING_MS = 8_000L
        const val PAGE_TRIES = 3
        const val PAGE_RETRY_MS = 1_000L
        const val LIKES_WAIT_MS = 15_000L
        const val RULES_LIBRARY_MS = 5 * 60_000L
        val CONVERTED = Regex("[?&](?:maxBitRate|MaxStreamingBitrate|musicBitrate)=([0-9]+)")
    }
}
