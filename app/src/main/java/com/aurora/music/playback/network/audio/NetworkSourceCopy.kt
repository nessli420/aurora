package com.aurora.music.playback.network.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.playback.LostConnection
import java.io.File

@OptIn(UnstableApi::class)
internal object NetworkSourceCopy {
    fun validate(item: MediaItem) {
        val configuration = item.localConfiguration ?: throw NetworkRenderingException("The source is unavailable.")
        if (configuration.drmConfiguration != null) throw NetworkRenderingException("Protected tracks cannot be shared.")
        if (item.mediaMetadata.extras?.getString("aurora.rules.source") == RuleSource.RADIO.name ||
            configuration.mimeType in setOf("application/x-mpegURL", "application/vnd.apple.mpegurl", "application/dash+xml")) {
            throw NetworkRenderingException("Live and segmented sources cannot be shared.")
        }
    }

    fun copy(item: MediaItem, factory: DataSource.Factory, destination: File, checkCancelled: () -> Unit,
        onProgress: (Long) -> Unit = {}) {
        validate(item)
        val configuration = checkNotNull(item.localConfiguration)
        val source = factory.createDataSource()
        try {
            val length = source.open(DataSpec.Builder().setUri(configuration.uri).build())
            if (length > NetworkWaveWriter.MAX_BYTES) throw NetworkRenderingException("The source exceeds the 512 MB limit.")
            destination.outputStream().use { output ->
                val bytes = ByteArray(64 * 1024)
                var copied = 0L
                var lastProgress = System.nanoTime()
                while (true) {
                    checkCancelled()
                    val count = source.read(bytes, 0, bytes.size)
                    if (count == C.RESULT_END_OF_INPUT) break
                    if (count == 0) {
                        if (System.nanoTime() - lastProgress > 15_000_000_000L)
                            throw NetworkRenderingException("The source stopped responding.", RenderingProblem.CONNECTION)
                        continue
                    }
                    copied += count
                    if (copied > NetworkWaveWriter.MAX_BYTES) throw NetworkRenderingException("The source exceeds the 512 MB limit.")
                    output.write(bytes, 0, count)
                    lastProgress = System.nanoTime()
                    onProgress(copied)
                }
            }
        } finally { runCatching { source.close() } }
    }

    /** The error to pass on instead of [failure], which can contain the song's address with a password in it. */
    fun failed(failure: Exception, message: String): NetworkRenderingException {
        val status = generateSequence<Throwable>(failure) { it.cause }.take(8)
            .firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
        // asked as if online, since every error counts as a lost connection without a network
        return if (LostConnection.retryDelayMs(failure, 1, online = true, status) == null) NetworkRenderingException(message)
        else NetworkRenderingException("The source is unavailable.", RenderingProblem.CONNECTION)
    }
}
