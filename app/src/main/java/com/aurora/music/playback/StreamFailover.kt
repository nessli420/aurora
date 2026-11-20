package com.aurora.music.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource

/**
 * YouTube can refuse one of a song's streams (403). Rather than test-opening every stream before playback, the
 * player's own first open falls through to the next stream, and later opens stick to the one that answered.
 */
@UnstableApi
class StreamFailover {
    private class Entry(val urls: List<String>) { @Volatile var chosen: String? = null }
    // access order keeps the playing songs' entries
    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 512
    }

    /** Registers a song's streams, best first, and returns the one to hand the player. */
    fun offer(urls: List<String>): String {
        if (urls.size > 1) synchronized(entries) { entries[urls[0]] = Entry(urls) }
        return urls.first()
    }

    fun <T> open(url: String, refused: (Exception) -> Boolean, attempt: (String) -> T): T {
        val entry = synchronized(entries) { entries[url] } ?: return attempt(url)
        entry.chosen?.let { return attempt(it) }
        for ((i, candidate) in entry.urls.withIndex()) {
            try {
                return attempt(candidate).also { entry.chosen = candidate }
            } catch (e: Exception) {
                if (i == entry.urls.lastIndex || !refused(e)) throw e
            }
        }
        error("unreachable")
    }

    fun factory(upstream: DataSource.Factory) = DataSource.Factory { Source(upstream.createDataSource()) }

    private inner class Source(private val upstream: DataSource) : DataSource by upstream {
        override fun open(dataSpec: DataSpec): Long {
            val original = dataSpec.uri.toString()
            // only a stream's first bytes may come from another stream, a resumed one must stay the same file
            return open(original, { it is HttpDataSource.InvalidResponseCodeException && dataSpec.position == 0L }) { url ->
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
}
