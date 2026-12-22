package com.aurora.music.playback

import com.aurora.music.data.remote.AudiobookshelfMediaAccess
import com.aurora.music.data.remote.ServerLinks
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.aurora.music.data.remote.YouTubeServers
import okhttp3.OkHttpClient
import java.net.ConnectException
import java.net.SocketTimeoutException

/**
 * YouTube can refuse one of a song's streams (403). Rather than test-opening every stream before playback, the
 * player's own first open falls through to the next stream, and later opens stick to the one that answered. When
 * every stream is refused (expired, or tied to another network), they are fetched again, at most once a minute.
 * A server that doesn't answer (its backup neither, see YouTubeServers) counts as refusing every stream on it.
 * A resumed read only continues the file its first bytes came from ([sameFile]), from a fresh link if need be.
 */
@UnstableApi
class StreamFailover(private val sameFile: (String, String) -> Boolean = { a, b -> a == b }) {
    private class Entry(@Volatile var urls: List<String>, val refresh: (() -> List<String>?)?) {
        @Volatile var chosen: String? = null
        @Volatile var refreshedAt: Long? = null
    }
    // access order keeps the playing songs' entries
    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 512
    }

    /** Registers a song's streams, best first, and returns the one to hand the player. */
    fun offer(urls: List<String>, refresh: (() -> List<String>?)? = null): String {
        if (urls.size > 1 || refresh != null) synchronized(entries) { entries[urls[0]] = Entry(urls, refresh) }
        return urls.first()
    }

    /** The same song with its [preferred] streams first, for a player that can't read all of them. */
    fun reordered(url: String, preferred: (String) -> Boolean): String {
        val entry = synchronized(entries) { entries[url] } ?: return url
        fun sorted(urls: List<String>) = urls.sortedByDescending(preferred)
        val urls = sorted(entry.urls)
        if (urls.first() == url) return url
        return offer(urls, entry.refresh?.let { refresh -> { refresh()?.let(::sorted) } })
    }

    fun urls(url: String): List<String> = synchronized(entries) { entries[url] }?.urls ?: listOf(url)

    // goes on with the stream that is the file a cached part came from, or says that the song has none now
    fun prefer(url: String, file: (String) -> Boolean): Boolean {
        val entry = synchronized(entries) { entries[url] } ?: return file(url)
        if (entry.chosen?.let(file) != true) entry.chosen = entry.urls.firstOrNull(file) ?: return false
        return true
    }

    fun <T> open(url: String, refused: (Exception) -> Boolean, resumed: Boolean = false, silent: (Exception) -> Boolean = { false }, attempt: (String) -> T): T {
        val entry = synchronized(entries) { entries[url] } ?: return attempt(url)
        val file = entry.chosen ?: url
        var last: Exception? = null
        val dead = HashSet<String>()
        fun note(e: Exception, on: String) {
            if (silent(e)) dead += server(on) else if (!refused(e)) throw e
            last = e
        }
        entry.chosen?.let { chosen ->
            // a resumed read that is tried again still has to know which file it is in
            try { return attempt(chosen) } catch (e: Exception) { note(e, chosen); if (!resumed) entry.chosen = null }
        }
        while (true) {
            for (candidate in entry.urls) {
                if (resumed && !sameFile(candidate, file) || server(candidate) in dead) continue
                try {
                    return attempt(candidate).also { entry.chosen = candidate }
                } catch (e: Exception) {
                    note(e, candidate)
                }
            }
            val now = System.nanoTime()
            val due = entry.refreshedAt.let { it == null || now - it > REFRESH_GAP_NS }
            val fresh = if (entry.refresh != null && due) { entry.refreshedAt = now; entry.refresh.invoke() } else null
            if (fresh.isNullOrEmpty()) {
                // nothing came through at all, so once something does the song may be looked up right away
                if (due && last?.let(silent) == true) entry.refreshedAt = null
                return last?.let { throw it } ?: attempt(file)
            }
            entry.urls = fresh
        }
    }

    private fun server(url: String) = url.substringAfter("://").substringBefore('/')

    /** [youtube] opens YouTube's own media servers, on a client that knows their backups, [accountMedia] what needs the listener's login. */
    fun factory(upstream: DataSource.Factory, youtube: DataSource.Factory, accountMedia: DataSource.Factory? = null) = DataSource.Factory {
        Source(upstream.createDataSource(), youtube.createDataSource(), accountMedia?.createDataSource())
    }

    private inner class Source(private val normal: DataSource, private val youtube: DataSource, private val accountMedia: DataSource?) : DataSource {
        private var upstream = normal
        override fun addTransferListener(listener: androidx.media3.datasource.TransferListener) {
            normal.addTransferListener(listener)
            youtube.addTransferListener(listener)
            accountMedia?.addTransferListener(listener)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = upstream.read(buffer, offset, length)
        override fun getUri() = upstream.uri
        override fun close() = upstream.close()
        override fun open(dataSpec: DataSpec): Long {
            val original = dataSpec.uri.toString()
            val marked = accountMedia != null && (AudiobookshelfMediaAccess.marked(original) || ServerLinks.needsLogin(original))
            return open(original, { it is HttpDataSource.InvalidResponseCodeException }, resumed = dataSpec.position > 0, silent = ::noAnswer) { url ->
                upstream = if (marked) accountMedia!! else if (YouTubeServers.isMedia(Uri.parse(url).host)) youtube else normal
                try {
                    upstream.open(if (url == original) dataSpec else dataSpec.withUri(Uri.parse(url)))
                } catch (e: Exception) {
                    runCatching { upstream.close() }
                    throw e
                }
            }
        }

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    }

    companion object {
        private const val REFRESH_GAP_NS = 60_000_000_000L

        fun youtube(http: OkHttpClient): DataSource.Factory = OkHttpDataSource.Factory(http).setUserAgent(YoutubeResolver.USER_AGENT)

        // without a network the name lookup fails instead, and a fresh link wouldn't help
        private fun noAnswer(e: Exception) = e is HttpDataSource.HttpDataSourceException && e.type == HttpDataSource.HttpDataSourceException.TYPE_OPEN &&
            generateSequence<Throwable>(e) { it.cause }.take(6).any { it is SocketTimeoutException || it is ConnectException }
    }
}
