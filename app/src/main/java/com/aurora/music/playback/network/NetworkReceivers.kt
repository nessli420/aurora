package com.aurora.music.playback.network

import android.os.SystemClock
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.aurora.music.playback.network.endpoint.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Only the requests run on io threads, what is known about the song is kept on the caller's. */
@UnstableApi
class DlnaNetworkReceiver(private val renderer: DlnaRenderer, private val client: DlnaClient = DlnaClient()) : NetworkReceiver {
    override val name = renderer.name
    override val kind = "DLNA"
    override val host: String = URI(renderer.location).host
    override val supportsVolume: Boolean get() = renderer.renderingControl != null
    private var song: DlnaSong? = null
    private var duration = 0L
    private suspend fun <T> ask(request: DlnaClient.() -> T): T = withContext(Dispatchers.IO) { client.request() }

    override suspend fun contentType(mimeType: String): String = ask { chooseFormat(renderer, listOf(mimeType)) }
        ?: throw NetworkOutputException("This receiver does not advertise a compatible audio format.")
    override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) {
        ask {
            val mime = chooseFormat(renderer, listOf(media.mimeType))
                ?: throw NetworkOutputException("This receiver does not advertise WAV support.")
            setUri(renderer, media.url, item.mediaMetadata.title?.toString().orEmpty(), mime, media.durationMs)
        }
        song = DlnaSong(positionMs, media.durationMs, SystemClock::elapsedRealtime)
        duration = media.durationMs
    }
    override suspend fun playing(value: Boolean) {
        if (value) {
            ask { play(renderer) }
            song?.played()
            seekWhenDue()
        } else if (song?.started == true) {
            ask { pause(renderer) }
            song?.paused()
        }
    }
    override suspend fun seek(positionMs: Long) {
        song?.seekTo(positionMs)
        if (song?.started == true) seekWhenDue()
    }
    private suspend fun seekWhenDue() {
        val song = song ?: return
        val position = song.seek ?: return
        song.sought(accepted = try { ask { seek(renderer, position) }; true } catch (_: DlnaException) { false })
    }
    override suspend fun volume(value: Float) {
        if (renderer.renderingControl != null) ask { setVolume(renderer, (value * 100).roundToInt().coerceIn(0, 100)) }
    }
    override suspend fun status(): NetworkReceiverState {
        // an answer that comes late is about the song that was there when it was asked
        val asked = song
        val status = ask { status(renderer) }
        asked?.update(status)
        val playing = status.transportState == "PLAYING"
        if (playing && asked === song) seekWhenDue()
        return NetworkReceiverState(playing, asked?.positionMs ?: 0, duration.takeIf { it > 0 } ?: status.durationMillis,
            ended = asked?.end == SongEnd.FINISHED, volume = status.volume?.div(100f),
            playWhenReady = when (status.transportState) { "PLAYING" -> true; "PAUSED_PLAYBACK" -> false; else -> null },
            buffering = status.transportState == "TRANSITIONING" || asked?.starting == true,
            failed = asked?.end == SongEnd.FAILED, stopped = asked?.end == SongEnd.TAKEN)
    }
    override suspend fun stop() {
        try { ask { stop(renderer) } }
        catch (e: DlnaException) {
            // some refuse it when they have stopped already
            if (ask { status(renderer) }.transportState !in setOf("STOPPED", "NO_MEDIA_PRESENT")) throw e
        }
        song = null
    }
}

@UnstableApi
class AuroraNetworkReceiver(private val peer: PairedRenderer) : NetworkReceiver {
    private val client = RendererClient(peer)
    override val name = peer.name
    override val kind = "Aurora"
    override val host: String = URI(peer.address).host
    override val ownsQueue = true
    override var supportsVolume: Boolean = false
        private set
    override var volumeSteps: Int = 0
        private set
    private var loadedQueue = false

    private suspend fun <T> answer(ask: suspend () -> T): T = try { ask() } catch (e: RendererException) {
        throw if (e.code in TEMPORARY) e else NetworkOutputException(e.message ?: "Receiver command failed.", e)
    }
    // a connection that died quietly would hold up everything else for two minutes
    private suspend fun <T : Any> quick(ask: suspend () -> T): T =
        withTimeoutOrNull(QUICK_MS) { answer(ask) } ?: throw SocketTimeoutException("Receiver did not respond.")
    private suspend fun send(command: RendererCommand) { quick { client.commandCancellable(command) } }

    private fun track(entry: ReceiverQueueItem): EndpointTrack {
        val metadata = entry.item.mediaMetadata
        val media = entry.media
        fun name(value: CharSequence?) = RendererJson.cleanName(value?.toString().orEmpty())
        fun replayGain(key: String): Float = metadata.extras?.getFloat(key, 0f)
            ?.takeIf { it.isFinite() }?.coerceIn(-60f, 30f) ?: 0f
        return EndpointTrack(entry.uid, name(metadata.title), name(metadata.artist), name(metadata.albumTitle),
            media.durationMs, media.mimeType, media.url, rgTrack = replayGain("rgTrack"), rgAlbum = replayGain("rgAlbum"))
    }
    override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) =
        loadQueue(listOf(ReceiverQueueItem(UUID.randomUUID().toString(), item, media)), 0, positionMs, Player.REPEAT_MODE_OFF)
    override suspend fun loadQueue(items: List<ReceiverQueueItem>, index: Int, positionMs: Long, repeatMode: Int) {
        val command = RendererCommand.Queue(items.map(::track), startIndex = index,
            positionMs = positionMs, playWhenReady = false, repeatMode = repeatMode)
        // the same id when it is sent again, so a receiver that has it all, and whose answer got lost, only says so
        val id = UUID.nameUUIDFromBytes(RendererJson.encode(command).toString().toByteArray()).toString()
        val status = answer { client.commandCancellable(command, id) }
        loadedQueue = true
        volumeSteps = status.volumeSteps
        supportsVolume = status.route.id != "usb-direct" && volumeSteps > 0
    }
    override suspend fun canAppend(): Boolean =
        quick { client.infoCancellable() }.getAsJsonArray("commands")?.any { it.isJsonPrimitive && it.asString == "append" } == true
    override suspend fun append(item: ReceiverQueueItem) {
        try { answer { client.commandCancellable(RendererCommand.Append(listOf(track(item)))) } }
        catch (e: NetworkOutputException) {
            // a shorter song may still fit
            throw if (e.code in setOf("source_too_large", "invalid_request")) UnplayableSongException(e.message.orEmpty(), e) else e
        }
        loadedQueue = true
    }
    override suspend fun playing(value: Boolean) = send(RendererCommand.Playing(value))
    override suspend fun seek(positionMs: Long) = send(RendererCommand.Seek(positionMs))
    override suspend fun seekTo(positionMs: Long, index: Int?) = send(RendererCommand.Seek(positionMs, index))
    override suspend fun reorder(ids: List<String>) {
        if (ids.isNotEmpty() || loadedQueue) send(RendererCommand.Reorder(ids))
        if (ids.isEmpty()) loadedQueue = false
    }
    override suspend fun repeat(mode: Int) = send(RendererCommand.Repeat(mode))
    override suspend fun volume(value: Float) { if (supportsVolume) send(RendererCommand.Volume(value)) }
    override suspend fun status(): NetworkReceiverState {
        val status = quick { client.statusCancellable() }
        if (status.error != null) throw NetworkOutputException("Playback failed on the renderer.")
        volumeSteps = status.volumeSteps
        supportsVolume = status.route.id != "usb-direct" && volumeSteps > 0
        return NetworkReceiverState(status.playing, status.positionMs, status.durationMs,
            ended = status.route.state == "ended", volume = status.volume.takeIf { supportsVolume },
            playWhenReady = status.playWhenReady, buffering = status.route.state == "buffering",
            queueIds = status.queue.map { it.id }, queueIndex = status.queueIndex, repeatMode = status.repeatMode)
    }
    override suspend fun stop() {
        if (!loadedQueue) return
        try { send(RendererCommand.Stop) }
        // somebody picked other music over there, which isn't ours to stop
        catch (e: NetworkOutputException) { if (e.code == "queue_changed") loadedQueue = false else throw e }
    }
    override fun close() { client.close() }

    private val NetworkOutputException.code: String? get() = (cause as? RendererException)?.code

    private companion object {
        const val QUICK_MS = 10_000L
        // every other code would be the same at the next try
        val TEMPORARY = setOf("renderer_unreachable", "renderer_busy", "certificate_mismatch", "source_unavailable", "source_timeout")
    }
}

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
