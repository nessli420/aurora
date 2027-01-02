package com.aurora.music.desktop.audio

import com.aurora.music.R
import com.aurora.music.data.remote.AudiobookshelfMediaAccess
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.ErrorPage
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.cache.AudioCachePrefs
import com.aurora.music.data.isPodcast
import com.aurora.music.data.isRadio
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.LostConnection
import com.aurora.music.util.AppLog
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class AudioCacheStatus(val bytes: Long = 0, val tracks: Int = 0, val ready: Boolean = false, val failed: Boolean = false)

// streamed songs pass through a loopback proxy that downloads each one once; ffmpeg reads the download as it
// fills, and a finished file plays straight from disk next time, offline included
class AudioCache(
    private val root: File,
    http: OkHttpClient,
    private val settings: SettingsStore?,
    private val offline: () -> Boolean = { false },
    private val best: () -> Boolean = { false },
    private val abandonedAfterMs: Long = 10_000,
    private val limitOf: (AudioCachePrefs) -> Long = { it.limitBytes },
) : AutoCloseable {
    private val http = http.newBuilder().retryOnConnectionFailure(true).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = ServerLinks.gson
    private val generation = AtomicLong()
    private val downloads = ConcurrentHashMap<String, Download>()
    private val byToken = ConcurrentHashMap<String, Download>()
    // FFmpeg can reopen a URL when seeking. The account credential and the check of the server stay inside the HTTP client.
    private val mediaRoutes = object : LinkedHashMap<String, ResolvedStream>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedStream>?): Boolean = size > 2048
    }
    private val readers = ConcurrentHashMap<String, Int>()
    @Volatile private var prefs = AudioCachePrefs()
    @Volatile private var server: HttpServer? = null
    private val mutableStatus = MutableStateFlow(AudioCacheStatus())
    val status: StateFlow<AudioCacheStatus> = mutableStatus.asStateFlow()
    private val mutableSongs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = mutableSongs.asStateFlow()

    init {
        scope.launch {
            try {
                root.mkdirs()
                // a download cut short by a crash never got its record, so its audio is only a leftover
                root.listFiles { f -> f.extension == AUDIO && !File(root, f.nameWithoutExtension + ".$RECORD").isFile }?.forEach { it.delete() }
                refresh()
                settings?.audioCachePrefs?.collect { configure(it) }
            } catch (e: Exception) {
                AppLog.w(TAG, "Audio cache unavailable", e)
                mutableStatus.value = AudioCacheStatus(failed = true)
            }
        }
    }

    suspend fun configure(value: AudioCachePrefs) = withContext(Dispatchers.IO) {
        prefs = value
        if (!value.enabled) downloads.values.forEach { it.cancel() }
        evict()
        refresh()
    }

    fun resolve(song: Song, upstream: () -> ResolvedStream): ResolvedStream {
        if (song.streamUrl.startsWith("$SCHEME://")) {
            val key = song.streamUrl.substringAfter("://")
            return complete(key)?.let { ResolvedStream(desktopFileUri(it.path)) } ?: throw IOException("Cached audio is unavailable")
        }
        val key = keyFor(song) ?: return checked(song, upstream())
        complete(key, song)?.takeIf { offline() || record(key)?.goodEnoughFor(song, best()) == true }?.let { file ->
            touch(key)
            return ResolvedStream(desktopFileUri(file.path))
        }
        // a queue from before the switch still holds songs that would have to be fetched
        if (offline() && !song.isRadio() && song.streamUrl.trim().substringBefore(':', "").length > 1) {
            throw IOException("${appString(R.string.text_offline_mode_66cf31)} · ${appString(R.string.playback_song_failed, song.title)}")
        }
        val stream = upstream()
        if (!prefs.enabled || song.durationSec <= 0 || song.isRadio() || !progressive(stream.url)) return checked(song, stream)
        if (root.usableSpace < FREE_SPACE_RESERVE) return checked(song, stream)
        // what is still loading under this key may be the song that plays, so it can't be replaced yet
        if (downloads[key]?.let { it.finished || it.cancelled || it.record.isFor(song) && it.record.goodEnoughFor(song, best()) } == false) return checked(song, stream)
        val download = downloads.compute(key) { _, existing -> existing?.takeIf { !it.finished && !it.cancelled } ?: Download(key, stream, song, existing) }!!
        byToken[download.token] = download
        download.start()
        stopSkipped(download)
        return ResolvedStream("http://127.0.0.1:${port()}/a/${download.token}")
    }

    // skipping through a list would leave a download behind for every song on the way, all of them slowing down the one that is played
    private fun stopSkipped(current: Download) {
        val running = downloads.values.filterNot { it.cancelled }
        running.filter { it !== current }.mapNotNull { download -> download.unreadNanos()?.let { it to download } }
            .sortedByDescending { it.first }.take((running.size - MAX_DOWNLOADS).coerceAtLeast(0)).forEach { it.second.cancel() }
    }

    // a song already on disk, for work like analysis that should neither stream nor fill the cache
    fun local(song: Song): ResolvedStream? = keyFor(song)?.let { complete(it, song) }?.let { ResolvedStream(desktopFileUri(it.path)) }

    // a track whose youtube match changed must not keep playing the old video's audio. The change usually comes while
    // the wrong song is still streaming in, so its download is stopped before it can finish into the cache, and the
    // record goes even when a player holds the audio open: without it the entry no longer counts as cached, and the
    // orphaned audio is swept on the next start
    fun forget(songId: String): kotlinx.coroutines.Job = scope.launch {
        val id = com.aurora.music.data.stripMergeNamespace(songId)
        fun same(recordId: String?) = recordId?.let { com.aurora.music.data.stripMergeNamespace(it) } == id
        downloads.values.filter { same(it.songId) }.forEach { it.cancel() }
        records().filter { (_, record) -> same(record.id) }.forEach { (key, _) ->
            File(root, "$key.$RECORD").delete()
            if (readers[key] == null) File(root, "$key.$AUDIO").delete()
        }
        refresh()
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        generation.incrementAndGet()
        downloads.values.forEach { it.cancel() }
        root.listFiles()?.forEach { file -> if (readers[file.nameWithoutExtension] == null) file.delete() }
        refresh()
    }

    // promotes a finished cache entry to an explicit download without fetching it again
    fun copyTo(uri: String, file: File, progress: (Float) -> Unit) {
        val source = complete(uri.substringAfter("://")) ?: throw IOException("Cached audio is unavailable")
        val length = source.length()
        var copied = 0L
        source.inputStream().use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    copied += count
                    progress((copied.toFloat() / length).coerceIn(0f, 1f))
                }
            }
        }
        if (copied != length) throw IOException("Cached audio is incomplete")
    }

    override fun close() {
        downloads.values.forEach { it.cancel() }
        server?.stop(0)
        scope.cancel()
    }

    private fun complete(key: String, song: Song? = null): File? {
        val record = record(key)?.takeIf { it.length > 0 && (song == null || it.isFor(song)) } ?: return null
        return File(root, "$key.$AUDIO").takeIf { it.isFile && it.length() == record.length }
    }

    private fun record(key: String): Record? =
        File(root, "$key.$RECORD").takeIf { it.isFile }?.let { runCatching { gson.fromJson(it.readText(), Record::class.java) }.getOrNull() }

    private fun touch(key: String) {
        File(root, "$key.$RECORD").setLastModified(System.currentTimeMillis())
    }

    private fun records(): List<Pair<String, Record>> = root.listFiles { f -> f.extension == RECORD }.orEmpty().mapNotNull { file ->
        val key = file.nameWithoutExtension
        val record = record(key) ?: return@mapNotNull null
        if (complete(key) == null) null else key to record
    }

    private fun refresh() {
        val entries = records()
        mutableSongs.value = entries.mapNotNull { (key, record) -> record.toSong(key) }.sortedBy { it.title }
        mutableStatus.value = AudioCacheStatus(entries.sumOf { it.second.length }, entries.size, ready = true)
    }

    // least recently played goes first; a file someone is still reading is left for next time
    private fun evict() {
        val entries = records().sortedBy { File(root, "${it.first}.$RECORD").lastModified() }.toMutableList()
        var total = entries.sumOf { it.second.length }
        while (total > limitOf(prefs) && entries.isNotEmpty()) {
            val (key, record) = entries.removeAt(0)
            if (readers[key] != null) continue
            File(root, "$key.$RECORD").delete()
            File(root, "$key.$AUDIO").delete()
            total -= record.length
        }
    }

    fun authenticatedStream(url: String): ResolvedStream {
        require(AudiobookshelfMediaAccess.marked(url))
        return routed(ResolvedStream(url))
    }

    /**
     * What ffmpeg may open for [stream]. An https link, which often holds a login, goes through the app's own client: only
     * that one knows whose certificates the listener trusts. Ffmpeg opens playlists and stations itself, they have no login.
     */
    fun checked(song: Song, stream: ResolvedStream): ResolvedStream =
        if (stream.url.startsWith("https://", ignoreCase = true) && !song.isRadio() && progressive(stream.url)) routed(stream) else stream

    private fun routed(stream: ResolvedStream): ResolvedStream {
        val token = synchronized(mediaRoutes) {
            UUID.randomUUID().toString().also { mediaRoutes[it] = stream }
        }
        return ResolvedStream("http://127.0.0.1:${port()}/media/$token")
    }

    @Synchronized private fun port(): Int {
        server?.let { return it.address.port }
        val created = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        created.answer("/a/") { exchange -> serve(exchange) }
        created.answer("/media/") { exchange ->
            exchange.use {
                val stream = synchronized(mediaRoutes) { mediaRoutes[exchange.requestURI.path.removePrefix("/media/")] }
                if (stream == null || exchange.requestMethod !in setOf("GET", "HEAD")) {
                    exchange.sendResponseHeaders(404, -1)
                } else {
                    val request = stream.request(exchange.requestHeaders.getFirst("Range"), exchange.requestMethod)
                    try { passthrough(exchange, request) } catch (e: IOException) { broken(exchange, e) }
                }
            }
        }
        created.executor = Executors.newCachedThreadPool { runnable -> Thread(runnable, "aurora-cache").apply { isDaemon = true } }
        created.start()
        server = created
        return created.address.port
    }

    // unless it is told that the connection closes, ffmpeg seeks on it: it first reads the rest of the song, which may still
    // be loading, and then finds nobody there
    private fun HttpServer.answer(path: String, handler: (HttpExchange) -> Unit) = createContext(path) { exchange ->
        exchange.responseHeaders.set("Connection", "close")
        handler(exchange)
    }

    private fun serve(exchange: HttpExchange) {
        exchange.use {
            val download = byToken[exchange.requestURI.path.substringAfter("/a/")] ?: return exchange.sendResponseHeaders(404, -1)
            val range = exchange.requestHeaders.getFirst("Range")
            val start = range?.let { RANGE.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
            val end = range?.let { RANGE.find(it)?.groupValues?.get(2)?.takeIf(String::isNotEmpty)?.toLongOrNull() }
            download.readers(+1)
            try {
                val ready = download.awaitLength()
                val older = if (ready) null else download.older()
                if (older == null && (!ready || !download.covers(start))) return passthrough(exchange, download, range)
                readers.merge(download.key, 1, Int::plus)
                try {
                    if (older != null) fromFile(exchange, older, older.length(), null, start, end, range != null) { older.length() }
                    else fromFile(exchange, download.file, download.length, download.contentType, start, end, range != null, download::awaitBeyond)
                } finally { readers.computeIfPresent(download.key) { _, n -> (n - 1).takeIf { it > 0 } } }
            } catch (e: IOException) {
                // the player hung up, usually to seek; the download carries on for a while, in case it comes back
                broken(exchange, e)
            } finally {
                download.readers(-1)
            }
        }
    }

    // when the source is only out of reach the player is hung up on, and waits for it; a source that is refused won't get any better
    private fun broken(exchange: HttpExchange, cause: IOException) {
        if (exchange.responseCode == -1 && !LostConnection.isConnectionLoss(cause)) exchange.sendResponseHeaders(403, -1)
    }

    private fun fromFile(exchange: HttpExchange, source: File, total: Long, contentType: String?, start: Long, requestedEnd: Long?, ranged: Boolean, awaitBeyond: (Long) -> Long) {
        val last = (requestedEnd ?: (total - 1)).coerceAtMost(total - 1)
        if (start > last) {
            exchange.responseHeaders.add("Content-Range", "bytes */$total")
            return exchange.sendResponseHeaders(416, -1)
        }
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        contentType?.let { exchange.responseHeaders.add("Content-Type", it) }
        if (ranged) exchange.responseHeaders.add("Content-Range", "bytes $start-$last/$total")
        exchange.sendResponseHeaders(if (ranged) 206 else 200, last - start + 1)
        RandomAccessFile(source, "r").use { file ->
            var position = start
            val buffer = ByteArray(64 * 1024)
            while (position <= last) {
                val available = awaitBeyond(position)
                if (available <= position) throw IOException("Download stopped")
                file.seek(position)
                val count = file.read(buffer, 0, minOf(buffer.size.toLong(), available - position, last - position + 1).toInt())
                if (count <= 0) throw IOException("Download stopped")
                exchange.responseBody.write(buffer, 0, count)
                position += count
            }
        }
    }

    // a seek far past the download, or a download that failed, goes straight to the source
    private fun passthrough(exchange: HttpExchange, download: Download, range: String?) {
        passthrough(exchange, download.stream.request(range))
    }

    private fun passthrough(exchange: HttpExchange, request: Request) {
        http.newCall(request).execute().use { response ->
            listOf("Content-Type", "Content-Range", "Accept-Ranges").forEach { name -> response.header(name)?.let { exchange.responseHeaders.add(name, it) } }
            val body = response.body
            if (request.method == "HEAD") {
                response.header("Content-Length")?.let { exchange.responseHeaders.set("Content-Length", it) }
                exchange.sendResponseHeaders(response.code, -1)
                return
            }
            val length = body?.contentLength() ?: -1L
            exchange.sendResponseHeaders(response.code, if (length < 0) 0 else if (length == 0L) -1 else length)
            body?.byteStream()?.copyTo(exchange.responseBody, 64 * 1024)
        }
    }

    private fun ResolvedStream.request(range: String?, method: String = "GET"): Request = Request.Builder().url(url).method(method, null).apply {
        headers.forEach { (name, value) -> header(name, value) }
        userAgent?.let { header("User-Agent", it) }
        range?.let { header("Range", it) }
    }.build()

    private inner class Download(val key: String, val stream: ResolvedStream, private val song: Song, private var previous: Download?) {
        val token: String = UUID.randomUUID().toString()
        val record = Record.of(song, best())
        val file = File(root, "$key.$AUDIO")
        val songId: String? get() = record.id
        private val lock = Object()
        private val epoch = generation.get()
        @Volatile var length = -1L
            private set
        @Volatile var contentType: String? = null
            private set
        @Volatile private var written = 0L
        @Volatile private var failed = false
        @Volatile private var refused = false
        @Volatile var cancelled = false
            private set
        // between two tries of a dropped connection; whoever reads along should hear of it instead of waiting too
        @Volatile private var waiting = false
        @Volatile var finished = false
            private set
        @Volatile private var started = false
        @Volatile private var call: Call? = null
        private val done = CountDownLatch(1)
        private var reading = 0
        private var unreadSince = System.nanoTime()

        @Synchronized fun start() {
            if (started) return
            started = true
            Thread({ run() }, "aurora-cache-download").apply { isDaemon = true }.start()
        }

        fun cancel() {
            cancelled = true
            call?.cancel()
            signal()
        }

        fun readers(change: Int) = synchronized(lock) {
            reading += change
            unreadSince = System.nanoTime()
        }

        /** How long nobody has listened to it, null while somebody does. */
        fun unreadNanos(): Long? = synchronized(lock) { if (reading > 0) null else System.nanoTime() - unreadSince }

        private fun wanted(): Boolean {
            if ((unreadNanos() ?: 0) > abandonedAfterMs * 1_000_000) cancel()
            return !cancelled
        }

        fun awaitLength(): Boolean = synchronized(lock) {
            val deadline = System.currentTimeMillis() + 20_000
            while (length < 0 && !failed && !cancelled && System.currentTimeMillis() < deadline) lock.wait(250)
            length > 0 && !failed
        }

        /** The copy that this one was to replace, once the source has turned out not to answer. */
        fun older(): File? = if (refused) complete(key, song) else null

        fun covers(position: Long): Boolean = !failed && !cancelled && position < length && position <= written + LOOKAHEAD

        fun awaitBeyond(position: Long): Long = synchronized(lock) {
            while (written <= position && !failed && !cancelled && !finished && !waiting) lock.wait(250)
            if (failed || cancelled) minOf(written, position) else written
        }

        private fun signal() = synchronized(lock) { lock.notifyAll() }

        private fun pause(ms: Long) = synchronized(lock) {
            waiting = true
            lock.notifyAll()
            val until = System.nanoTime() + ms * 1_000_000
            while (!cancelled) {
                val left = (until - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                lock.wait(left)
            }
            waiting = false
        }

        private fun run() {
            // an older copy may be playing, so it is replaced and never written over, and only once the source has answered
            val out = lazy {
                if (!removeOlder()) throw IOException("The older copy is in use")
                File(root, "$key.$RECORD").delete()
                RandomAccessFile(file, "rw")
            }
            try {
                // a stopped download of the same song still has to let go of the file
                previous?.done?.await(20, TimeUnit.SECONDS)
                previous = null
                try {
                    var tries = 0
                    while (wanted() && (length < 0 || written < length)) {
                        val before = written
                        try {
                            fetch(out)
                        } catch (e: IOException) {
                            if (written > before) tries = 0
                            // a dropped connection costs a pause, not the song. Without a first answer the player asks the source itself
                            val wait = if (length < 0) null else LostConnection.retryDelayMs(e, ++tries, online = true, (e as? HttpError)?.code)
                            pause(wait ?: throw e)
                        }
                    }
                    if (cancelled || written != length) throw IOException("Incomplete")
                } finally {
                    if (out.isInitialized()) out.value.close()
                }
                if (epoch != generation.get() || !prefs.enabled) throw IOException("Cache cleared")
                File(root, "$key.$RECORD").writeText(gson.toJson(record.copy(length = length)))
                finished = true
                signal()
                evict()
                refresh()
            } catch (e: Exception) {
                refused = length < 0 && (e is HttpError || LostConnection.isConnectionLoss(e))
                failed = true
                signal()
                if (!cancelled) AppLog.d(TAG, "Not caching $key: ${e.message}")
                if (out.isInitialized() && readers[key] == null) file.delete()
            } finally {
                downloads.remove(key, this)
                done.countDown()
            }
        }

        private fun removeOlder(): Boolean = (1..10).any { !file.exists() || file.delete() || run { Thread.sleep(50); false } }

        private fun fetch(out: Lazy<RandomAccessFile>) {
            val next = http.newCall(stream.request("bytes=$written-${written + CHUNK - 1}")).also { call = it }
            if (cancelled) return
            next.execute().use { response ->
                if (!response.isSuccessful) throw HttpError(response.code)
                val body = response.body ?: throw IOException("Empty response")
                if (length < 0) {
                    contentType = response.header("Content-Type")
                    val total = if (response.code == 206) response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                        else body.contentLength().takeIf { it > 0 }
                    if (total == null || total <= 0 || total > limitOf(prefs) || ErrorPage.isPage(contentType)) throw IOException("Not cacheable")
                    out.value
                    length = total
                    signal()
                } else if (response.code != 206) throw IOException("Range ignored mid download")
                val buffer = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    while (wanted()) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        out.value.write(buffer, 0, count)
                        written += count
                        signal()
                    }
                }
            }
        }
    }

    private class HttpError(val code: Int) : IOException("HTTP $code")

    private data class Record(
        val id: String? = null, val title: String? = null, val artist: String? = null, val album: String? = null,
        val albumId: String? = null, val artistId: String? = null, val artwork: String? = null, val duration: Int? = null,
        val suffix: String? = null, val provider: String? = null, val providerLabel: String? = null, val sourceAlbum: String? = null,
        val trackGain: Float? = null, val albumGain: Float? = null, val length: Long = 0,
        val spokenPart: SpokenPart? = null, val limitKbps: Int? = null, val best: Boolean? = null,
        val trackPeak: Float? = null, val albumPeak: Float? = null,
    ) {
        // two shows may number their episodes alike
        fun isFor(song: Song): Boolean = !song.isPodcast() || album.orEmpty() == song.album

        // a copy made while a lower quality was chosen gives way once more is asked for
        fun goodEnoughFor(song: Song, best: Boolean): Boolean = (limitKbps == null || limitKbps >= (limitIn(song.streamUrl) ?: Int.MAX_VALUE)) &&
            // and so does one of a song without a file of its own, kept before the best copy was asked for
            (!best || this.best == true || LOOKED_UP.none(song.streamUrl::startsWith))

        fun toSong(key: String): Song? {
            if (id.isNullOrBlank() || title.isNullOrBlank() || (duration ?: 0) <= 0) return null
            return Song(id, title, artist.orEmpty(), album.orEmpty(), artwork.orEmpty(), duration ?: 0,
                streamUrl = "$SCHEME://$key", albumId = albumId.orEmpty(), artistId = artistId.orEmpty(),
                suffix = suffix.orEmpty(), replayGainTrack = trackGain ?: 0f, replayGainAlbum = albumGain ?: 0f,
                playbackSource = PlaybackSourceIdentity(provider, providerLabel, RuleSource.STREAM, sourceAlbum), spokenPart = spokenPart,
                replayGainTrackPeak = trackPeak ?: 0f, replayGainAlbumPeak = albumPeak ?: 0f)
        }

        companion object {
            fun of(song: Song, best: Boolean) = Record(song.id, song.title, song.artist, song.album, song.albumId, song.artistId, song.artworkUrl,
                song.durationSec, song.suffix, song.playbackSource?.providerId, song.playbackSource?.providerLabel,
                song.playbackSource?.albumId, song.replayGainTrack, song.replayGainAlbum, spokenPart = song.spokenPart,
                limitKbps = limitIn(song.streamUrl), best = best.takeIf { it },
                trackPeak = song.replayGainTrackPeak.takeIf { it > 0 }, albumPeak = song.replayGainAlbumPeak.takeIf { it > 0 })
        }
    }

    companion object {
        const val SCHEME = "aurora-cache"
        private val LOOKED_UP = listOf("aurora-yt:", "aurora-sc:")
        private const val TAG = "AudioCache"
        private const val AUDIO = "audio"
        private const val RECORD = "json"
        private const val CHUNK = 4L * 1024 * 1024
        private const val LOOKAHEAD = 2L * 1024 * 1024
        private const val FREE_SPACE_RESERVE = 64 * 1024 * 1024L
        private const val MAX_DOWNLOADS = 2
        private val RANGE = Regex("bytes=(\\d+)-(\\d*)")
        // subsonic and plex count in kilobits, jellyfin in bits
        private val LIMIT = Regex("[?&](maxBitRate|musicBitrate|MaxStreamingBitrate)=(\\d+)")

        /** The quality limit in a server's stream link, null when it asks for the original. */
        private fun limitIn(url: String): Int? = LIMIT.find(url)?.destructured?.let { (name, value) ->
            value.toIntOrNull()?.let { if (name == "MaxStreamingBitrate") it / 1000 else it }?.takeIf { it > 0 }
        }

        private fun progressive(url: String): Boolean {
            val lower = url.lowercase()
            return (lower.startsWith("http://") || lower.startsWith("https://")) && ".m3u8" !in lower && ".mpd" !in lower
        }

        // the account and resource identity, never the url, which can carry credentials
        internal fun keyFor(song: Song): String? {
            if (song.id.isBlank() || song.streamUrl.startsWith("file:")) return null
            return MessageDigest.getInstance("SHA-256").digest("${song.playbackSource?.providerId.orEmpty()}\u0000${song.id}".toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}
