package com.aurora.music.playback

import com.aurora.music.util.AppLog
import com.aurora.music.data.YouTubeAudioOption
import com.aurora.music.data.YouTubeDownloadFormat
import com.aurora.music.data.YouTubeDownloads
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.data.YouTubeTrackTags
import com.aurora.music.data.remote.YouTubeDirect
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
    private val direct: YouTubeDirect = YouTubeDirect(http),
    private val useDirect: () -> Boolean = { false },
    private val chosenVideo: (String) -> String? = { null },
) {

    // search key to the video its search last opened, so a song replays it without searching again
    private val matched = ConcurrentHashMap<String, String>()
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

    // a song without its own audio plays the best search result that opens, through the same path as a picked video
    fun resolve(key: String, query: String, durationSec: Int): String? {
        if (query.isBlank()) return null
        matched[key]?.let { id -> resolvePlayback(id)?.let { return it.url } }
        val match = YouTubeSearchMatch.find(query, durationSec, { source -> searchCandidates(query, source) },
            { id -> resolvePlayback(id) }, { AppLog.d(TAG, it) })
        if (match == null) {
            AppLog.w(TAG, "No playable YouTube match for ${AppLog.name(query)}")
            return null
        }
        if (matched.size >= 512) matched.clear()
        matched[key] = match.candidate.videoId
        AppLog.d(TAG, "Matched ${AppLog.name(query)} to ${AppLog.name(match.candidate.videoId)} (${match.candidate.durationSec}s)")
        return match.stream.url
    }

    private fun searchCandidates(query: String, source: YouTubeSearchMatch.Source): List<YouTubeSearchMatch.Candidate> {
        ensureInit()
        val search = ServiceList.YouTube.getSearchExtractor(query, listOf(source.filter), "").apply { fetchPage() }
        return search.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
            val id = item.url.substringAfter("v=", "").take(11)
            if (id.matches(VIDEO_ID)) YouTubeSearchMatch.Candidate(id, item.name.orEmpty(), item.uploaderName.orEmpty(), item.duration.toInt()) else null
        }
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
        }.getOrElse { AppLog.w(TAG, "Video search failed: ${it.javaClass.simpleName}"); null }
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
            .let { found -> com.aurora.music.data.remote.YouTubeServers.firstOpen(http, found.map { it.content }, USER_AGENT) }
    }

    private fun videoSearchText(value: String): String = value.lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun hasVideoPhrase(value: String, phrase: String): Boolean =
        phrase.isNotBlank() && " $value ".contains(" $phrase ")

    fun resolvePlayback(videoId: String, maxHeight: Int? = null, fresh: Boolean = false): PlaybackStream? {
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
        val qualityKey = maxHeight?.coerceAtLeast(144) ?: Int.MAX_VALUE
        val quick = useDirect()
        // each way keeps its own links, so turning the setting looks a song up the other way
        val cacheKey = "$videoId:${maxHeight?.coerceAtLeast(144) ?: "max"}" + if (quick) DIRECT else ""
        if (!fresh) {
            restoreSaved()
            playbackCache[cacheKey]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.stream }
        }
        if (quick) direct.streams(videoId)?.let { found ->
            val video = found.video.filter { it.height in 1..qualityKey }.ifEmpty { found.video.asReversed() }.take(6).map { it.url }
            return offer(cacheKey, videoId, maxHeight, found.audio.take(6).map { it.url }, video, found.audio.first().kbps)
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
            if (!live && audio.isNotEmpty()) return offer(cacheKey, videoId, maxHeight, audioUrls, videoUrls, audio.first().averageBitrate)
            val stream = when {
                live && info.hlsUrl.isNotBlank() -> PlaybackStream(info.hlsUrl, "application/x-mpegURL")
                live && info.dashMpdUrl.isNotBlank() -> PlaybackStream(info.dashMpdUrl, "application/dash+xml")
                live -> null
                muxed.isNotEmpty() -> PlaybackStream(failover.offer(muxed, refresh(cacheKey, videoId, maxHeight) { it.url }))
                info.hlsUrl.isNotBlank() -> PlaybackStream(info.hlsUrl, "application/x-mpegURL")
                info.dashMpdUrl.isNotBlank() -> PlaybackStream(info.dashMpdUrl, "application/dash+xml")
                else -> null
            }
            stream?.also {
                if (audio.isEmpty()) rememberBitrate("video:$videoId", 0)
                cache(cacheKey, it, if (live) System.currentTimeMillis() + 60_000 else expiry(it.url))
            }
        }.getOrElse { AppLog.w(TAG, "Stream extraction failed for ${AppLog.name(videoId)}: ${it.javaClass.simpleName}"); null }
    }

    // a song with audio-only streams: they are offered best first, with the video's next to them
    private fun offer(key: String, videoId: String, maxHeight: Int?, audio: List<String>, video: List<String>, kbps: Int): PlaybackStream {
        // the audio stream ends the video's list, so refused videos leave the song playable without one
        val videos = if (video.isEmpty()) emptyList() else video + audio.first()
        val stream = PlaybackStream(failover.offer(audio, refresh(key, videoId, maxHeight) { it.url }),
            videoUrl = videos.takeIf { it.isNotEmpty() }?.let { urls -> failover.offer(urls, refresh(key, videoId, maxHeight) { it.videoUrl }) })
        rememberBitrate("video:$videoId", kbps)
        val expiresAt = expiry(stream.url)
        cache(key, stream, expiresAt)
        save(SavedStream(key, videoId, maxHeight, audio.take(4), if (videos.isEmpty()) emptyList() else video.take(2) + audio.first(), kbps, expiresAt))
        return stream
    }

    private fun cache(key: String, stream: PlaybackStream, expiresAt: Long) {
        val now = System.currentTimeMillis()
        playbackCache.entries.removeAll { entry -> entry.value.expiresAt <= now }
        if (playbackCache.size >= 256) playbackCache.clear()
        playbackCache[key] = CachedPlayback(stream, expiresAt)
    }

    private fun expiry(url: String): Long = linkExpiry(url) ?: (System.currentTimeMillis() + 600_000)

    // the link was refused, so the song's next lookup asks for new ones
    fun forget(url: String) {
        playbackCache.forEach { (key, cached) -> if (cached.stream.url == url) refused(key) }
        playbackCache.values.removeAll { it.stream.url == url }
        http.connectionPool.evictAll()
    }

    // links only open from the address that asked for them, so the fresh one isn't asked for over a connection left from another network
    private fun refresh(key: String, videoId: String, maxHeight: Int?, pick: (PlaybackStream) -> String?): () -> List<String>? =
        { refused(key); http.connectionPool.evictAll(); resolvePlayback(videoId, maxHeight, fresh = true)?.let(pick)?.let(failover::urls) }

    // a song whose direct links were refused is looked up through NewPipe next
    private fun refused(key: String) { if (key.endsWith(DIRECT)) direct.refuse(key.substringBefore(':')) }

    // the links carry their own expiry; ten minutes of slack covers a song started just before it
    private fun linkExpiry(url: String): Long? = param(url, "expire")?.toLongOrNull()?.times(1000)?.minus(10 * 60_000)

    /** The same song in the format most speakers read, and the one Aurora can still process for them: aac instead of opus. */
    fun shareable(url: String): String = failover.reordered(url) {
        param(it, "itag") in setOf("140", "141") || param(it, "mime")?.startsWith("audio%2Fmp4") == true
    }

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
                val video = entry.video?.takeIf { it.isNotEmpty() }?.let { failover.offer(it, refresh(key, videoId, entry.maxHeight) { s -> s.videoUrl }) }
                playbackCache[key] = CachedPlayback(PlaybackStream(failover.offer(audio, refresh(key, videoId, entry.maxHeight) { s -> s.url }), videoUrl = video), expiresAt)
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
        bitrates["video:" + if (uri.host == "video") uri.lastPathSegment else chosenVideo(uri.host.orEmpty()) ?: matched[uri.host.orEmpty()]]

    private fun rememberBitrate(key: String, kbps: Int) {
        if (kbps <= 0) { bitrates.remove(key); return }
        if (bitrates.size >= 256) bitrates.clear()
        bitrates[key] = kbps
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
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val TAG = "YtResolver"
        private const val DIRECT = ":direct"
        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
