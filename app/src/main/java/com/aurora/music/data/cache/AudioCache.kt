package com.aurora.music.data.cache

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Util
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.aurora.music.data.ErrorPage
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.remote.YouTubeServers
import com.aurora.music.data.sha256Hex
import com.aurora.music.data.stripMergeNamespace
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.cover
import com.aurora.music.playback.LostConnection
import com.aurora.music.playback.StreamFailover
import com.aurora.music.playback.spokenPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class AudioCacheStatus(val bytes: Long = 0, val tracks: Int = 0, val ready: Boolean = false, val failed: Boolean = false)

/** One cache shared by the player and its crossfade/mix decks. Initialization and scans stay off the UI thread. */
class AudioCache(context: Context, private val settings: SettingsStore?,
    private val offline: () -> Boolean = { false }, directory: File = File(context.cacheDir, "audio-streams"),
    private val signed: (String) -> String = { it }) {
    private val app = context.applicationContext
    private val root = directory
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updates = Channel<Unit>(Channel.CONFLATED)
    private val generation = AtomicLong()
    // how often each song was dropped
    private val drops = ConcurrentHashMap<String, Long>()
    private val pending = ConcurrentHashMap<String, CachedTrack>()
    private val gson = ServerLinks.gson
    @Volatile private var prefs = AudioCachePrefs()
    private val evictor = ResizableCacheEvictor(prefs.limitBytes) { updates.trySend(Unit) }
    private val storage by lazy { SimpleCache(root, evictor, StandaloneDatabaseProvider(app)) }
    private val mutableStatus = MutableStateFlow(AudioCacheStatus())
    val status = mutableStatus.asStateFlow()
    private val mutableSongs = MutableStateFlow<List<Song>>(emptyList())
    val songs = mutableSongs.asStateFlow()
    // the same by their key, as a queue of thousands asks for each of its songs
    private class Kept(val songs: Map<String, Song> = emptyMap()) { val ids = songs.values.mapTo(HashSet()) { stripMergeNamespace(it.id) } }
    @Volatile private var kept = Kept()

    init {
        scope.launch {
            try {
                settings?.audioCachePrefs?.first()?.let { prefs = it }
                storage.checkInitialization()
                evictor.resize(storage, prefs.limitBytes)
                refresh()
                launch {
                    for (event in updates) { delay(2_000); refresh() }
                }
                settings?.audioCachePrefs?.collect { configure(it) }
            } catch (_: Exception) { mutableStatus.value = AudioCacheStatus(failed = true) }
        }
    }

    suspend fun configure(value: AudioCachePrefs) = withContext(Dispatchers.IO) {
        prefs = value
        evictor.resize(storage, value.limitBytes)
        refresh()
    }

    /** Stable account + resource identity; credentials never become filenames. */
    fun prepare(item: MediaItem): MediaItem {
        val config = item.localConfiguration ?: return item
        if (config.uri.scheme == SCHEME) return item.buildUpon().setCustomCacheKey(config.uri.host).build()
        val extras = item.mediaMetadata.extras
        if (config.uri.scheme !in listOf("http", "https", "aurora-yt") ||
            extras?.getString("aurora.rules.source") == RuleSource.RADIO.name ||
            (extras?.getInt("aurora.durationSec") ?: 0) <= 0 || config.drmConfiguration != null ||
            Util.inferContentTypeForUriAndMimeType(config.uri, config.mimeType) != C.CONTENT_TYPE_OTHER) return item
        val link = ServerLinks.withoutLogin(config.uri.toString())
        val provider = extras?.getString("aurora.rules.provider").orEmpty()
        val key = keyFor(link, provider)
        val track = CachedTrack.from(item)
        pending[key] = track
        // Queue rebuilding can register many tracks; only opened tracks need persistent metadata.
        if (pending.size > 4096) pending.keys.firstOrNull { it != key }?.let(pending::remove)
        val cached = if (offline()) whole(track.id.orEmpty(), link, provider) else null
        return item.buildUpon().setCustomCacheKey(key).apply { if (cached != null) setUri(cached.streamUrl) }.build()
    }

    /** Whether all of the song is here under the address it has, so it plays without a connection. */
    fun holds(song: Song): Boolean = whole(song.id, song.streamUrl, song.playbackSource?.providerId.orEmpty()) != null

    // the second address is where [storedKey] finds a server's song of an older version. it takes a look at the accounts, so only for a song that is here
    private fun whole(id: String, link: String, provider: String): Song? = kept.let { here ->
        here.songs[keyFor(link, provider)] ?: if (stripMergeNamespace(id) in here.ids) here.songs[keyFor(signed(link), provider)] else null
    }

    // streams knows which files can answer for a song now
    fun factory(upstream: DataSource.Factory, streams: StreamFailover = StreamFailover()): DataSource.Factory = DataSource.Factory {
        object : DataSource {
            private var source: DataSource? = null
            private var reader: Reader? = null
            private val listeners = mutableListOf<TransferListener>()
            override fun addTransferListener(listener: TransferListener) { listeners += listener; source?.addTransferListener(listener) }
            override fun open(dataSpec: DataSpec): Long = try { start(dataSpec) } catch (changed: FileChanged) {
                // starting over is fine as long as nothing was read of the former file
                if (dataSpec.position > 0) throw changed
                close()
                start(dataSpec)
            }
            private fun start(dataSpec: DataSpec): Long {
                val cacheOnly = dataSpec.uri.scheme == SCHEME
                val key = if (cacheOnly) dataSpec.uri.host else dataSpec.key
                var spec = dataSpec
                val registered = key != null && (cacheOnly ||
                    (dataSpec.uri.scheme in listOf("http", "https", "aurora-yt") && pending.containsKey(key)))
                if (!registered) {
                    if (cacheOnly) throw IOException("Cached audio is unavailable")
                    source = upstream.createDataSource()
                } else {
                    val online = !cacheOnly && !offline()
                    val record = pending[key!!]
                    var entry: String = key
                    val cache = try {
                        storage.also {
                            it.checkInitialization()
                            entry = storedKey(it, key, dataSpec.uri.toString(), record?.provider.orEmpty())
                            if (online && !fits(it, key, entry, dataSpec.uri.toString(), streams)) drop(it, entry)
                        }
                    } catch (error: Exception) {
                        if (!online) throw IOException("Cached audio is unavailable", error)
                        null
                    }
                    source = if (cache == null) upstream.createDataSource() else {
                        spec = dataSpec.buildUpon().setKey(entry).build()
                        if (prefs.enabled && record != null) {
                            runCatching { cache.applyContentMetadataMutations(entry, ContentMetadataMutations().set(TRACK_METADATA, gson.toJson(record))) }
                        }
                        val current = Reader(cache, entry)
                        reader = current
                        CacheDataSource.Factory().setCache(cache)
                            .setUpstreamDataSourceFactory(if (online) DataSource.Factory { Watched(upstream.createDataSource(), current) } else null)
                            .setCacheWriteDataSinkFactory(if (cacheOnly || !prefs.enabled) null else DataSink.Factory { guardedSink(current) })
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                            .createDataSource()
                    }
                }
                listeners.forEach { source!!.addTransferListener(it) }
                return source!!.open(spec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(source).read(buffer, offset, length)
            override fun getUri(): Uri? = source?.uri
            override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()
            override fun close() { try { source?.close() } finally { reader?.closed(); reader = null; source = null; updates.trySend(Unit) } }
        }
    }

    // older versions cached a server's song under its address with the login inside
    private fun storedKey(cache: SimpleCache, key: String, link: String, provider: String): String {
        if (!ServerLinks.needsLogin(link)) return key
        val stored = cache.keys
        return if (key in stored) key else keyFor(signed(link), provider).takeIf { it in stored } ?: key
    }

    // another video or format may answer for a song now, and a part of one file continued with another breaks at that spot every time
    private fun fits(cache: SimpleCache, key: String, entry: String, url: String, streams: StreamFailover): Boolean {
        val file = cache.getContentMetadata(entry).get(FILE_METADATA, null as String?)
            // older versions didn't note the file: a server's link names it, a youtube song may have been any of them
            ?: return cache.getCachedSpans(entry).isEmpty() || key == keyFor(ServerLinks.withoutLogin(url), pending[key]?.provider.orEmpty())
        return streams.prefer(url) { StreamFile.of(it) == file }
    }

    // the entry outlives its parts while a loader holds one, and would hand the old length on to the next file
    private fun drop(cache: SimpleCache, key: String) = synchronized(cache) {
        drops.merge(key, 1L) { before, one -> before + one }
        cache.removeResource(key)
        if (key in cache.keys) cache.applyContentMetadataMutations(key, ContentMetadataMutations()
            .remove(ContentMetadata.KEY_CONTENT_LENGTH).remove(ContentMetadata.KEY_REDIRECTED_URI).remove(FILE_METADATA))
    }

    // the player doesn't retry a missing file, it opens the song again: its next bytes have to come from the start of the new one
    private class FileChanged : FileNotFoundException("Another file answers for this song now")

    // one reading of a song, whose bytes are kept as long as nothing dropped the song meanwhile
    private inner class Reader(private val cache: SimpleCache, val key: String) {
        private var epoch = now()
        // what came isn't the song: the player still gets it, but none of it may stay
        private var unfit = false
        val keeps get() = !unfit && epoch == now()

        private fun now() = generation.get() + (drops[key] ?: 0L)

        private fun giveUp() { if (epoch == now()) { drop(cache, key); epoch = now() } }

        // before the first byte is kept
        fun opened(requested: DataSpec, source: DataSource) = synchronized(cache) {
            if (!keeps) return@synchronized
            fun header(name: String) = source.responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
            val file = StreamFile.of((source.uri?.takeIf { YouTubeServers.isMedia(it.host) } ?: requested.uri).toString())
            unfit = file == null || ErrorPage.isPage(header("Content-Type"))
            if (file == null || unfit) return@synchronized
            val metadata = cache.getContentMetadata(key)
            val known = metadata.get(FILE_METADATA, null as String?)
            val length = ContentMetadata.getContentLength(metadata)
            val total = HttpUtil.getDocumentSize(header("Content-Range"))
            if (known != null && known != file || length > 0 && total > 0 && total != length) {
                giveUp()
                throw FileChanged()
            }
            if (known == null && prefs.enabled) cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(FILE_METADATA, file))
        }

        // without the rest of its file the start is of no use
        fun refused(error: HttpDataSource.InvalidResponseCodeException) {
            if (error.responseCode == 416 || YouTubeServers.isMedia(error.dataSpec.uri.host) && !LostConnection.isTemporary(error.responseCode)) giveUp()
        }

        fun failed() { unfit = true }

        fun closed() { if (unfit) runCatching { giveUp() } }
    }

    private class Watched(private val source: DataSource, private val reader: Reader) : DataSource by source {
        override fun open(dataSpec: DataSpec): Long {
            val length = try { source.open(dataSpec) } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (dataSpec.position > 0) runCatching { reader.refused(e) }
                throw e
            }
            try { reader.opened(dataSpec, source) } catch (e: FileChanged) { throw e } catch (_: Exception) { reader.failed() }
            return length
        }
        // delegation leaves java's default methods out
        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    }

    private fun guardedSink(reader: Reader): DataSink = object : DataSink {
        private var sink: CacheDataSink? = null
        private var bytesUntilSpaceCheck = 0
        override fun open(dataSpec: DataSpec) {
            if (!reader.keeps || !prefs.enabled || root.usableSpace < FREE_SPACE_RESERVE || dataSpec.length > prefs.limitBytes) return
            val candidate = CacheDataSink(storage, 1024 * 1024L)
            try { candidate.open(dataSpec); sink = candidate }
            catch (_: IOException) { runCatching { candidate.close() } }
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            bytesUntilSpaceCheck -= length
            val lowSpace = if (bytesUntilSpaceCheck <= 0) {
                bytesUntilSpaceCheck = 1024 * 1024
                root.usableSpace < FREE_SPACE_RESERVE
            } else false
            if (!reader.keeps || !prefs.enabled || lowSpace) {
                close()
                return
            }
            try { sink?.write(buffer, offset, length) } catch (_: Exception) { close() }
        }
        override fun close() {
            val active = sink ?: return
            sink = null
            // closing still adds the last piece, which nobody may read when the song was dropped
            synchronized(storage) {
                try { active.close() } catch (_: Exception) { /* Caching must not interrupt the stream. */ } finally {
                    if (!reader.keeps) runCatching { storage.removeResource(reader.key) }
                    updates.trySend(Unit)
                }
            }
        }
    }

    // a track whose youtube match changed must not keep playing the old video's audio
    fun forget(songId: String) { scope.launch {
        val id = stripMergeNamespace(songId)
        synchronized(storage) {
            storage.keys.toList().filter { key ->
                runCatching { gson.fromJson(storage.getContentMetadata(key).get(TRACK_METADATA, ""), CachedTrack::class.java) }.getOrNull()
                    ?.id?.let { stripMergeNamespace(it) } == id
            }.forEach { drop(storage, it) }
        }
        refresh()
    } }

    suspend fun clear() = withContext(Dispatchers.IO) {
        generation.incrementAndGet()
        synchronized(storage) { storage.keys.toList().forEach { drop(storage, it) } }
        refresh()
    }

    /** Promote a complete cache entry to an explicit download without fetching it again. */
    fun copyTo(uri: String, file: File, progress: (Float) -> Unit) {
        require(Uri.parse(uri).scheme == SCHEME)
        val source = factory(DataSource.Factory { throw IOException("Cached audio is unavailable") }).createDataSource()
        try {
            val length = source.open(DataSpec.Builder().setUri(uri).build())
            if (length <= 0) throw IOException("Cached audio is incomplete")
            var copied = 0L
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = source.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    copied += count
                    progress((copied.toFloat() / length).coerceIn(0f, 1f))
                }
            }
            if (copied != length) throw IOException("Cached audio is incomplete")
        } finally { source.close() }
    }

    internal suspend fun refresh() = withContext(Dispatchers.IO) {
        val cache = storage
        synchronized(cache) {
            val available = cache.keys.mapNotNull { key ->
                val metadata = cache.getContentMetadata(key)
                val length = ContentMetadata.getContentLength(metadata)
                if (length <= 0 || !cache.isCached(key, 0, length)) return@mapNotNull null
                val record = runCatching { gson.fromJson(metadata.get(TRACK_METADATA, ""), CachedTrack::class.java) }.getOrNull()
                    ?: return@mapNotNull null
                record.toSong(key)?.let { key to it }
            }.toMap()
            kept = Kept(available)
            mutableSongs.value = available.values.sortedBy { it.title }
            mutableStatus.value = AudioCacheStatus(cache.cacheSpace, available.size, ready = true)
        }
    }

    internal fun release() { scope.cancel(); storage.release() }

    companion object {
        const val SCHEME = "aurora-cache"
        private const val TRACK_METADATA = "custom_aurora_track_v1"
        private const val FILE_METADATA = "custom_aurora_file_v1"
        private const val FREE_SPACE_RESERVE = 64 * 1024 * 1024L
        internal fun keyFor(uri: String, provider: String): String = sha256Hex("$provider\u0000$uri")
    }
}

private data class CachedTrack(
    val id: String? = null, val title: String? = null, val artist: String? = null, val album: String? = null,
    val albumId: String? = null, val artistId: String? = null, val artwork: String? = null,
    val duration: Int? = null, val suffix: String? = null, val provider: String? = null,
    val providerLabel: String? = null, val sourceAlbum: String? = null, val trackGain: Float? = null, val albumGain: Float? = null,
    val spokenPart: SpokenPart? = null, val trackPeak: Float? = null, val albumPeak: Float? = null,
) {
    fun toSong(key: String): Song? {
        if (id.isNullOrBlank() || title.isNullOrBlank() || (duration ?: 0) <= 0) return null
        return Song(id, title, artist.orEmpty(), album.orEmpty(), artwork.orEmpty(), duration ?: 0,
            streamUrl = "${AudioCache.SCHEME}://$key", albumId = albumId.orEmpty(), artistId = artistId.orEmpty(),
            suffix = suffix.orEmpty(), replayGainTrack = trackGain ?: 0f, replayGainAlbum = albumGain ?: 0f,
            playbackSource = PlaybackSourceIdentity(provider, providerLabel, RuleSource.STREAM, sourceAlbum), spokenPart = spokenPart,
            replayGainTrackPeak = trackPeak ?: 0f, replayGainAlbumPeak = albumPeak ?: 0f)
    }
    companion object {
        fun from(item: MediaItem): CachedTrack {
            val metadata = item.mediaMetadata
            val extras = metadata.extras
            return CachedTrack(extras?.getString("aurora.songId") ?: item.mediaId, metadata.title?.toString(),
                metadata.artist?.toString(), metadata.albumTitle?.toString(), extras?.getString("aurora.albumId"),
                extras?.getString("aurora.artistId"), metadata.cover(), extras?.getInt("aurora.durationSec"),
                extras?.getString("aurora.rules.container"), extras?.getString("aurora.rules.provider"),
                extras?.getString("aurora.rules.providerLabel"), extras?.getString("aurora.rules.album"),
                extras?.getFloat("rgTrack"), extras?.getFloat("rgAlbum"), extras.spokenPart(),
                extras?.getFloat("rgTrackPeak"), extras?.getFloat("rgAlbumPeak"))
        }
    }
}
