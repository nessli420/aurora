package com.aurora.music.data

import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.LostConnection
import com.aurora.music.util.accentArgbFor
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

data class DownloadedSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val artistId: String,
    val durationSec: Int,
    val audioPath: String,
    val coverPath: String,
    // nullable because gson injects null not the kotlin default for fields missing from older records
    val suffix: String? = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val serverId: String? = "",
    val playbackSource: PlaybackSourceIdentity? = null,
    val genre: String? = null,
    // offline liked songs: saved from liked songs, or known to be liked when saved or since
    val liked: Boolean? = null,
    // Null in legacy indexes that never recorded position; zero means the position is unknown.
    val trackNumber: Int? = 0,
    val discNumber: Int = 0,
    val spokenPart: SpokenPart? = null,
    val year: Int = 0,
    // saved by itself, from liked songs or from an artist, so it stays when a playlist or album that lists it is removed
    val loose: Boolean? = null,
    val mbid: String? = null,
) {
    fun toSong(fileUri: (String) -> String): Song = Song(
        id = id,
        title = title,
        artist = artist,
        album = album,
        liked = liked == true,
        artworkUrl = if (coverPath.isNotBlank()) fileUri(coverPath) else "",
        durationSec = durationSec,
        accentArgb = accentArgbFor(id),
        streamUrl = fileUri(audioPath),
        albumId = albumId,
        artistId = artistId,
        suffix = suffix ?: "",
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        genre = genre.orEmpty(),
        trackNumber = trackNumber ?: 0,
        discNumber = discNumber,
        spokenPart = spokenPart,
        year = year,
        mbid = mbid.orEmpty(),
        playbackSource = (playbackSource ?: PlaybackSourceIdentity()).copy(source = com.aurora.music.data.rules.RuleSource.DOWNLOAD),
    )
}

sealed interface DownloadState {
    data object Queued : DownloadState
    data class Downloading(val progress: Float) : DownloadState
    data object Done : DownloadState
    data object Failed : DownloadState
}

private fun File.hasAudioBytes() = isFile && canRead() && length() > 0
internal fun DownloadedSong.hasAudioFile() = File(audioPath).hasAudioBytes()
private fun DownloadedSong.owner() = DownloadOwner(playbackSource?.providerId, serverId.orEmpty())
private fun DownloadedCollection.owner() = DownloadOwner(sourceProviderId, serverId.orEmpty())

data class DownloadedCollection(
    val id: String,
    val kind: String,
    val title: String,
    val subtitle: String,
    val coverPath: String,
    val trackIds: List<String>,
    val serverId: String? = "",
    val playbackCollection: PlaybackCollectionIdentity? = null,
    val sourceProviderId: String? = null,
)

internal data class DownloadOwner(val providerId: String?, val serverId: String) {
    fun matches(other: DownloadOwner): Boolean =
        if (!providerId.isNullOrBlank() || !other.providerId.isNullOrBlank())
            !providerId.isNullOrBlank() && providerId == other.providerId
        else serverId.isNotBlank() && serverId == other.serverId
}

class DownloadManager(
    dir: File,
    val fileUri: (String) -> String,
    private val openStream: (String) -> InputStream?,
    private val streamUrlProvider: (String, Int, Boolean) -> String? = { _, _, _ -> null },
    private val downloadBitrateProvider: () -> Int = { 0 },
    private val currentServerIdProvider: () -> String = { "" },
    // the links of a youtube song, best first; naming one that was refused asks for new ones
    private val resolveSentinel: (String, String?) -> List<String> = { _, _ -> emptyList() },
    private val playbackSourceProvider: (Song) -> PlaybackSourceIdentity? = { it.playbackSource },
    private val playbackCollectionProvider: (String, String, String) -> PlaybackCollectionIdentity? = { _, _, _ -> null },
    private val copyExtension: ((String, File, (Float) -> Unit) -> Unit)? = null,
    private val copyCached: ((String, File, (Float) -> Unit) -> Unit)? = null,
    private val downloadUrlResolverProvider: () -> (suspend (String, Int, Boolean) -> String)? = { null },
    private val automaticDownloadsAllowed: (MediaBackend) -> Boolean = { true },
    private val httpProvider: () -> Call.Factory = { AuroraHttp.base },
    // downloads the listener asked for wait until this is true
    private val networkAllowed: () -> StateFlow<Boolean?> = { ALWAYS_ALLOWED },
    private val formerAccount: (String?, String?) -> FormerAccount = { _, _ -> FormerAccount.ANOTHER },
    private val persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically,
    private val retryPauses: List<Long> = RETRY_PAUSES_MS,
) {

    private data class DownloadRequest(val serverId: String, val url: String, val bitrate: Int, val extension: Boolean, val cached: Boolean,
        val overNetwork: Boolean, val resolveUrl: (suspend (String, Int, Boolean) -> String)?)
    // LOST tries again after a pause, HELD as soon as the connection may be used
    private enum class Attempt { ENDED, LOST, HELD }
    private class HeldBack : CancellationException()

    private class PendingCollection(val owner: DownloadOwner, var collection: DownloadedCollection)
    internal class OfflineBatch(val key: OfflineBatchKey) {
        var feeding = true
        var transfers = 0
        var hasPlaylistManifest = false
    }
    private class PendingSong(val owner: DownloadOwner, val song: Song, val request: DownloadRequest, var source: MediaBackend?) {
        val requestedBy = mutableSetOf<String?>() // null is an individual track request
        val batches = mutableSetOf<OfflineBatch>()
        lateinit var job: Job
        var call: Call? = null
        var liked = false
        var failures = 0
        // only finds out whether its source is back, so nothing shows before something arrives
        var quiet = false
        // the listener's own requests are kept until they are done, a refresh brings the automatic ones back
        val byHand get() = source == null || batches.isNotEmpty()
        val wanted get() = requestedBy.isNotEmpty() || batches.isNotEmpty()
        val loose get() = null in requestedBy || batches.any { it.key.loose }

        fun unfinished() = UnfinishedDownload.of(song.copy(liked = liked), request.serverId, requestedBy.toSet(), batches.mapTo(HashSet()) { it.key }, failures)
    }

    private val dir = dir.apply { mkdirs() }
    private val http get() = httpProvider()
    private val indexFile = File(dir, "index.json")
    private val collectionsFile = File(dir, "collections.json")
    private val unfinishedFile = File(dir, "unfinished.json")
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingSongs = mutableMapOf<String, PendingSong>()
    private val pendingCollections = mutableMapOf<String, PendingCollection>()
    private val batches = mutableMapOf<OfflineBatchKey, OfflineBatch>()
    private val _offlineBatches = MutableStateFlow<Set<OfflineBatchKey>>(emptySet())
    internal val offlineBatches = _offlineBatches.asStateFlow()
    private val downloadGate = Semaphore(PARALLEL_DOWNLOADS)

    // parsed off main, every reader and writer waits on the lazy so nothing sees an empty index
    private val _downloads by lazy { MutableStateFlow(loadIndex()) }
    val downloads: StateFlow<Map<String, DownloadedSong>> get() = _downloads

    private val _collections by lazy { MutableStateFlow(loadCollections()) }
    val collections: StateFlow<List<DownloadedCollection>> get() = _collections

    // the listener's requests that wait for their account or for the connection to come back
    private val waiting by lazy { loadUnfinished() }
    // sources whose last song was given up for want of a connection, the next ones get a single try until one arrives
    private val unreachable by lazy { waiting.values.filter { it.unreachable }.mapTo(HashSet()) { it.owner } }

    private val indexWriter = ConflatedWrite(indexFile) { _downloads.value.values.toList() }
    private val collectionsWriter = ConflatedWrite(collectionsFile) { _collections.value }
    // the index goes first, so a song that just arrived is always in one of the two
    private val unfinishedWriter = ConflatedWrite(unfinishedFile) { unfinished().ifEmpty { null }.also { indexWriter.write() } }

    // left by an app that was closed in the middle of a transfer; every transfer waits until they are gone
    private val leftoversGone = scope.launch {
        (listOf(dir) + DownloadSource.entries.map { File(dir, it.folder) }).forEach { folder ->
            folder.listFiles { _, name -> name.startsWith(TRANSFER) || name.startsWith(COVER) && name.endsWith(COVER_PART) }
                ?.forEach { it.deleteRecursively() }
            folder.listFiles { _, name -> name.endsWith(REMOVED) }?.forEach { note ->
                val audio = File(note.absolutePath.removeSuffix(REMOVED))
                val downloadedAgain = _downloads.value.values.any { it.audioPath == audio.path }
                if (downloadedAgain || audio.delete() || !audio.exists()) note.delete()
            }
        }
    }

    // windows keeps a file that is still playing, so a note next to it has it deleted at the next start
    private fun deleteAudio(download: DownloadedSong) {
        val audio = File(download.audioPath)
        if (!audio.delete() && audio.isFile) File(audio.path + REMOVED).createNewFile()
    }

    private class OriginalIndex(val source: Map<String, DownloadedSong>, val byOriginal: Map<String, List<DownloadedSong>>)
    @Volatile private var originalIndex: OriginalIndex? = null

    fun downloadCollection(id: String, kind: String, title: String, subtitle: String, coverUrl: String, songs: List<Song>): Boolean =
        queueCollection(id, kind, title, subtitle, coverUrl, songs, source = null)

    // Use the backend that supplied this snapshot for both identity checks and deferred URL resolution.
    internal fun reconcilePlaylistDownload(source: MediaBackend, id: String, title: String, subtitle: String, coverUrl: String, songs: List<Song>): Boolean =
        queueCollection(id, "playlist", title, subtitle, coverUrl, songs, source)

    @Synchronized
    private fun queueCollection(id: String, kind: String, title: String, subtitle: String, coverUrl: String, songs: List<Song>, source: MediaBackend?): Boolean {
        if (!prepareCollection(id, kind, title, subtitle, coverUrl, songs, source)) return false
        val identityFor = source?.let { it::playbackSourceIdentity } ?: playbackSourceProvider
        return songs.distinctBy { it.id }.map { queueSong(if (kind == "liked") it.copy(liked = true) else it, source, identityFor, id) }.all { it }
    }

    @Synchronized
    internal fun prepareOfflinePlaylist(batch: OfflineBatch, info: DetailInfo, songs: List<Song>, source: MediaBackend, complete: Boolean): Boolean {
        if (!isCurrentBatch(batch)) return true
        val accepted = prepareCollection(batch.key.id, "playlist", info.title, info.subtitle, info.artUrl, songs, source, saveManifest = complete, byHand = true)
        batch.hasPlaylistManifest = accepted && complete
        return accepted
    }

    private fun prepareCollection(id: String, kind: String, title: String, subtitle: String, coverUrl: String, songs: List<Song>, source: MediaBackend?,
                                  saveManifest: Boolean = true, byHand: Boolean = source == null): Boolean {
        val identityFor = source?.let { it::playbackSourceIdentity } ?: playbackSourceProvider
        val tracks = songs.distinctBy { it.id }
        val mismatched = songs.filter { hasSourceMismatch(it, identityFor, allowLocalMatch = source != null) }
        if (mismatched.isNotEmpty()) {
            if (source == null) mismatched.forEach { setState(it.id, DownloadState.Failed) }
            return false
        }
        val identity = if (source == null) playbackCollectionProvider(kind, id, title) else source.playbackCollectionIdentity(kind, id, title)
        val serverId = source?.session?.server ?: currentServerIdProvider()
        val providerId = identityFor(Song(id, "", "", "", "", 0))?.providerId
            ?: tracks.mapNotNull { sourceIdentity(it, identityFor)?.providerId }.distinct().singleOrNull()
        val owner = DownloadOwner(providerId, serverId)
        val existing = _collections.value.firstOrNull { it.id == id }
        if (source != null && existing != null && existing.kind != kind) return false
        if (existing != null && !owner.matches(existing.owner()) && (identity?.id == null || identity.id != existing.playbackCollection?.id) &&
            !(existing.kind == kind && existing.title == title && inherits(existing.owner(), owner, byHand))) return false
        val pending = pendingCollections[id]
        if (pending != null) {
            if (!owner.matches(pending.owner) || kind != pending.collection.kind) return false
        }
        // After a failed transfer only the collection index may still identify the owner of a raw ID.
        // Merged track IDs already encode their provider and can legitimately span several playlists' owners.
        val reserved = if (source == null) emptySet() else _collections.value.asSequence()
            .filter { it.id != id && !owner.matches(it.owner()) && !inherits(it.owner(), owner, byHand) }
            .flatMap { it.trackIds.asSequence() }.filter { MERGE_NAMESPACE_SEP !in it }.toHashSet()
        val conflicts = tracks.filter { song ->
            val songOwner = DownloadOwner(sourceIdentity(song, identityFor)?.providerId, serverId)
            song.id in reserved ||
                _downloads.value[song.id]?.let { !songOwner.matches(it.owner()) && !mayTakeOver(it, song, songOwner, byHand) } == true ||
                pendingSongs[song.id]?.let { !songOwner.matches(it.owner) } == true
        }
        if (conflicts.isNotEmpty()) {
            if (source == null) conflicts.forEach { setState(it.id, DownloadState.Failed) }
            return false
        }
        if (!saveManifest) return true
        val coverPath = existing?.coverPath?.takeIf { it.isNotBlank() && File(it).isFile }.orEmpty()
        val collection = DownloadedCollection(id, kind, title, subtitle, coverPath, songs.map { it.id }, serverId, identity, providerId)
        if (source != null || coverUrl.isBlank()) storeCollection(collection)
        if (pending != null) {
            pending.collection = collection
        } else if (coverUrl.isNotBlank() && (source == null || coverPath.isEmpty())) {
            val label = tracks.firstNotNullOfOrNull { sourceIdentity(it, identityFor)?.providerLabel }
            val folder = folderFor(DownloadSource.of(label, serverId))
            downloadCollectionCover(PendingCollection(owner, collection), coverUrl, File(folder, "col_${fileStem(serverId, id)}.jpg"))
        }
        return true
    }

    private fun downloadCollectionCover(pending: PendingCollection, coverUrl: String, coverFile: File) {
        val id = pending.collection.id
        pendingCollections[id] = pending
        scope.launch {
            leftoversGone.join()
            var temporary: File? = null
            try {
                val fetched = runCatching {
                    File.createTempFile(COVER, COVER_PART, coverFile.parentFile).also { file ->
                        temporary = file
                        downloadTo(coverUrl, file) {}
                    }
                }.getOrNull()
                synchronized(this@DownloadManager) {
                    if (pendingCollections[id] !== pending) return@synchronized
                    if (fetched != null) runCatching { Files.move(fetched.toPath(), coverFile.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                    val collection = pending.collection
                    storeCollection(if (coverFile.isFile) collection.copy(coverPath = coverFile.absolutePath) else collection)
                }
            } finally {
                temporary?.delete()
                synchronized(this@DownloadManager) { pendingCollections.remove(id, pending) }
            }
        }
    }

    /** The playlist behind [saved] got a new cover in its account, or lost it: [image] is null then and [address] where its own one is. */
    @Synchronized
    internal fun changeCover(saved: DownloadedCollection, image: ByteArray?, address: String) {
        val pending = pendingCollections.remove(saved.id)?.collection
        val collection = pending ?: _collections.value.firstOrNull { it.id == saved.id && it.kind == saved.kind } ?: return
        val old = File(collection.coverPath).takeIf { collection.coverPath.isNotBlank() }
        // a new name, so nothing keeps showing the old picture from memory
        val file = File(old?.parentFile ?: folderFor(DownloadSource.of(null, collection.serverId)),
            "col_${fileStem(collection.serverId.orEmpty(), collection.id)}_${System.currentTimeMillis().toString(36)}.jpg")
        if (image != null) persistBackupFileAtomically(file, image)
        val bare = collection.copy(coverPath = "")
        storeCollection(if (image != null) collection.copy(coverPath = file.absolutePath) else bare)
        if (old != file) runCatching { old?.delete() }
        if (image == null && address.isNotBlank()) downloadCollectionCover(PendingCollection(bare.owner(), bare), address, file)
    }

    // an account that signed in again at another address or with a new token leaves its downloads behind under the old one
    private fun inherits(former: DownloadOwner, owner: DownloadOwner, byHand: Boolean): Boolean = when (formerAccount(former.providerId, owner.providerId)) {
        FormerAccount.GONE -> true
        FormerAccount.SAME_LOGIN -> byHand
        FormerAccount.ANOTHER -> false
    }

    // servers reuse plain ids, so it has to be the same song
    internal fun mayTakeOver(saved: DownloadedSong, song: Song, owner: DownloadOwner, byHand: Boolean): Boolean =
        saved.title == song.title && saved.artist == song.artist && saved.durationSec == song.durationSec && inherits(saved.owner(), owner, byHand)

    private fun storeCollection(collection: DownloadedCollection) {
        val existing = _collections.value.firstOrNull { it.id == collection.id }
        if (existing == collection) return
        _collections.update { current ->
            if (existing == null) current + collection else current.map { if (it.id == collection.id) collection else it }
        }
        saveCollections()
    }

    @Synchronized
    internal fun markLoose(ids: Set<String>, loose: Boolean) {
        if (ids.none { id -> _downloads.value[id]?.let { (it.loose == true) != loose } == true }) return
        _downloads.update { all -> all.mapValues { (id, entry) -> if (id in ids) entry.copy(loose = loose.takeIf { it }) else entry } }
        saveIndex()
    }

    // likes learned online reach downloads so offline liked songs stay current
    fun markLiked(ids: Collection<String>, liked: Boolean) {
        if (ids.isEmpty()) return
        val wanted = ids.toSet()
        var changed = false
        synchronized(this) {
            _downloads.update { current ->
                current.mapValues { (id, entry) ->
                    if (id in wanted && (entry.liked == true) != liked) { changed = true; entry.copy(liked = liked) } else entry
                }
            }
        }
        if (changed) saveIndex()
    }

    fun removeCollection(id: String) {
        val col = _collections.value.firstOrNull { it.id == id } ?: return
        removeCollection(col)
    }

    @Synchronized
    fun removeCollection(col: DownloadedCollection, canRemoveTrack: (DownloadedSong) -> Boolean = { true }): Boolean {
        if (_collections.value.none { it == col }) return false
        batches.values.filter { it.hasPlaylistManifest && it.key.kind == col.kind && it.key.id == col.id }
            .forEach { stopOfflineBatch(it.key) }
        pendingCollections.remove(col.id)
        val otherTracks = listedTracks { it.id != col.id }
        val released = pendingSongs.filter { (id, pending) -> pending.requestedBy.remove(col.id) && !pending.wanted && id !in otherTracks }.keys.toList()
        withdraw { it.copy(requestedBy = it.requestedBy.orEmpty() - col.id) }
        val exclusive = col.trackIds.filterNot { it in otherTracks }
        removeEntries(exclusive.mapNotNull(::get).filter { it.loose != true && canRemoveTrack(it) })
        runCatching { if (col.coverPath.isNotBlank()) File(col.coverPath).delete() }
        _collections.update { it.filterNot { c -> c == col } }
        saveCollections()
        cancelSongs(released)
        return true
    }

    private fun listedTracks(of: (DownloadedCollection) -> Boolean = { true }): Set<String> =
        (_collections.value + pendingCollections.values.map { it.collection }).filter(of).flatMapTo(HashSet()) { it.trackIds }

    // takes a request back from the songs that aren't in the queue at the moment
    private fun withdraw(change: (UnfinishedDownload) -> UnfinishedDownload) {
        waiting.entries.toList().forEach { (id, song) ->
            val left = change(song)
            if (left.wanted) waiting[id] = left else waiting.remove(id)
        }
        saveUnfinished()
    }

    // ends the transfers at once instead of fetching songs to the end that nobody keeps
    private fun cancelSongs(ids: Collection<String>) {
        if (ids.isEmpty()) return
        ids.forEach { id ->
            val pending = pendingSongs[id] ?: return@forEach
            finishSongRequest(id, pending)
            pending.job.cancel()
            pending.call?.cancel()
        }
        _states.update { it - ids.toSet() }
        saveUnfinished()
    }

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()
    private val batch = DownloadBatch()
    /** How many songs failed, each time everything that was asked for is through. For one collector on the main thread. */
    val batchEnds: Flow<Int> = states.mapNotNull(batch::ended)

    init {
        scope.launch { _downloads.value; _collections.value; moveIntoFolders(); dropMissingFiles() }
        scope.launch { waiting.size }
    }

    // downloads saved before per-source folders move into theirs once; an entry only changes after its file moved
    @Synchronized
    private fun moveIntoFolders() {
        fun move(path: String, target: File): String? {
            val file = File(path)
            if (path.isBlank() || file.parentFile?.absolutePath != dir.absolutePath) return null
            val moved = File(target, file.name)
            // it can be there already when the app was closed before the lists were saved
            return moved.absolutePath.takeIf { file.renameTo(moved) || !file.exists() && moved.isFile }
        }
        val songs = _downloads.value.values.mapNotNull { entry ->
            val target = folderFor(DownloadSource.of(entry))
            val audio = move(entry.audioPath, target) ?: return@mapNotNull null
            entry.copy(audioPath = audio, coverPath = move(entry.coverPath, target) ?: entry.coverPath)
        }
        if (songs.isNotEmpty()) {
            _downloads.update { current -> current + songs.associateBy { it.id } }
            saveIndex()
        }
        val byId = _downloads.value
        val covers = _collections.value.mapNotNull { col ->
            val source = col.trackIds.firstNotNullOfOrNull { byId[it] }?.let(DownloadSource::of) ?: DownloadSource.of(null, col.serverId)
            move(col.coverPath, folderFor(source))?.let { col to col.copy(coverPath = it) }
        }
        if (covers.isNotEmpty()) {
            _collections.update { current -> current.map { c -> covers.firstOrNull { it.first === c }?.second ?: c } }
            saveCollections()
        }
    }

    fun isDownloaded(id: String): Boolean = _downloads.value.containsKey(id)
    fun get(id: String): DownloadedSong? = _downloads.value[id]

    // Migrate only older tracks opened in an album that has no saved position for them.
    internal suspend fun recoverAlbumPositions(tracks: List<DownloadedSong>): Map<String, DownloadedSong> {
        val legacy = tracks.filter { it.trackNumber == null }
        if (legacy.isEmpty()) return emptyMap()
        val recovered = withContext(Dispatchers.IO) {
            legacy.associate { song ->
                val file = File(song.audioPath)
                val position = runCatching {
                    val tag = if (song.suffix.isNullOrBlank()) AudioFileIO.readMagic(file).tag
                    else AudioFileIO.readAs(file, song.suffix).tag
                    fun number(key: FieldKey) = tag?.getFirst(key)?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
                    number(FieldKey.TRACK) to number(FieldKey.DISC_NO)
                }.getOrDefault(0 to 0)
                song.id to song.copy(trackNumber = position.first, discNumber = position.second)
            }
        }
        synchronized(this) {
            _downloads.update { current ->
                val updates = recovered.mapNotNull { (id, tagged) ->
                    current[id]?.takeIf { it.audioPath == tagged.audioPath && it.trackNumber == null }
                        ?.let { id to it.copy(trackNumber = tagged.trackNumber, discNumber = tagged.discNumber) }
                }
                if (updates.isEmpty()) current else current + updates
            }
            saveIndex()
        }
        return recovered
    }

    internal fun readableLocalAudio(url: String): Boolean = runCatching {
        val source = CueClip.source(url)
        when {
            source.startsWith("file:") -> File(URI(source)).hasAudioBytes()
            source.startsWith("content:") -> openStream(source)?.use { it.read() >= 0 } == true
            else -> false
        }
    }.getOrDefault(false)

    internal fun supportsDownloadUrl(url: String) = when {
        url.startsWith("https://") || url.startsWith("http://") || url.startsWith("aurora-yt://") ||
            url.startsWith("aurora-sc://") -> true
        url.startsWith("aurora-cache:") -> copyCached != null
        url.startsWith("aurora-extension:") -> copyExtension != null
        else -> false
    }

    // also matches merged-namespaced keys downloads keyed by wrapped id but localize looks up raw id
    fun getByOriginalId(originalId: String, providerId: String? = null): DownloadedSong? =
        _downloads.value[originalId]?.takeIf { providerId == null || it.playbackSource?.providerId == providerId }
            ?: byOriginalId()[originalId]?.firstOrNull { providerId == null || it.playbackSource?.providerId == providerId }

    private fun byOriginalId(): Map<String, List<DownloadedSong>> {
        val current = _downloads.value
        originalIndex?.takeIf { it.source === current }?.let { return it.byOriginal }
        return current.values.groupBy { stripMergeNamespace(it.id) }.also { originalIndex = OriginalIndex(current, it) }
    }

    private fun copiedSource(song: Song): Boolean =
        song.streamUrl.startsWith("aurora-extension:") || song.streamUrl.startsWith("aurora-cache:")

    private fun sourceIdentity(song: Song, identityFor: (Song) -> PlaybackSourceIdentity?): PlaybackSourceIdentity? = if (copiedSource(song))
        song.playbackSource ?: identityFor(song)
    else identityFor(song.copy(playbackSource = null, streamUrl = "")) ?: song.playbackSource

    private fun hasSourceMismatch(song: Song, identityFor: (Song) -> PlaybackSourceIdentity?, allowLocalMatch: Boolean = false): Boolean {
        if (copiedSource(song)) return false
        // SourceLocalizer keeps the server song ID but tags a matching device file with its playback owner.
        if (allowLocalMatch && song.playbackSource?.source == RuleSource.LOCAL_FILE &&
            (song.streamUrl.startsWith("file:") || song.streamUrl.startsWith("content:"))) return false
        val selectedProvider = song.playbackSource?.providerId ?: return false
        val currentProvider = identityFor(song.copy(playbackSource = null, streamUrl = ""))?.providerId ?: return false
        return selectedProvider != currentProvider
    }

    @Synchronized
    fun downloadSong(song: Song): Boolean = queueSong(song, null, playbackSourceProvider, null)

    internal suspend fun startOfflineBatch(key: OfflineBatchKey, enqueue: (OfflineBatch) -> Boolean): Boolean {
        val batch = synchronized(this) {
            if (key in batches) return true
            OfflineBatch(key).also { batches[key] = it; _offlineBatches.value = batches.keys.toSet() }
        }
        // Closing the dialog cancels its waiter, but the manager owns both the feed and its transfers.
        return scope.async {
            try {
                enqueue(batch)
            } finally {
                synchronized(this@DownloadManager) {
                    batch.feeding = false
                    finishBatchIfIdle(batch)
                }
            }
        }.await()
    }

    @Synchronized
    internal fun isCurrentBatch(batch: OfflineBatch) = batches[batch.key] === batch

    @Synchronized
    internal fun queueOfflineSong(batch: OfflineBatch, song: Song): Boolean {
        if (!isCurrentBatch(batch)) return true
        return queueSong(song, null, playbackSourceProvider, null, batch)
    }

    @Synchronized
    internal fun stopOfflineBatch(key: OfflineBatchKey) {
        withdraw { it.copy(batches = it.batches.orEmpty() - key) }
        val batch = batches.remove(key) ?: return
        _offlineBatches.value = batches.keys.toSet()
        cancelSongs(pendingSongs.filterValues { it.batches.remove(batch) && !it.wanted }.keys.toList())
    }

    private fun finishBatchIfIdle(batch: OfflineBatch) {
        if (!batch.feeding && batch.transfers == 0 && batches.remove(batch.key, batch))
            _offlineBatches.value = batches.keys.toSet()
    }

    private fun PendingSong.claim(collectionId: String?, batch: OfflineBatch?, liked: Boolean) {
        if (batch == null) requestedBy.add(collectionId)
        else if (batches.add(batch)) batch.transfers++
        if (liked || batch?.key?.kind == "liked") this.liked = true
    }

    private fun queueSong(song: Song, source: MediaBackend?, identityFor: (Song) -> PlaybackSourceIdentity?,
                          collectionId: String?, batch: OfflineBatch? = null, quietly: Boolean = false): Boolean {
        if (source == null && hasSourceMismatch(song, identityFor)) {
            com.aurora.music.util.AppLog.w("Downloads", "source mismatch for a download")
            setState(song.id, DownloadState.Failed)
            return false
        }
        val identity = sourceIdentity(song, identityFor)
        val serverId = source?.session?.server ?: currentServerIdProvider()
        val owner = DownloadOwner(identity?.providerId, serverId)
        _downloads.value[song.id]?.let { existing ->
            val mine = owner.matches(existing.owner())
            val matches = mine || mayTakeOver(existing, song, owner, byHand = source == null)
            if (!matches || existing.hasAudioFile()) {
                if (matches && collectionId == null && batch?.key?.loose != false) markLoose(setOf(song.id), true)
                if (matches && !mine) {
                    _downloads.update { all -> all[song.id]?.let { all + (song.id to it.copy(serverId = serverId, playbackSource = identity)) } ?: all }
                    saveIndex()
                }
                if (source == null) setState(song.id, if (matches) DownloadState.Done else DownloadState.Failed)
                return matches
            }
            _downloads.update { it - song.id }
            saveIndex()
        }
        pendingSongs[song.id]?.let { pending ->
            if (!owner.matches(pending.owner)) {
                return false
            }
            // Keep the automatic policy available if the only explicit claimant is a cancellable batch.
            if (batch == null && (pending.source != null || pending.requestedBy.isEmpty())) pending.source = source
            pending.claim(collectionId, batch, song.liked)
            if (pending.quiet && !quietly) {
                pending.quiet = false
                setState(song.id, DownloadState.Queued)
            }
            if (pending.byHand) unfinishedWriter.request(REQUEST_DELAY_MS)
            return true
        }
        val request = runCatching {
            val extension = song.streamUrl.startsWith("aurora-extension:")
            val cached = song.streamUrl.startsWith("aurora-cache:")
            // Audiobookshelf serves the original file and does not transcode downloads.
            val bitrate = if (extension || cached || song.spokenPart != null) 0 else downloadBitrateProvider()
            val streamUrl = source?.let { it::streamUrl } ?: streamUrlProvider
            val link = if (extension || cached) song.streamUrl else streamUrl(song.id, bitrate, bitrate == 0)
            DownloadRequest(
                if (extension) "extension://${URI(song.streamUrl).host}" else serverId,
                link?.takeIf { it.isNotBlank() } ?: song.streamUrl,
                bitrate, extension, cached, isRemote(link),
                if (extension || cached) null else source?.let { it::downloadUrl } ?: downloadUrlResolverProvider(),
            )
        }.getOrElse { setState(song.id, DownloadState.Failed); return false }
        val pending = PendingSong(owner, song.copy(playbackSource = identity), request, source).apply {
            quiet = quietly
            claim(collectionId, batch, song.liked)
        }
        // an id is saved once, so a request another account left for it is over
        waiting.remove(song.id)?.takeIf { owner.matches(it.owner) }?.let { earlier ->
            pending.requestedBy += earlier.requestedBy.orEmpty()
            pending.source = null
        }
        pendingSongs[song.id] = pending
        if (!quietly) setState(song.id, DownloadState.Queued)
        pending.job = scope.launch { transfer(pending) }
        if (pending.byHand) unfinishedWriter.request(REQUEST_DELAY_MS)
        return true
    }

    // goes on with what the listener asked for in this account before the app was closed or the connection was lost
    fun resumeDownloads() { scope.launch { resumeUnfinished() } }

    @Synchronized
    private fun resumeUnfinished() {
        val serverId = currentServerIdProvider()
        // a source that stayed away is asked for a single song, the others follow when that one arrives
        val asked = pendingSongs.values.mapTo(HashSet()) { it.owner }
        val open = waiting.values.map { it to it.toSong() }.filter { (entry, song) ->
            when {
                song.streamUrl.startsWith("aurora-cache:") -> true
                entry.owner in unreachable && entry.owner in asked -> false
                else -> (copiedSource(song) || serverId == entry.serverId.orEmpty() &&
                    playbackSourceProvider(song.copy(playbackSource = null, streamUrl = ""))?.providerId == song.playbackSource?.providerId)
                    .also { if (it) asked += entry.owner }
            }
        }
        if (open.isEmpty()) return
        val resumed = HashMap<OfflineBatchKey, OfflineBatch>()
        for ((entry, song) in open) {
            val quietly = entry.owner in unreachable
            waiting.remove(song.id)
            entry.requestedBy.orEmpty().forEach { queueSong(song, null, playbackSourceProvider, it, quietly = quietly) }
            entry.batches.orEmpty().forEach { key ->
                val batch = batches.getOrPut(key) {
                    OfflineBatch(key).also { batch ->
                        batch.hasPlaylistManifest = _collections.value.any { it.id == key.id && it.kind == key.kind }
                        resumed[key] = batch
                    }
                }
                queueSong(song, null, playbackSourceProvider, null, batch, quietly)
            }
            pendingSongs[song.id]?.let { it.failures = maxOf(it.failures, entry.failures) }
        }
        _offlineBatches.value = batches.keys.toSet()
        resumed.values.forEach { it.feeding = false; finishBatchIfIdle(it) }
        saveUnfinished()
    }

    fun downloadAll(songs: List<Song>): Boolean = songs.map { downloadSong(it) }.all { it }

    @Synchronized
    fun removeDownload(id: String) {
        val d = _downloads.value[id] ?: return
        runCatching { deleteAudio(d) }
        runCatching { if (d.coverPath.isNotBlank()) File(d.coverPath).delete() }
        _downloads.update { it - id }
        _states.update { it - id }
        saveIndex()
        saveUnfinished()
    }

    @Synchronized
    fun removeDownload(download: DownloadedSong): Boolean {
        if (_downloads.value[download.id] != download) return false
        removeDownload(download.id)
        return true
    }

    @Synchronized
    fun removeDownloads(ids: Collection<String>) {
        val current = _downloads.value
        removeEntries(ids.mapNotNull { current[it] })
    }

    @Synchronized
    private fun removeEntries(entries: List<DownloadedSong>) {
        val doomed = entries.filter { _downloads.value[it.id] == it }.distinctBy { it.id }
        if (doomed.isEmpty()) return
        doomed.forEach { d ->
            runCatching { deleteAudio(d) }
            runCatching { if (d.coverPath.isNotBlank()) File(d.coverPath).delete() }
        }
        val ids = doomed.mapTo(HashSet()) { it.id }
        _downloads.update { it - ids }
        _states.update { it - ids }
        saveIndex()
        saveUnfinished()
    }

    // for pages without a stored album or playlist, such as liked songs or an artist: what a downloaded album or
    // playlist lists stays, and true says that there was some
    @Synchronized
    internal fun removeLoose(page: OfflineBatchKey, ids: Collection<String>, owns: (String, DownloadOwner) -> Boolean): Boolean {
        stopOfflineBatch(page)
        val listed = listedTracks()
        val (kept, loose) = ids.toSet().partition { it in listed }
        cancelSongs(loose.filter { id -> pendingSongs[id]?.let { owns(id, it.owner) && it.requestedBy.remove(null) && !it.wanted } == true })
        val dropped = loose.toSet()
        withdraw { if (it.id in dropped && owns(it.id, it.owner)) it.copy(requestedBy = it.requestedBy.orEmpty().filterNotNullTo(HashSet())) else it }
        fun owned(id: String) = _downloads.value[id]?.takeIf { owns(id, it.owner()) }
        markLoose(kept.filterTo(HashSet()) { owned(it) != null }, false)
        removeEntries(loose.mapNotNull(::owned))
        return kept.any { owned(it) != null }
    }

    // all downloads or those of one server, together with what is still on its way
    @Synchronized
    fun clearAll(serverId: String? = null) {
        fun String?.goes() = serverId == null || orEmpty() == serverId
        batches.keys.filter { serverId == null || accountServer(it.account) == serverId }.forEach(::stopOfflineBatch)
        pendingCollections.values.removeAll { it.owner.serverId.goes() }
        cancelSongs(pendingSongs.filterValues { it.request.serverId.goes() }.keys.toList())
        waiting.values.removeAll { it.serverId.goes() }
        _collections.value.filter { it.serverId.goes() }.forEach { removeCollection(it) }
        removeDownloads(_downloads.value.values.filter { it.serverId.goes() }.map { it.id })
        saveUnfinished()
    }

    fun totalBytes(): Long = _downloads.value.values.sumOf {
        runCatching { File(it.audioPath).length() + (if (it.coverPath.isNotBlank()) File(it.coverPath).length() else 0L) }.getOrDefault(0L)
    }

    private fun folderFor(source: DownloadSource) = File(dir, source.folder).apply { mkdirs() }

    // An explicit removal can release the last request while a transfer is in flight.
    private fun stillRequested(id: String, pending: PendingSong) =
        pending.wanted || _collections.value.any { id in it.trackIds } || pendingCollections.values.any { id in it.collection.trackIds }

    private fun finishSongRequest(id: String, pending: PendingSong) {
        pendingSongs.remove(id, pending)
        pending.batches.forEach { batch -> batch.transfers--; finishBatchIfIdle(batch) }
        // finished songs are only taken off the list with the last one, a restart skips them anyway
        if (pending.byHand && pendingSongs.values.none { it.byHand }) saveUnfinished()
    }

    // copies from the device, the cache or an extension take no connection
    private fun isRemote(link: String?): Boolean =
        link == null || listOf("file:", "content:", "aurora-cache:", "aurora-extension:").none { link.startsWith(it) }

    fun needsNetwork(song: Song): Boolean = _downloads.value[song.id]?.hasAudioFile() != true &&
        isRemote(if (copiedSource(song)) song.streamUrl else runCatching { streamUrlProvider(song.id, 0, true) }.getOrNull())

    // Network, account or power settings may have changed while waiting for a transfer slot.
    private fun mayTransfer(pending: PendingSong): Boolean {
        val source = pending.source
        return if (source != null && !pending.byHand) automaticDownloadsAllowed(source)
            else !pending.request.overNetwork || networkAllowed().value == true
    }

    // an automatic download comes back with the next refresh, the listener's own wait for the connection
    private fun holdBack(pending: PendingSong): Attempt {
        val id = pending.song.id
        if (pending.byHand) {
            if (!pending.quiet) setState(id, DownloadState.Queued)
            return Attempt.HELD
        }
        finishSongRequest(id, pending)
        _states.update { it - id }
        return Attempt.ENDED
    }

    private suspend fun transfer(pending: PendingSong) {
        leftoversGone.join()
        do {
            // waiting outside the gate leaves the slots to copies that need no connection
            if (pending.request.overNetwork && synchronized(this) { pending.byHand }) networkAllowed().first { it == true }
            val result = downloadGate.withPermit { attempts(pending) }
        } while (result == Attempt.HELD)
    }

    // a lost connection is waited out in the slot, the next songs would only be lost too
    private suspend fun attempts(pending: PendingSong): Attempt {
        for (pause in retryPauses) {
            val result = doDownload(pending, mayRetry = true)
            if (result != Attempt.LOST) return result
            delay(pause)
        }
        return doDownload(pending, mayRetry = false)
    }

    private suspend fun doDownload(pending: PendingSong, mayRetry: Boolean): Attempt {
        val song = pending.song
        val request = pending.request
        synchronized(this) {
            if (pendingSongs[song.id] !== pending) return Attempt.ENDED
            if (!mayTransfer(pending)) return holdBack(pending)
            if (!pending.quiet) setState(song.id, DownloadState.Downloading(0f))
        }
        val stem = fileStem(request.serverId, song.id)
        val folder = folderFor(DownloadSource.of(song.playbackSource?.providerLabel, request.serverId))
        var staging: File? = null
        var overHttp = false
        try {
            // A provider may finish writing after cancellation. Only this attempt can touch its staging directory.
            val work = Files.createTempDirectory(folder.toPath(), TRANSFER).toFile()
            staging = work
            val audioFile = File(folder, "$stem.audio")
            val audio = File(work, "audio")
            val cover = File(work, "cover")
            val calls = object : Call.Factory {
                override fun newCall(request: Request): Call = synchronized(this@DownloadManager) {
                    if (pendingSongs[song.id] !== pending) throw CancellationException()
                    if (!mayTransfer(pending)) throw HeldBack()
                    http.newCall(request).also { pending.call = it }
                }
            }
            // resolve aurora-yt sentinel via the songs full sentinel which holds the search query
            val resolvedUrl = request.resolveUrl?.invoke(song.id, request.bitrate, request.bitrate == 0)
                ?.takeIf { it.isNotBlank() } ?: request.url
            val progress = progressReporter(song.id, pending)
            var hls = false
            fun fetch(link: String) {
                overHttp = link.startsWith("http")
                hls = HlsAudioDownload.isPlaylist(link)
                if (hls) HlsAudioDownload.download(calls, link, audio, File(work, "media"), progress)
                else downloadTo(link, audio, calls, song = true, progress)
            }
            runInterruptible {
                if (request.cached) requireNotNull(copyCached) { "Cached audio is unavailable." }(resolvedUrl, audio, progress)
                else if (request.extension) requireNotNull(copyExtension) { "Extension downloads are unavailable." }(resolvedUrl, audio, progress)
                else if (resolvedUrl.startsWith("aurora-yt://")) fetchStream(if (song.streamUrl.startsWith("aurora-yt://")) song.streamUrl else resolvedUrl, ::fetch)
                else fetch(resolvedUrl)
            }
            if (!audio.hasAudioBytes()) throw IOException("The source returned empty audio")
            val coverFile = File(folder, "$stem.jpg")
            val fetchedCover = !request.cached && song.artworkUrl.isNotBlank() && runCatching {
                runInterruptible { downloadTo(song.artworkUrl, cover, calls) {} }
            }.isSuccess
            val entry = DownloadedSong(
                id = song.id, title = song.title, artist = song.artist, album = song.album,
                albumId = song.albumId, artistId = song.artistId, durationSec = song.durationSec,
                audioPath = audioFile.absolutePath,
                coverPath = if (fetchedCover) coverFile.absolutePath else "",
                // the stitched stream is aac in mp4, and the player reads a bare m4a as lossless alac
                suffix = if (hls) "aac" else if (request.bitrate == 0) song.suffix else "mp3",
                bitrateKbps = if (request.bitrate == 0) song.bitrateKbps else request.bitrate,
                sampleRateHz = song.sampleRateHz,
                bitDepth = song.bitDepth,
                serverId = request.serverId,
                playbackSource = song.playbackSource,
                genre = song.genre,
                liked = song.liked,
                trackNumber = song.trackNumber,
                discNumber = song.discNumber,
                spokenPart = song.spokenPart,
                year = song.year,
                mbid = song.mbid.ifEmpty { null },
            )
            synchronized(this) {
                if (pendingSongs[song.id] !== pending) return Attempt.ENDED
                // a copy from the cache says nothing about its source
                if (!request.cached && unreachable.remove(pending.owner)) resumeUnfinished()
                val saved = stillRequested(song.id, pending)
                if (!saved) {
                    _states.update { it - song.id }
                } else {
                    val coverSaved = fetchedCover && runCatching {
                        Files.move(cover.toPath(), coverFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }.isSuccess
                    Files.move(audio.toPath(), audioFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    _downloads.update { it + (song.id to entry.copy(coverPath = if (coverSaved) entry.coverPath else "", liked = pending.liked,
                        loose = pending.loose.takeIf { it })) }
                    setState(song.id, DownloadState.Done)
                }
                finishSongRequest(song.id, pending)
                // a long list shares its writes, songs lost with them are fetched again
                if (saved) indexWriter.request(if (pendingSongs.isEmpty()) 0 else INDEX_DELAY_MS)
            }
            return Attempt.ENDED
        } catch (e: Exception) {
            synchronized(this) {
                if (pendingSongs[song.id] !== pending) return Attempt.ENDED
                com.aurora.music.util.AppLog.w("Downloads", "download failed: ${e.message}")
                if (!stillRequested(song.id, pending)) _states.update { it - song.id }
                else {
                    if (e is HeldBack || e !is RefusedDownloadException && !mayTransfer(pending)) return holdBack(pending)
                    val mayPass = mayPass(e, overHttp)
                    if (mayPass && mayRetry && pending.owner !in unreachable) {
                        setState(song.id, DownloadState.Queued)
                        return Attempt.LOST
                    }
                    setState(song.id, DownloadState.Failed)
                    if (mayPass) {
                        val away = !unreachable.add(pending.owner)
                        if (!away) saveUnfinished()
                        // only a song that fails while its source works, or costs its data every time, is given up
                        val brought = staging?.walk()?.any { it.isFile && it.length() > 0 } == true
                        if (brought || !away && !LostConnection.isConnectionLoss(e)) pending.failures++
                        if (pending.byHand && pending.failures < MAX_FAILURES) waiting[song.id] = pending.unfinished()
                    }
                }
                finishSongRequest(song.id, pending)
            }
            return Attempt.ENDED
        } finally {
            // fails when somebody else deletes the folder at the same moment, as the tests do
            runCatching { staging?.deleteRecursively() }
        }
    }

    // youtube refuses single streams, and all links once they have run out or the device is on another network
    private fun fetchStream(sentinel: String, fetch: (String) -> Unit) {
        var refused: RefusedDownloadException? = null
        fun opens(link: String) = try { fetch(link); true } catch (e: RefusedDownloadException) { refused = e; false }
        val links = resolveSentinel(sentinel, null)
        if (links.any(::opens) || links.isNotEmpty() && resolveSentinel(sentinel, links.first()).any(::opens)) return
        throw refused ?: RefusedDownloadException("No stream found for this track")
    }

    // a full device fails the same way every time, and every try would cost the data again
    private fun mayPass(e: Exception, overHttp: Boolean): Boolean = e is IOException && e !is RefusedDownloadException &&
        (overHttp || LostConnection.isConnectionLoss(e)) && dir.usableSpace > MIN_FREE_BYTES

    private fun fileStem(serverId: String, id: String): String = sha256Hex("$serverId\u0000$id")

    private fun progressReporter(id: String, pending: PendingSong): (Float) -> Unit {
        var last = 0f
        var lastAt = System.nanoTime()
        return { p ->
            val now = System.nanoTime()
            if ((p >= 1f && last < 1f) || (kotlin.math.abs(p - last) >= 0.01f && now - lastAt >= PROGRESS_INTERVAL_NS)) {
                last = p
                lastAt = now
                synchronized(this) {
                    if (pendingSongs[id] !== pending) throw CancellationException()
                    pending.quiet = false
                    setState(id, DownloadState.Downloading(p))
                }
            }
        }
    }

    private fun downloadTo(url: String, file: File, calls: Call.Factory = http, song: Boolean = false, onProgress: (Float) -> Unit) {
        if (url.startsWith("content://") || url.startsWith("file://")) {
            val input = openStream(url) ?: throw IOException("Missing cover")
            input.use { source -> file.outputStream().use { source.copyTo(it) } }
            onProgress(1f)
            return
        }
        if (RangedDownload.isThrottled(url)) return RangedDownload.fetch(calls, url, file, onProgress)
        val request = Request.Builder().url(url).build()
        calls.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw refusal(resp.code)
            val body = resp.body ?: throw IOException("empty body")
            if (song && resp.isErrorPage()) throw RefusedDownloadException("The source sent a page instead of the song")
            val total = body.contentLength()
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var readTotal = 0L
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        output.write(buf, 0, n)
                        readTotal += n
                        if (total > 0) onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }

    private fun Response.isErrorPage() = ErrorPage.isPage(body?.contentType()?.toString(), peekBody(ErrorPage.START_BYTES).bytes())

    private fun setState(id: String, state: DownloadState) = _states.update { it + (id to state) }

    // missing files are pruned in the background so startup skips a stat per download
    private fun loadIndex(): Map<String, DownloadedSong> = readStoreFile(indexFile) { file ->
        gson.fromJson<List<DownloadedSong>>(file.readText(), object : TypeToken<List<DownloadedSong>>() {}.type)?.associateBy { it.id }
    }.orEmpty()

    private fun dropMissingFiles() {
        val stale = _downloads.value.values.filterNot { File(it.audioPath).exists() }.associateBy { it.id }
        if (stale.isEmpty()) return
        synchronized(this) { _downloads.update { current -> current.filterNot { (id, entry) -> stale[id] === entry } } }
    }

    private fun saveIndex() = indexWriter.request()

    private fun unfinished(): List<UnfinishedDownload> = synchronized(this) {
        (waiting.values + pendingSongs.values.filter { it.byHand }.map { it.unfinished() })
            .map { it.copy(unreachable = it.owner in unreachable) }
    }

    private fun saveUnfinished() = unfinishedWriter.request()

    private fun loadUnfinished(): MutableMap<String, UnfinishedDownload> = readStoreFile(unfinishedFile) { file ->
        gson.fromJson<List<UnfinishedDownload?>>(file.readText(), object : TypeToken<List<UnfinishedDownload>>() {}.type)
            ?.filterNotNull()?.filter { it.id.isNotBlank() && it.wanted }?.associateByTo(LinkedHashMap()) { it.id }
    } ?: LinkedHashMap()

    // for an app that is about to close
    fun flushNow() = listOf(indexWriter, collectionsWriter, unfinishedWriter).forEach { it.write() }

    private fun loadCollections(): List<DownloadedCollection> = readStoreFile(collectionsFile) {
        gson.fromJson<List<DownloadedCollection>>(it.readText(), object : TypeToken<List<DownloadedCollection>>() {}.type)
    }.orEmpty()

    private fun saveCollections() = collectionsWriter.request()

    private inner class ConflatedWrite(private val file: File, private val content: () -> Any?) {
        private val changed = AtomicBoolean(false)
        private val soon = AtomicBoolean(false)
        private val later = AtomicBoolean(false)

        // changes within the delay share one write
        fun request(delayMs: Long = 0) {
            changed.set(true)
            val scheduled = if (delayMs > 0) later else soon
            if (scheduled.compareAndSet(false, true)) scope.launch {
                delay(delayMs)
                scheduled.set(false)
                write()
            }
        }

        fun write() {
            synchronized(this) {
                if (!changed.getAndSet(false)) return
                runCatching { content()?.let { persist(file, gson.toJson(it).toByteArray(Charsets.UTF_8)) } ?: file.delete() }
            }
        }
    }

    private companion object {
        const val PARALLEL_DOWNLOADS = 3
        const val PROGRESS_INTERVAL_NS = 250_000_000L
        const val TRANSFER = "transfer_"
        const val COVER = "cover_"
        const val COVER_PART = ".part"
        const val REMOVED = ".removed"
        const val INDEX_DELAY_MS = 10_000L
        const val REQUEST_DELAY_MS = 1_000L
        const val MIN_FREE_BYTES = 32L * 1024 * 1024
        const val MAX_FAILURES = 3
        // about a minute and a half: a server restarting, or a phone moving to another network
        val RETRY_PAUSES_MS = listOf(2_000L, 5_000L, 15_000L, 60_000L)
        val ALWAYS_ALLOWED: StateFlow<Boolean?> = MutableStateFlow(true)
    }
}
