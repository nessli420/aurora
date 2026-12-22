package com.aurora.music.data

import com.aurora.music.playback.LostConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException

// the source answered, only not with this song, so asking again won't help
internal class RefusedDownloadException(message: String) : IOException(message)

internal fun refusal(status: Int): IOException =
    if (LostConnection.isTemporary(status)) IOException("HTTP $status") else RefusedDownloadException("HTTP $status")

/** YouTube throttles one long transfer to playback speed but serves short ranges at full speed. */
object RangedDownload {
    private const val CHUNK = 1_048_576L
    private const val MAX_DROPS = 3

    fun isThrottled(url: String) = url.toHttpUrlOrNull()?.host?.let { it == "googlevideo.com" || it.endsWith(".googlevideo.com") } == true

    fun fetch(http: Call.Factory, url: String, file: File, onProgress: (Float) -> Unit) {
        file.outputStream().use { output ->
            var position = 0L
            var total = -1L
            var drops = 0
            while (total < 0 || position < total) {
                val request = Request.Builder().url(url).header("Range", "bytes=$position-${position + CHUNK - 1}").build()
                try {
                    http.newCall(request).execute().use { response ->
                        val body = response.body ?: throw IOException("Empty body")
                        when (response.code) {
                            206 -> total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                                ?: throw RefusedDownloadException("Missing length")
                            200 -> total = 0
                            else -> throw refusal(response.code)
                        }
                        val copied = body.byteStream().copyTo(output)
                        if (copied == 0L && total > 0) throw IOException("Truncated download")
                        position += copied
                    }
                    drops = 0
                } catch (e: IOException) {
                    // a lost connection costs the range it was in, not the whole song
                    if (e is RefusedDownloadException || ++drops > MAX_DROPS) throw e
                    output.channel.truncate(position)
                    total = -1
                    Thread.sleep(drops * 1_000L)
                    continue
                }
                if (total > 0) onProgress((position.toFloat() / total).coerceIn(0f, 1f))
            }
        }
        if (file.length() == 0L) throw IOException("Empty download")
    }
}
