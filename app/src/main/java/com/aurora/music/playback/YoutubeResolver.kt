package com.aurora.music.playback

import android.util.Log
import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeDownloadFormat
import com.aurora.music.data.YouTubeDownloads
import com.aurora.music.data.YouTubeTrackTags
import com.aurora.music.data.remote.YouTubeMusicWebSession
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.log10
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse

// blocks on network must run off main thread
class YoutubeResolver(
    private val http: OkHttpClient = OkHttpClient(),
    private val store: java.io.File? = null,
    private val chosenVideo: (String) -> String? = { null },
) {

    private data class CachedStream(val url: String, val expiresAt: Long)
    private val cache = ConcurrentHashMap<String, CachedStream>()
    data class PlaybackStream(val url: String, val mimeType: String? = null, val videoUrl: String? = null)
    data class MusicVideo(val videoId: String, val streamUrl: String)
    private data class CachedPlayback(val stream: PlaybackStream, val expiresAt: Long)
    private val playbackCache = ConcurrentHashMap<String, CachedPlayback>()
    // stream key to the chosen audio stream's kbps, which webm and m4a containers rarely carry
    private val bitrates = ConcurrentHashMap<String, Int>()
    @Volatile private var initialized = false
    // a fresh link serves the same file when the format and size match
    val failover = StreamFailover { a, b -> a == b || param(a, "itag") != null && param(a, "itag") == param(b, "itag") && param(a, "clen") == param(b, "clen") }
    // resolved songs outlive the app while their links do; a refused link is resolved again (StreamFailover)
    private class SavedStream(val key: String? = null, val videoId: String? = null, val maxHeight: Int? = null,
        val audio: List<String>? = null, val video: List<String>? = null, val bitrate: Int? = 0, val expiresAt: Long? = 0)
    private val saved = LinkedHashMap<String, SavedStream>()
    @Volatile private var restored = store == null
    private val gson = com.google.gson.Gson()

    fun signatureTimestamp(videoId: String): Int? {
        ensureInit()
        return runCatching { org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
    }

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkHttpDownloader(http))
                initialized = true
            }
        }
    }

    fun comments(videoId: String, page: Any?): com.aurora.music.data.CommentPage? {
        ensureInit()
        return com.aurora.music.data.remote.YouTubeComments.page(videoId, page)
    }

    fun resolve(spotifyId: String, query: String, durationSec: Int): String? {
        cached("spotify:$spotifyId")?.let { return it }
        if (query.isBlank()) return null
        return runCatching {
            ensureInit()
            val yt = ServiceList.YouTube
            val search = yt.getSearchExtractor(query, listOf("music_songs"), "")
            search.fetchPage()
            val items = search.initialPage.items.filterIsInstance<StreamInfoItem>()
            if (items.isEmpty()) return@runCatching null
            val best = if (durationSec > 0) items.minByOrNull { abs(it.duration - durationSec) } else null
            val pick = best ?: items.first()
            val info = StreamInfo.getInfo(yt, pick.url)
            // fall back to progressive muxed stream when audio-only withheld po_token
            val audio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }
            rememberBitrate("spotify:$spotifyId", audio?.averageBitrate ?: 0)
            val url = audio?.content
                ?: info.videoStreams
                    .filter { !it.content.isNullOrBlank() }
                    .minByOrNull { it.resolution?.removeSuffix("p")?.toIntOrNull() ?: 9999 }
                    ?.content
            if (!url.isNullOrBlank()) {
                remember("spotify:$spotifyId", url)
                Log.d(TAG, "resolved '$query' -> ${pick.name} (${pick.duration}s)")
            } else {
                Log.d(TAG, "no audio stream for '$query'")
            }
            url
        }.getOrElse { Log.d(TAG, "resolve failed '$query': ${it.message}"); null }
    }

    data class SearchResult(val videoId: String, val title: String, val artist: String, val durationSec: Int, val thumbnailUrl: String)
    data class DownloadInfo(val tags: YouTubeTrackTags, val thumbnailUrl: String, val options: List<YouTubeAudioOption>)

    fun searchSongs(query: String): List<SearchResult> {
        ensureInit()
        val yt = ServiceList.YouTube
        fun search(filter: List<String>) = yt.getSearchExtractor(query, filter, "").apply { fetchPage() }
            .initialPage.items.filterIsInstance<StreamInfoItem>()
        return search(listOf("music_songs")).ifEmpty { search(listOf("videos")) }.mapNotNull { item ->
            val id = item.url.substringAfter("v=", "").take(11)
            if (!id.matches(VIDEO_ID) || item.duration <= 0) null
            else SearchResult(id, item.name, item.uploaderName.orEmpty(), item.duration.toInt(),
                item.thumbnails.maxByOrNull { it.height }?.url.orEmpty())
        }.distinctBy { it.videoId }
    }

    fun downloadInfo(videoId: String, account: YouTubeMusicWebSession? = null): DownloadInfo {
        require(videoId.matches(VIDEO_ID))
        ensureInit()
        OkHttpDownloader.account.set(account)
        val info = try {
            StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        } finally {
            OkHttpDownloader.account.remove()
        }
        val options = info.audioStreams
            .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .mapNotNull { stream ->
                val format = when {
                    stream.format == MediaFormat.M4A -> YouTubeDownloadFormat.M4A
                    stream.format == MediaFormat.WEBMA_OPUS || stream.format == MediaFormat.OPUS ||
                        stream.codec.orEmpty().contains("opus", ignoreCase = true) -> YouTubeDownloadFormat.OPUS
                    else -> null
                }
                format?.let { YouTubeAudioOption(stream.content, it, stream.averageBitrate) }
            }
        val year = runCatching { info.uploadDate?.offsetDateTime()?.year }.getOrNull()
        val description = info.description?.let {
            if (it.type() == Description.Type.HTML) androidx.core.text.HtmlCompat.fromHtml(it.content().orEmpty(), androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
            else it.content().orEmpty()
        }.orEmpty()
        return DownloadInfo(
            YouTubeDownloads.tags(info.name.orEmpty(), info.uploaderName.orEmpty(), description, year),
            info.thumbnails.maxByOrNull { it.height }?.url.orEmpty(), options)
    }

    fun resolveVideo(videoId: String, maxHeight: Int? = null): String? {
        return resolvePlayback(videoId, maxHeight)?.url
    }

    fun findMusicVideo(artist: String, title: String, durationSec: Int): MusicVideo? {
        if (artist.isBlank() || title.isBlank()) return null
        return runCatching {
            ensureInit()
            val yt = ServiceList.YouTube
            val artistName = artist.substringBefore(',').substringBefore(" feat.").trim()
            val titleKey = videoSearchText(title.substringBefore(" ("))
            val sourceTitle = videoSearchText(title)
            val artistKey = videoSearchText(artistName)
            val titleWords = titleKey.split(' ').filter { it.length > 1 }.toSet()
            if (titleWords.isEmpty()) return@runCatching null
            data class Candidate(val item: StreamInfoItem, val score: Double, val preferred: Boolean,
                val artistUploaded: Boolean, val exactTitle: Boolean)
            val found = LinkedHashMap<String, Candidate>()
            val queries = listOf("$artistName $title official music video", "$artistName $title visualizer", "$artistName $title")
            for (query in queries) {
                val search = yt.getSearchExtractor(query, emptyList(), "")
                search.fetchPage()
                search.initialPage.items.filterIsInstance<StreamInfoItem>().take(25).forEach { item ->
                    val name = videoSearchText(item.name)
                    val uploader = videoSearchText(item.uploaderName.orEmpty())
                    val overlap = titleWords.count { it in name.split(' ') }.toDouble() / titleWords.size
                    val artistMatch = hasVideoPhrase(name, artistKey) || hasVideoPhrase(uploader, artistKey)
                    if (overlap < 0.7 || !artistMatch || item.duration <= 0) return@forEach
                    val durationGap = if (durationSec > 0) abs(item.duration - durationSec).toDouble() else 0.0
                    if (durationSec > 0 && durationGap > maxOf(120.0, durationSec * 0.6)) return@forEach
                    val preferred = name.contains("music video") || name.contains("official video") ||
                        name.contains("musikvideo") || name.contains("visualizer") || name.contains("visualiser")
                    val artistUploader = uploader == artistKey || uploader == "$artistKey vevo" || uploader == "$artistKey official"
                    val unwanted = listOf("cover", "reaction", "tutorial", "karaoke", "sped up", "slowed", "nightcore", "remaster", "remastered", "live", "version")
                        .any { hasVideoPhrase(name, it) && !hasVideoPhrase(sourceTitle, it) }
                    val exactTitle = hasVideoPhrase(name, titleKey)
                    val score = overlap * 100 + (if (exactTitle) 25 else 0) +
                        (if (artistMatch) 25 else 0) + (if (artistUploader) 20 else 0) +
                        log10(item.viewCount.coerceAtLeast(0) + 1.0) * 5 -
                        durationGap / 12 - (if (unwanted) 70 else 0)
                    if (!unwanted) found[item.url] = Candidate(item, score, preferred, artistUploader, exactTitle)
                }
            }
            val ranked = found.values.sortedWith(compareByDescending<Candidate> { it.artistUploaded && it.preferred }
                .thenByDescending { it.artistUploaded && it.exactTitle }
                .thenByDescending { it.preferred }.thenByDescending { it.score })
            ranked.take(5).firstNotNullOfOrNull { candidate ->
                val id = candidate.item.url.substringAfter("v=", "").take(11)
                if (id.matches(Regex("[A-Za-z0-9_-]{11}"))) {
                    runCatching { resolveVisualStream(id, 720)?.let { MusicVideo(id, it) } }.getOrNull()
                } else null
            }
        }.getOrElse { Log.w(TAG, "Video search failed: ${it.javaClass.simpleName}"); null }
    }

    fun resolveVisualStream(videoId: String, maxHeight: Int?): String? {
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
        ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val streams = (info.videoOnlyStreams + info.videoStreams)
            .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        fun height(stream: org.schabi.newpipe.extractor.stream.VideoStream) =
            stream.resolution.orEmpty().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        val candidates = streams.filter { height(it) in 144..(maxHeight ?: Int.MAX_VALUE) }
            .ifEmpty { streams.filter { height(it) > 0 }.sortedBy(::height).take(1) }
        return candidates.sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream>(::height)
            .thenByDescending { it.codec.orEmpty().contains("avc", ignoreCase = true) || it.codec.orEmpty().contains("h264", ignoreCase = true) }
            .thenByDescending { it.fps })
            .distinctBy { it.content }.take(12)
            .firstOrNull { canOpenStream(it.content) }?.content
    }

    private fun videoSearchText(value: String): String = value.lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun hasVideoPhrase(value: String, phrase: String): Boolean =
        phrase.isNotBlank() && " $value ".contains(" $phrase ")

    fun resolvePlayback(videoId: String, maxHeight: Int? = null, fresh: Boolean = false): PlaybackStream? {
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
        val qualityKey = maxHeight?.coerceAtLeast(144) ?: Int.MAX_VALUE
        val cacheKey = "$videoId:${maxHeight?.coerceAtLeast(144) ?: "max"}"
        if (!fresh) {
            restoreSaved()
            playbackCache[cacheKey]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.stream }
        }
        return runCatching {
            ensureInit()
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val live = info.streamType in setOf(StreamType.LIVE_STREAM, StreamType.AUDIO_LIVE_STREAM)
            val videos = (info.videoOnlyStreams + info.videoStreams)
                .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            fun height(stream: org.schabi.newpipe.extractor.stream.VideoStream) = stream.getResolution().orEmpty().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            val candidates = videos.filter { height(it) in 1..qualityKey }
                .ifEmpty { videos.sortedBy(::height) }
                .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream>(::height)
                    .thenByDescending { it.fps })
            // nothing is test-opened here: the player's first open falls through to the next stream (StreamFailover)
            val audio = info.audioStreams.filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .sortedByDescending { it.averageBitrate }.distinctBy { it.content }.take(6)
            val muxed = info.videoStreams
                .filter { it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .sortedBy(::height).distinctBy { it.content }.take(6).map { it.content }
            val videoUrls = candidates.distinctBy { it.content }.take(6).map { it.content }
            val audioUrls = audio.map { it.content } + muxed
            // the audio stream ends the video's list, so refused videos leave the song playable without one
            val video = if (live || audio.isEmpty() || videoUrls.isEmpty()) null
                else failover.offer(videoUrls + audio.first().content, refresh(videoId, maxHeight) { it.videoUrl })
            val stream = when {
                live && info.hlsUrl.isNotBlank() -> PlaybackStream(info.hlsUrl, "application/x-mpegURL")
                live && info.dashMpdUrl.isNotBlank() -> PlaybackStream(info.dashMpdUrl, "application/dash+xml")
                live -> null
                audio.isNotEmpty() -> PlaybackStream(failover.offer(audioUrls, refresh(videoId, maxHeight) { it.url }), videoUrl = video)
                    .also { rememberBitrate("video:$videoId", audio.first().averageBitrate) }
                muxed.isNotEmpty() -> PlaybackStream(failover.offer(muxed, refresh(videoId, maxHeight) { it.url }))
                info.hlsUrl.isNotBlank() -> PlaybackStream(info.hlsUrl, "application/x-mpegURL")
                info.dashMpdUrl.isNotBlank() -> PlaybackStream(info.dashMpdUrl, "application/dash+xml")
                else -> null
            }
            stream?.also {
                if (audio.isEmpty()) rememberBitrate("video:$videoId", 0)
                remember("video:$videoId", it.url)
                val now = System.currentTimeMillis()
                val expiresAt = if (live) now + 60_000 else linkExpiry(it.url) ?: (now + 600_000)
                playbackCache.entries.removeAll { entry -> entry.value.expiresAt <= now }
                if (playbackCache.size >= 256) playbackCache.clear()
                playbackCache[cacheKey] = CachedPlayback(it, expiresAt)
                if (!live && audio.isNotEmpty()) save(SavedStream(cacheKey, videoId, maxHeight, audioUrls.take(4),
                    if (video == null) emptyList() else videoUrls.take(2) + audio.first().content, audio.first().averageBitrate, expiresAt))
            }
        }.getOrElse { Log.w(TAG, "Stream extraction failed for $videoId: ${it.javaClass.simpleName}"); null }
    }

    private fun refresh(videoId: String, maxHeight: Int?, pick: (PlaybackStream) -> String?): () -> List<String>? =
        { resolvePlayback(videoId, maxHeight, fresh = true)?.let(pick)?.let(failover::urls) }

    // the links carry their own expiry; ten minutes of slack covers a song started just before it
    private fun linkExpiry(url: String): Long? = param(url, "expire")?.toLongOrNull()?.times(1000)?.minus(10 * 60_000)

    private fun param(url: String, name: String): String? = runCatching {
        java.net.URI(url).rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
    }.getOrNull()

    private fun restoreSaved() {
        if (restored) return
        synchronized(saved) {
            if (restored) return
            restored = true
            val now = System.currentTimeMillis()
            val list = runCatching {
                gson.fromJson<List<SavedStream>>(checkNotNull(store).readText(), object : com.google.gson.reflect.TypeToken<List<SavedStream>>() {}.type)
            }.getOrNull().orEmpty()
            for (entry in list) {
                val key = entry.key ?: continue
                val videoId = entry.videoId ?: continue
                val audio = entry.audio?.takeIf { it.isNotEmpty() } ?: continue
                val expiresAt = entry.expiresAt?.takeIf { it > now } ?: continue
                saved[key] = entry
                val video = entry.video?.takeIf { it.isNotEmpty() }?.let { failover.offer(it, refresh(videoId, entry.maxHeight) { s -> s.videoUrl }) }
                playbackCache[key] = CachedPlayback(PlaybackStream(failover.offer(audio, refresh(videoId, entry.maxHeight) { s -> s.url }), videoUrl = video), expiresAt)
                rememberBitrate("video:$videoId", entry.bitrate ?: 0)
            }
        }
    }

    private fun save(entry: SavedStream) {
        val file = store ?: return
        synchronized(saved) {
            val now = System.currentTimeMillis()
            saved.remove(entry.key)
            saved[entry.key!!] = entry
            saved.values.removeAll { (it.expiresAt ?: 0) <= now }
            while (saved.size > 64) saved.remove(saved.keys.first())
            runCatching {
                val temp = java.io.File(file.path + ".tmp")
                temp.writeText(gson.toJson(saved.values.toList()))
                if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
            }
        }
    }

    private fun canOpenStream(url: String): Boolean {
        val source = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(8_000).setReadTimeoutMs(8_000).createDataSource()
        return try {
            source.open(androidx.media3.datasource.DataSpec.Builder().setUri(url).build())
            true
        } catch (_: java.io.IOException) {
            false
        } finally {
            runCatching { source.close() }
        }
    }

    fun resolveSentinel(uri: android.net.Uri): String? {
        if (uri.scheme != "aurora-yt") return null
        return if (uri.host == "video") resolveVideo(
            uri.lastPathSegment.orEmpty(),
            uri.getQueryParameter("quality")?.toIntOrNull(),
        )
        else chosenVideo(uri.host.orEmpty())?.let { resolveVideo(it) }
            ?: resolve(uri.host.orEmpty(), uri.getQueryParameter("q").orEmpty(), uri.getQueryParameter("dur")?.toIntOrNull() ?: 0)
    }

    fun streamBitrateKbps(uri: android.net.Uri): Int? =
        bitrates[if (uri.host == "video") "video:${uri.lastPathSegment}" else chosenVideo(uri.host.orEmpty())?.let { "video:$it" } ?: "spotify:${uri.host}"]

    private fun rememberBitrate(key: String, kbps: Int) {
        if (kbps <= 0) { bitrates.remove(key); return }
        if (bitrates.size >= 256) bitrates.clear()
        bitrates[key] = kbps
    }

    private fun cached(key: String): String? = cache[key]?.let {
        if (it.expiresAt > System.currentTimeMillis()) it.url else { cache.remove(key, it); null }
    }

    private fun remember(key: String, url: String) {
        val now = System.currentTimeMillis()
        val expires = runCatching { java.net.URI(url).rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("expire=") }?.substringAfter('=')?.toLongOrNull()?.times(1000) }.getOrNull()
        cache.entries.removeAll { it.value.expiresAt <= now }
        if (cache.size >= 256) cache.clear()
        cache[key] = CachedStream(url, minOf(expires?.minus(60_000) ?: Long.MAX_VALUE, now + 10 * 60_000))
    }

    private class OkHttpDownloader(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: NpRequest): NpResponse {
            val builder = okhttp3.Request.Builder().url(request.url())
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            if (request.headers()["User-Agent"].isNullOrEmpty()) builder.header("User-Agent", USER_AGENT)
            val session = account.get()
            val url = builder.build().url
            if (session != null && url.isHttps && url.host == "www.youtube.com") {
                builder.header("Cookie", session.cookie)
                    .header("Authorization", session.authorization(System.currentTimeMillis() / 1000, "https://www.youtube.com"))
                    .header("X-Goog-AuthUser", session.authUser)
            }
            val data = request.dataToSend()
            val body = data?.toRequestBody(null, 0, data.size)
            builder.method(request.httpMethod(), body)
            client.newCall(builder.build()).execute().use { response ->
                return NpResponse(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    response.body?.string(),
                    response.request.url.toString(),
                )
            }
        }

        companion object {
            val account = ThreadLocal<YouTubeMusicWebSession?>()
            const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        }
    }

    private companion object {
        const val TAG = "YtResolver"
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
