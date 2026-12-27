package com.aurora.music.playback

import com.aurora.music.data.BestCopy
import com.aurora.music.data.CommentPage
import com.aurora.music.data.YouTubeLookupChoice
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.data.remote.YouTubeLookup
import com.aurora.music.data.remote.YouTubeLookup.Companion.VIDEO_ID
import com.aurora.music.data.remote.YouTubeLookups
import com.aurora.music.data.remote.YouTubeMusicWebSession
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

// blocks on network must run off main thread
class YoutubeResolver(
    private val http: OkHttpClient = OkHttpClient(),
    private val store: java.io.File? = null,
    choice: () -> YouTubeLookupChoice = { YouTubeLookupChoice.TONEARM },
    private val chosenVideo: (String) -> String? = { null },
) {
    private val lookups = YouTubeLookups(http, choice)

    // search key to the video its search last opened, so a song replays it without searching again
    private val matched = ConcurrentHashMap<String, String>()
    data class PlaybackStream(val url: String, val mimeType: String? = null, val videoUrl: String? = null)
    data class MusicVideo(val videoId: String, val streamUrl: String)
    private data class CachedPlayback(val stream: PlaybackStream, val expiresAt: Long)
    private val playbackCache = ConcurrentHashMap<String, CachedPlayback>()
    // stream key to the chosen audio stream's kbps, which webm and m4a containers rarely carry
    private val bitrates = ConcurrentHashMap<String, Int>()
    // a fresh link serves the same file when the format and size match
    val failover = StreamFailover { a, b -> a == b || BestCopy.audiusFile(a).let { it != null && it == BestCopy.audiusFile(b) } || param(a, "itag") != null && param(a, "itag") == param(b, "itag") && param(a, "clen") == param(b, "clen") }
    // resolved songs outlive the app while their links do; a refused link is resolved again (StreamFailover)
    private class SavedStream(val key: String? = null, val videoId: String? = null, val maxHeight: Int? = null,
        val audio: List<String>? = null, val video: List<String>? = null, val bitrate: Int? = 0, val expiresAt: Long? = 0)
    private val saved = LinkedHashMap<String, SavedStream>()
    @Volatile private var restored = store == null
    private val gson = com.google.gson.Gson()

    fun signatureTimestamp(videoId: String): Int? = lookups.chosen.signatureTimestamp(videoId)

    fun comments(videoId: String, page: Any?): CommentPage? = lookups.chosen.comments(videoId, page)

    // a song without its own audio plays the best search result that opens, through the same path as a picked video
    fun resolve(key: String, query: String, durationSec: Int): String? {
        if (query.isBlank()) return null
        matched[key]?.let { id -> resolvePlayback(id)?.let { return it.url } }
        val match = YouTubeSearchMatch.find(query, durationSec, { source -> lookups.candidates(query, source) },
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

    fun searchSongs(query: String): List<YouTubeLookup.Found> = lookups.songs(query)

    fun downloadInfo(videoId: String, account: YouTubeMusicWebSession? = null): YouTubeLookup.Download {
        val lookup = lookups.chosen
        if (lookup === lookups.newPipe) return lookups.newPipe.download(videoId, account)
        // only NewPipe can ask as an account, which someone turned on for the songs a guest doesn't get
        return try { lookup.download(videoId) } catch (e: YouTubeLookup.Unavailable) { lookups.newPipe.download(videoId, account ?: throw e) }
    }

    /** None of a download's links opened, so the next try asks for others. */
    fun downloadRefused(videoId: String) = lookups.chosen.refused(videoId)

    fun resolveVideo(videoId: String, maxHeight: Int? = null): String? {
        return resolvePlayback(videoId, maxHeight)?.url
    }

    /** YouTube's copy of this very recording with its kbps, for a song from another source. */
    fun resolveRecording(song: Song): Pair<PlaybackStream, Int>? = lookups.recordings(song).take(2).firstNotNullOfOrNull { id ->
        resolvePlayback(id)?.let { it to (bitrates["video:$id"] ?: 0) }
    }

    fun findMusicVideo(artist: String, title: String, durationSec: Int): MusicVideo? = try {
        lookups.musicVideo(artist, title, durationSec) { id -> resolveVisualStream(id, 720)?.let { MusicVideo(id, it) } }
    } catch (e: Exception) { AppLog.w(TAG, "Video search failed: ${e.javaClass.simpleName}"); null }

    fun resolveVisualStream(videoId: String, maxHeight: Int?): String? = lookups.picture(http, videoId, maxHeight, USER_AGENT)

    fun resolvePlayback(videoId: String, maxHeight: Int? = null, fresh: Boolean = false): PlaybackStream? {
        if (!videoId.matches(VIDEO_ID)) return null
        val lookup = lookups.chosen
        val cacheKey = "$videoId:${maxHeight?.coerceAtLeast(144) ?: "max"}" + if (lookup.key.isEmpty()) "" else ":${lookup.key}"
        if (!fresh) {
            restoreSaved()
            playbackCache[cacheKey]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it.stream }
        }
        return runCatching {
            val found = lookup.streams(videoId)
            // nothing is test-opened here: the player's first open falls through to the next stream (StreamFailover)
            val audio = found.audio.take(6)
            val withSound = found.withSound.take(6)
            val video = found.video.filter { it.height in 1..(maxHeight?.coerceAtLeast(144) ?: Int.MAX_VALUE) }.ifEmpty { found.video.asReversed() }.take(6).map { it.url }
            if (!found.live && audio.isNotEmpty()) return offer(cacheKey, videoId, maxHeight, audio.map { it.url } + withSound, video, audio.first().kbps)
            val stream = when {
                !found.live && withSound.isNotEmpty() -> PlaybackStream(failover.offer(withSound, refresh(cacheKey, videoId, maxHeight) { it.url }))
                else -> found.playlist?.let { PlaybackStream(it.url, it.mimeType) }
            }
            stream?.also {
                if (audio.isEmpty()) rememberBitrate("video:$videoId", 0)
                cache(cacheKey, it, if (found.live) System.currentTimeMillis() + 60_000 else expiry(it.url))
            }
        }.getOrElse { AppLog.w(TAG, "No streams for ${AppLog.name(videoId)}: ${it.message ?: it.javaClass.simpleName}"); null }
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

    // the key is the video, the height and the lookup that gave the link
    private fun refused(key: String) { lookups.named(key.split(':').getOrElse(2) { "" }).refused(key.substringBefore(':')) }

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

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val TAG = "YtResolver"
    }
}
