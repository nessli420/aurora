package com.aurora.music.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aurora.music.util.AppLog
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.aurora.music.data.TrackChoices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

// a youtube item's video decodes only while a surface shows it (a controller's surface reports -1), hidden its decoder rebuild at every join starved the audio
internal fun TrackSelectionParameters.withVideoShown(surfaceWidth: Int, surfaceHeight: Int): TrackSelectionParameters =
    buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, surfaceWidth == 0 && surfaceHeight == 0).build()

/** A YouTube item that could not be resolved or opened; the service skips it instead of stopping. */
class YoutubeStreamException(message: String, cause: Throwable? = null) : IOException(message, cause)

// a stream found ahead belongs to the match of that moment, the listener may pick another one before the song plays again
internal fun prefetchKey(mediaId: String, uri: String, choices: TrackChoices?): Any =
    Triple(mediaId, uri, choices?.let { TrackChoices.matchKey(uri)?.let(it::matchFor) })

/** Resolves before choosing the extractor, so live manifests reach HLS/DASH playback. */
class YoutubeMediaSourceFactory(
    private val delegate: MediaSource.Factory,
    private val resolver: YoutubeResolver,
    private val preferred: suspend (MediaItem) -> MediaItem = { it },
    private val prepare: (MediaItem) -> MediaItem = { it },
    private val soundcloud: suspend (MediaItem) -> YoutubeResolver.PlaybackStream? = { null },
    private val standIn: suspend (MediaItem, suspend () -> YoutubeResolver.PlaybackStream?) -> YoutubeResolver.PlaybackStream? = { _, youtube -> youtube() },
    private val online: () -> Boolean = { true },
    private val choices: TrackChoices? = null,
    private val resolveStream: suspend (MediaItem) -> YoutubeResolver.PlaybackStream? = { item ->
        val uri = item.localConfiguration!!.uri
        if (uri.scheme == "aurora-sc") soundcloud(item)
        else standIn(item) {
            if (uri.host == "video") resolver.resolvePlayback(uri.lastPathSegment.orEmpty(), uri.getQueryParameter("quality")?.toIntOrNull())
            else resolver.resolveSentinel(uri)?.let { YoutubeResolver.PlaybackStream(it) }
        }
    },
) : MediaSource.Factory {
    private class Prefetch(val result: Deferred<YoutubeResolution>, val startedAt: Long)
    private val prefetchScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefetched = ConcurrentHashMap<Any, Prefetch>()

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val prepared = prepare(mediaItem)
        return if (prepared.isYoutube()) YoutubeMediaSource(prepared, delegate) { resolution(prepared) }
        else delegate.createMediaSource(prepared)
    }

    /**
     * Starts resolving an upcoming YouTube item while the current track still plays (and keeps the
     * device awake), so the transition doesn't resolve from scratch in the silent gap where a
     * backgrounded device may sleep.
     */
    fun prefetch(mediaItem: MediaItem) {
        val prepared = prepare(mediaItem)
        if (!prepared.isYoutube()) return
        val now = SystemClock.elapsedRealtime()
        prefetched.entries.removeAll { now - it.value.startedAt > PREFETCH_TTL_MS }
        while (prefetched.size >= MAX_PREFETCHED) {
            val oldest = prefetched.entries.minByOrNull { it.value.startedAt } ?: break
            if (prefetched.remove(oldest.key, oldest.value)) oldest.value.result.cancel()
        }
        prefetched.computeIfAbsent(key(prepared)) { Prefetch(prefetchScope.async { resolve(prepared) }, now) }
    }

    /** The item with the address it plays from right now, for a speaker that gets its songs from this device. */
    suspend fun located(item: MediaItem): MediaItem {
        if (!item.isYoutube()) return item
        val found = withContext(Dispatchers.IO) { resolution(prepare(item)) }
        val stream = found.stream ?: throw YoutubeStreamException("This YouTube stream is unavailable. Please try again.", found.error)
        return found.item.buildUpon().setUri(resolver.shareable(stream.url)).setMimeType(stream.mimeType).build()
    }

    private suspend fun resolution(item: MediaItem): YoutubeResolution {
        val key = key(item)
        prefetched[key]?.takeIf { SystemClock.elapsedRealtime() - it.startedAt <= PREFETCH_TTL_MS }?.let { pending ->
            val looking = pending.result.isActive
            val result = try { pending.result.await() } catch (e: CancellationException) { coroutineContext.ensureActive(); null }
            if (result?.stream != null) return result
            prefetched.remove(key, pending)
            // the song has just waited for a network in vain, starting over would double that
            if (result != null && looking && !online()) return result
        }
        return resolve(item)
    }

    private suspend fun resolve(item: MediaItem): YoutubeResolution {
        // youtube resolves while the library looks for a better copy, a tap used to wait for both in turn; detached,
        // so a copy that wins doesn't wait for the blocking extraction to notice it was cancelled
        val youtube = prefetchScope.async { resolveYoutube(prepare(item)) }
        try {
            val selected = prepare(preferred(item))
            val uri = selected.localConfiguration!!.uri
            if (uri.scheme in SCHEMES) return youtube.await()
            youtube.cancel()
            return YoutubeResolution(selected, YoutubeResolver.PlaybackStream(uri.toString()))
        } catch (e: CancellationException) {
            youtube.cancel()
            throw e
        }
    }

    private suspend fun resolveYoutube(selected: MediaItem): YoutubeResolution {
        var error: Throwable? = null
        val network = NetworkWait(online)
        // Extraction and stream probes fail transiently on flaky or just-woken networks; a later attempt usually succeeds.
        for (attempt in 0 until RESOLVE_ATTEMPTS) {
            if (attempt > 0) delay(RETRY_BACKOFF_MS * attempt)
            // nothing resolves without a network, so the song waits for it like a stream does (PatientLoadErrors)
            network.await()
            val stream = try { resolveStream(selected) } catch (e: Exception) { error = e; null }
            coroutineContext.ensureActive()
            if (stream != null) return YoutubeResolution(selected, stream)
            AppLog.w(TAG, "YouTube resolve attempt ${attempt + 1}/$RESOLVE_ATTEMPTS failed")
        }
        return YoutubeResolution(selected, null, error)
    }

    private fun MediaItem.isYoutube() = localConfiguration?.uri?.scheme in SCHEMES
    private fun key(item: MediaItem) = prefetchKey(item.mediaId, item.localConfiguration?.uri.toString(), choices)

    override fun getSupportedTypes(): IntArray = delegate.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = apply { delegate.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = apply { delegate.setLoadErrorHandlingPolicy(policy) }

    internal companion object {
        const val TAG = "YtMediaSource"
        // soundcloud links resolve late too, to hls or to a youtube match
        val SCHEMES = setOf("aurora-yt", "aurora-sc")
        const val RESOLVE_ATTEMPTS = 3
        const val RETRY_BACKOFF_MS = 1_500L
        const val MAX_PREFETCHED = 8
        const val PREFETCH_TTL_MS = 20 * 60_000L
    }
}

private class YoutubeResolution(val item: MediaItem, val stream: YoutubeResolver.PlaybackStream?, val error: Throwable? = null)

private class YoutubeMediaSource(
    private val item: MediaItem,
    private val factory: MediaSource.Factory,
    private val resolve: suspend () -> YoutubeResolution,
) : CompositeMediaSource<Unit>() {
    private var publishedItem = item
    private var child: MediaSource? = null
    private var scope: CoroutineScope? = null
    private var failure: IOException? = null
    private var generation = 0

    override fun getMediaItem() = publishedItem

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val handler = Handler(Looper.myLooper()!!)
        val attempt = ++generation
        failure = null
        scope = CoroutineScope(Dispatchers.IO + Job()).also { work ->
            work.launch {
                val result = runCatching { resolve() }
                handler.post {
                    if (generation != attempt) return@post
                    val stream = result.getOrNull()?.stream
                    if (stream == null) {
                        failure = YoutubeStreamException("This YouTube stream is unavailable. Please try again.",
                            result.exceptionOrNull() ?: result.getOrNull()?.error)
                    } else {
                        try {
                            publishedItem = result.getOrThrow().item
                            val audioItem = publishedItem.buildUpon().setUri(stream.url).setMimeType(stream.mimeType).apply {
                                // HLS/DASH segments and video use separate resources, never the progressive audio key.
                                if (androidx.media3.common.util.Util.inferContentTypeForUriAndMimeType(android.net.Uri.parse(stream.url), stream.mimeType)
                                    != androidx.media3.common.C.CONTENT_TYPE_OTHER) setCustomCacheKey(null)
                            }.build()
                            val audio = factory.createMediaSource(audioItem)
                            child = stream.videoUrl?.let { video ->
                                MergingMediaSource(true, audio, factory.createMediaSource(item.buildUpon().setUri(video).setMimeType(null).setCustomCacheKey(null).build()))
                            } ?: audio
                            prepareChildSource(Unit, child!!)
                        } catch (error: Exception) {
                            failure = YoutubeStreamException("This YouTube stream could not be opened.", error)
                        }
                    }
                }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        failure?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Unit, mediaSource: MediaSource, timeline: Timeline) {
        refreshSourceInfo(object : ForwardingTimeline(timeline) {
            override fun getWindow(index: Int, window: Timeline.Window, defaultPositionProjectionUs: Long): Timeline.Window =
                super.getWindow(index, window, defaultPositionProjectionUs).also { it.mediaItem = publishedItem }
        })
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        checkNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) = checkNotNull(child).releasePeriod(mediaPeriod)

    override fun releaseSourceInternal() {
        generation++
        scope?.cancel()
        scope = null
        super.releaseSourceInternal()
        child = null
        failure = null
    }
}
