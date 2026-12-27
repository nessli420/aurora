package com.aurora.music.desktop.youtube

import com.aurora.music.data.CommentPage
import com.aurora.music.data.YouTubeLookupChoice
import com.aurora.music.data.YouTubeSearchMatch
import com.aurora.music.data.remote.YouTubeLookup
import com.aurora.music.data.remote.YouTubeLookup.Companion.VIDEO_ID
import com.aurora.music.data.remote.YouTubeLookups
import com.aurora.music.data.remote.YouTubeServers
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

// youtube audio for spotify, youtube music and soundcloud fallbacks; every call blocks on the network
data class MusicVideo(val videoId: String, val streamUrl: String)

class YoutubeResolver(http: OkHttpClient, choice: () -> YouTubeLookupChoice = { YouTubeLookupChoice.TONEARM },
    private val chosenVideo: (String) -> String? = { null }) {
    private val http = http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private val lookups = YouTubeLookups(this.http, choice)
    private data class Cached(val url: String, val expiresAt: Long)
    private val cache = ConcurrentHashMap<String, Cached>()

    fun comments(videoId: String, page: Any?): CommentPage? = lookups.chosen.comments(videoId, page)

    fun signatureTimestamp(videoId: String): Int? = lookups.chosen.signatureTimestamp(videoId)

    // aurora-yt://video/<id> plays that video; aurora-yt://<key>?q=..&dur=.. plays the best search match
    fun resolveSentinel(sentinel: String): String? {
        val uri = runCatching { URI(sentinel) }.getOrNull() ?: return null
        if (uri.scheme != "aurora-yt") return null
        val query = uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
            val name = part.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            name to URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }.toMap()
        return if (uri.host == "video") resolveVideo(uri.path.orEmpty().trim('/').substringAfterLast('/'))
        else chosenVideo(uri.host.orEmpty())?.let { resolveVideo(it) }
            ?: resolveSearch(uri.host.orEmpty(), query["q"].orEmpty(), query["dur"]?.toIntOrNull() ?: 0)
    }

    // the best search result that opens, so one refused video doesn't fail the song
    fun resolveSearch(key: String, query: String, durationSec: Int): String? {
        // each lookup keeps its own links, so after a change in the settings a song is looked up again
        val searched = "search:${lookups.chosen.key}:$key"
        cached(searched)?.let { return it }
        val match = YouTubeSearchMatch.find(query, durationSec, { source -> lookups.candidates(query, source) },
            ::resolveVideo, { AppLog.d(TAG, it) }) ?: return null
        return match.stream.also { remember(searched, it) }
    }

    fun resolveVideo(videoId: String): String? {
        if (!videoId.matches(VIDEO_ID)) return null
        val lookup = lookups.chosen
        val key = "video:${lookup.key}:$videoId"
        cached(key)?.let { return it }
        // a fresh link often names other servers and is made out to the current address, so a song that didn't open is looked up once more
        return runCatching {
            val url = try { openVideo(lookup, videoId, key) } catch (_: IOException) { null }
            url ?: run { lookup.refused(videoId); http.connectionPool.evictAll(); openVideo(lookup, videoId, key) }
        }.getOrElse { AppLog.w(TAG, "No streams for ${AppLog.name(videoId)}: ${it.message ?: it.javaClass.simpleName}"); null }
    }

    private fun openVideo(lookup: YouTubeLookup, videoId: String, key: String): String? {
        val found = lookup.streams(videoId)
        val audio = YouTubeServers.firstOpen(http, found.audio.take(6).map { it.url }, USER_AGENT, whole = true)
        // when the audio-only streams are withheld, the smallest video with sound still carries the song
        val url = audio ?: (if (found.live) null else YouTubeServers.firstOpen(http, found.withSound.take(6), USER_AGENT, whole = true)) ?: found.playlist?.url
        return url?.also { if (!found.live) remember(key, it) }
    }

    /** YouTube's copy of this very recording, for a song from another source. */
    fun resolveRecording(song: Song): String? = lookups.recordings(song).take(2).firstNotNullOfOrNull(::resolveVideo)

    fun searchSongs(query: String): List<YouTubeLookup.Found> = lookups.songs(query)

    fun downloadInfo(videoId: String): YouTubeLookup.Download = lookups.chosen.download(videoId)

    /** None of a download's links opened, so the next try asks for others. */
    fun downloadRefused(videoId: String) = lookups.chosen.refused(videoId)

    fun findMusicVideo(artist: String, title: String, durationSec: Int): MusicVideo? = try {
        lookups.musicVideo(artist, title, durationSec) { id -> resolveVisualStream(id, 720)?.let { MusicVideo(id, it) } }
    } catch (e: Exception) { AppLog.w(TAG, "Video search failed: ${e.javaClass.simpleName}"); null }

    fun resolveVisualStream(videoId: String, maxHeight: Int?): String? = lookups.picture(http, videoId, maxHeight, USER_AGENT)

    private fun cached(key: String): String? = cache[key]?.let {
        if (it.expiresAt > System.currentTimeMillis()) it.url else { cache.remove(key, it); null }
    }

    // the link was refused, so the song's next lookup asks for a new one, and not over a connection left from another network
    fun forget(url: String) {
        cache.forEach { (key, cached) -> if (cached.url == url && key.startsWith("video:")) key.split(':').let { (_, lookup, id) -> lookups.named(lookup).refused(id) } }
        cache.values.removeIf { it.url == url }
        http.connectionPool.evictAll()
    }

    private fun remember(key: String, url: String) {
        val now = System.currentTimeMillis()
        val expires = runCatching {
            URI(url).rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("expire=") }?.substringAfter('=')?.toLongOrNull()?.times(1000)
        }.getOrNull()
        cache.entries.removeIf { it.value.expiresAt <= now }
        if (cache.size >= 256) cache.clear()
        cache[key] = Cached(url, minOf(expires?.minus(60_000) ?: Long.MAX_VALUE, now + 10 * 60_000))
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val TAG = "YtResolver"
    }
}
