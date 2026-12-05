package com.aurora.music.playback

import com.aurora.music.data.remote.AudiobookshelfMediaAccess
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource

/**
 * YouTube can refuse one of a song's streams (403). Rather than test-opening every stream before playback, the
 * player's own first open falls through to the next stream, and later opens stick to the one that answered. When
 * every stream is refused (expired, or tied to another network), they are fetched again, at most once a minute.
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

    fun urls(url: String): List<String> = synchronized(entries) { entries[url] }?.urls ?: listOf(url)

    fun <T> open(url: String, refused: (Exception) -> Boolean, resumed: Boolean = false, attempt: (String) -> T): T {
        val entry = synchronized(entries) { entries[url] } ?: return attempt(url)
        val file = entry.chosen ?: url
        var last: Exception? = null
        entry.chosen?.let { chosen ->
            try { return attempt(chosen) } catch (e: Exception) { if (!refused(e)) throw e; last = e; entry.chosen = null }
        }
        while (true) {
            for (candidate in entry.urls) {
                if (resumed && !sameFile(candidate, file)) continue
                try {
                    return attempt(candidate).also { entry.chosen = candidate }
                } catch (e: Exception) {
                    if (!refused(e)) throw e
                    last = e
                }
            }
            val now = System.nanoTime()
            val due = entry.refreshedAt.let { it == null || now - it > REFRESH_GAP_NS }
            val fresh = if (entry.refresh != null && due) { entry.refreshedAt = now; entry.refresh.invoke() } else null
            if (fresh.isNullOrEmpty()) return last?.let { throw it } ?: attempt(file)
            entry.urls = fresh
        }
    }

    fun factory(upstream: DataSource.Factory, accountMedia: DataSource.Factory? = null) = DataSource.Factory {
        Source(upstream.createDataSource(), accountMedia?.createDataSource())
    }

    private inner class Source(private val normal: DataSource, private val accountMedia: DataSource?) : DataSource {
        private var upstream = normal
        override fun addTransferListener(listener: androidx.media3.datasource.TransferListener) {
            normal.addTransferListener(listener)
            accountMedia?.addTransferListener(listener)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = upstream.read(buffer, offset, length)
        override fun getUri() = upstream.uri
        override fun close() = upstream.close()
        override fun open(dataSpec: DataSpec): Long {
            val original = dataSpec.uri.toString()
            upstream = if (accountMedia != null && AudiobookshelfMediaAccess.marked(original)) accountMedia else normal
            return open(original, { it is HttpDataSource.InvalidResponseCodeException }, resumed = dataSpec.position > 0) { url ->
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

    private companion object {
        const val REFRESH_GAP_NS = 60_000_000_000L
    }
}
