package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo

/**
 * Waits out a lost connection with the song in place ([LostConnection]), where media3 gives up after a few seconds.
 * The player stays buffering meanwhile, so the service keeps its foreground and the song goes on by itself.
 */
@UnstableApi
class PatientLoadErrors(private val online: () -> Boolean) : DefaultLoadErrorHandlingPolicy() {
    private val onlineTries = OnlineTries()

    // the delay below decides when a load has failed for good
    override fun getMinimumLoadableRetryCount(dataType: Int) = Int.MAX_VALUE

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        val online = online()
        val tries = onlineTries.count(loadErrorInfo.loadEventInfo.loadTaskId, loadErrorInfo.errorCount, online)
        if (loadErrorInfo.loadEventInfo.dataSpec.uri.scheme !in LOCAL) {
            val status = generateSequence<Throwable>(error) { it.cause }.take(8)
                .firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
            LostConnection.retryDelayMs(error, tries, online, status)?.let { return it }
        }
        return if (tries > super.getMinimumLoadableRetryCount(loadErrorInfo.mediaLoadData.dataType)) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
    }

    override fun onLoadTaskConcluded(loadTaskId: Long) = onlineTries.over(loadTaskId)

    private companion object {
        val LOCAL = setOf("file", "content", "android.resource", "asset", "data", "aurora-cache", "aurora-sacd")
    }
}
