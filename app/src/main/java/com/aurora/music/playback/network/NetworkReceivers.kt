package com.aurora.music.playback.network

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.aurora.music.playback.network.endpoint.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.net.URI
import java.util.UUID
import kotlin.math.roundToInt

@UnstableApi
class DlnaNetworkReceiver(private val renderer: DlnaRenderer, client: DlnaClient = DlnaClient()) : NetworkReceiver {
    override val name = renderer.name
    override val kind = "DLNA"
    override val host: String = URI(renderer.location).host
    override val supportsVolume: Boolean get() = renderer.renderingControl != null
    override val takesNext: Boolean get() = speaker.takesNext
    private val speaker = DlnaSpeaker(renderer, client, clock = SystemClock::elapsedRealtime)
    // the song it was given last, and the one behind that
    private var item: MediaItem? = null
    private var next: Pair<String, MediaItem>? = null

    private suspend fun <T> ask(request: DlnaSpeaker.() -> T): T = withContext(Dispatchers.IO) {
        // asking again wouldn't change what it can play
        try { speaker.request() } catch (e: DlnaException) { throw if (e.aboutFormat) UnplayableSongException(e.message.orEmpty(), e) else e }
    }
    private fun shared(item: MediaItem, media: NetworkMedia) = DlnaMedia(media.url, item.mediaMetadata.title?.toString().orEmpty(),
        media.mimeType, media.audio, media.durationMs, media.sizeBytes)

    override suspend fun formats(): ReceiverFormats = ask { formats() }
    override suspend fun refuse(media: NetworkMedia, error: Exception?): Boolean =
        ask { refuse(media.audio, error?.let { it.cause as? DlnaException ?: it }) }
    override suspend fun load(item: MediaItem, media: NetworkMedia, positionMs: Long) {
        val again = this.item === item
        this.item = item
        next = null
        ask { load(shared(item, media), positionMs, again) }
    }
    override suspend fun follow(item: MediaItem?, media: NetworkMedia?): Boolean {
        if (item == null || media == null) return ask { follow(null) }
        next = media.url to item
        return ask { follow(shared(item, media)) }
    }
    override suspend fun playing(value: Boolean) = ask { playing(value) }
    override suspend fun seek(positionMs: Long) = ask { seek(positionMs) }
    override suspend fun volume(value: Float) = ask { volume((value * 100).roundToInt().coerceIn(0, 100)) }
    override suspend fun status(): NetworkReceiverState {
        val state = ask { status() }
        next?.takeIf { it.first == state.url }?.let { item = it.second; next = null }
        return NetworkReceiverState(state.playing, state.positionMs, state.durationMs, ended = state.end == SongEnd.FINISHED,
            volume = state.volume?.div(100f), playWhenReady = state.playWhenReady, buffering = state.buffering,
            failed = state.end == SongEnd.FAILED, stopped = state.end == SongEnd.TAKEN, url = state.url)
    }
    override suspend fun stop() = ask { stop() }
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
        fun peak(key: String): Float = metadata.extras?.getFloat(key, 0f)?.takeIf { it.isFinite() && it in 0f..16f } ?: 0f
        return EndpointTrack(entry.uid, name(metadata.title), name(metadata.artist), name(metadata.albumTitle),
            media.durationMs, media.mimeType, media.url, rgTrack = replayGain("rgTrack"), rgAlbum = replayGain("rgAlbum"),
            rgTrackPeak = peak("rgTrackPeak"), rgAlbumPeak = peak("rgAlbumPeak"))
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
