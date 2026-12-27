package com.aurora.music.data.cache

import com.aurora.music.data.remote.YouTubeServers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// names the file behind a stream link: the links of a youtube song change with every lookup, its files don't
internal object StreamFile {
    fun of(url: String): String? {
        val link = url.toHttpUrlOrNull() ?: return null
        if (!YouTubeServers.isMedia(link.host)) return com.aurora.music.data.BestCopy.audiusFile(url)?.let { "audius/$it" } ?: (link.host + link.encodedPath)
        val format = link.queryParameter("itag") ?: return null
        // the length in bytes, or else the time of the encoding, tells the videos apart
        return (link.queryParameter("clen") ?: link.queryParameter("lmt"))?.let { "youtube/$format/$it" }
    }
}
