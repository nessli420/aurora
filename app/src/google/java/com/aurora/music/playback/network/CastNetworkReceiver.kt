package com.aurora.music.playback.network

import android.os.SystemClock
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.util.UUID
import kotlin.coroutines.resume

/** Talks to the Chromecast itself: CastPlayer never tells that a song has ended or was refused, only that it is idle. */
@UnstableApi
class CastNetworkReceiver(override val host: String, private val session: CastSession) : NetworkReceiver {
    override val name = "Chromecast"
    override val kind = "Cast"
    override val supportsVolume: Boolean get() = observedVolume() != null
    private var song: CastSong? = null
    private var loaded = false
    private var watched: RemoteMediaClient? = null
    // how a song ended is part of a single update, the next one may already be without it
    private val updates = object : RemoteMediaClient.Callback() { override fun onStatusUpdated() = observe() }

    private fun connected(): RemoteMediaClient? = session.takeIf { it.isConnected }?.remoteMediaClient?.also { remote ->
        if (remote === watched) return@also
        watched?.unregisterCallback(updates)
        remote.registerCallback(updates)
        watched = remote
    }
    private fun remote(): RemoteMediaClient = connected() ?: throw NetworkOutputException("Cast disconnected.")
    private fun observe() {
        val remote = watched ?: return
        song?.update(remote.mediaInfo?.contentId, remote.playerState, remote.idleReason, remote.approximateStreamPosition)
    }

    override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) {
        val remote = remote()
        val metadata = item.mediaMetadata.buildUpon().setArtworkUri(null).setExtras(null).build()
        // its own id tells this song from anything else, also from itself when it repeats
        val id = UUID.randomUUID().toString()
        val info = DefaultMediaItemConverter().toMediaQueueItem(MediaItem.Builder().setMediaId(id).setUri(media.url)
            .setMimeType(media.mimeType).setMediaMetadata(metadata).build()).media
        song = null
        loaded = true
        val code = answer(remote.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(false)
            .setCurrentTime(positionMs).build()), LOAD_MS)
        if (code == CastStatusCodes.FAILED || code == CastStatusCodes.INVALID_REQUEST) throw UnplayableSongException(REFUSED)
        if (code != CastStatusCodes.SUCCESS && (code != null || remote.mediaInfo?.contentId != id)) throw NetworkOutputException(REFUSED)
        song = CastSong(id, positionMs, media.durationMs, SystemClock::elapsedRealtime)
        observe()
    }
    override suspend fun playing(value: Boolean) {
        val remote = remote()
        if (value) command(remote.play())
        // with nothing playing there is nothing to pause, and it would say so with an error
        else if (remote.playerState in setOf(CastSong.STATE_PLAYING, CastSong.STATE_BUFFERING, CastSong.STATE_LOADING)) command(remote.pause())
    }
    override suspend fun seek(positionMs: Long) = command(remote().seek(MediaSeekOptions.Builder().setPosition(positionMs).build()))
    override suspend fun volume(value: Float) {
        val connected = session.takeIf { it.isConnected } ?: throw NetworkOutputException("Cast volume is unavailable.")
        connected.volume = value.toDouble().coerceIn(0.0, 1.0)
        if (value > 0) connected.isMute = false
    }
    override suspend fun status(): NetworkReceiverState {
        val remote = remote()
        observe()
        val state = remote.playerState
        val end = song?.end
        return NetworkReceiverState(state == CastSong.STATE_PLAYING && end == null, song?.positionMs ?: 0, remote.streamDuration.coerceAtLeast(0),
            ended = end == SongEnd.FINISHED, volume = observedVolume(),
            playWhenReady = when (state) { CastSong.STATE_PLAYING -> true; CastSong.STATE_PAUSED -> false; else -> null },
            buffering = end == null && (state == CastSong.STATE_BUFFERING || state == CastSong.STATE_LOADING),
            failed = end == SongEnd.FAILED, stopped = end == SongEnd.TAKEN)
    }
    override suspend fun stop() {
        // nothing of ours is left there, and what somebody else plays isn't ours to stop
        if (!loaded || song?.end != null) return
        val remote = connected()
        val confirmed = remote != null && withTimeoutOrNull(STOP_MS) {
            answer(remote.requestStatus()) == CastStatusCodes.SUCCESS &&
                (!remote.hasMediaSession() || answer(remote.stop()) == CastStatusCodes.SUCCESS)
        } == true
        if (!confirmed) throw NetworkOutputException("Cast did not confirm stop.")
        song = null
        loaded = false
    }
    override fun close() { watched?.unregisterCallback(updates); watched = null }

    private suspend fun command(request: PendingResult<RemoteMediaClient.MediaChannelResult>) {
        val code = answer(request)
        if (code == CastStatusCodes.SUCCESS) return
        if (song?.end == SongEnd.FAILED) throw UnplayableSongException(REFUSED)
        if (code == null) throw SocketTimeoutException("Receiver did not respond.")
        throw NetworkOutputException("Cast did not confirm the command.")
    }

    /** The answer's status code, or null when none comes. The library itself would wait for a whole day. */
    private suspend fun answer(request: PendingResult<RemoteMediaClient.MediaChannelResult>, withinMs: Long = STOP_MS): Int? =
        withTimeoutOrNull(withinMs) {
            suspendCancellableCoroutine<Int> { continuation ->
                request.setResultCallback { result -> if (continuation.isActive) continuation.resume(result.status.statusCode) }
                continuation.invokeOnCancellation { request.cancel() }
            }
        }
    private fun observedVolume(): Float? = runCatching {
        session.takeIf { it.isConnected }?.let { connected ->
            connected.volume.takeIf { it.isFinite() && it in 0.0..1.0 }
                ?.let { if (connected.isMute) 0f else it.toFloat() }
        }
    }.getOrNull()

    private companion object {
        const val LOAD_MS = 30_000L
        const val STOP_MS = 10_000L
        const val REFUSED = "Network playback failed. Check the receiver and source format."
    }
}
