package com.aurora.music.desktop.player

import com.aurora.music.data.artwork.ArtworkRepository
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.desktop.linux.MprisSession
import com.aurora.music.desktop.natives.MediaSession
import com.aurora.music.desktop.natives.SmtcButton
import com.aurora.music.desktop.natives.SmtcRepeat
import com.aurora.music.desktop.natives.SmtcSession
import com.aurora.music.desktop.natives.SmtcStatus
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MediaControls internal constructor(
    local: PlayerController,
    private val scope: CoroutineScope,
    private val artwork: suspend (String) -> ByteArray?,
) : AutoCloseable {
    // the player in control: this computer's own, or another device's while aurora controls that one
    @Volatile private var players: StateFlow<PlayerController> = MutableStateFlow(local)
    private val player: PlayerController get() = players.value
    @Volatile private var session: MediaSession? = null
    private val metadataLock = Any()
    @Volatile private var job: Job? = null
    @Volatile private var raise: () -> Unit = {}

    fun attach(hwnd: Long, players: StateFlow<PlayerController> = this.players, onRaise: () -> Unit = {}) {
        attach(players, onRaise) { callbacks ->
            when {
                HostPlatform.isWindows -> SmtcSession.create(hwnd, callbacks)
                HostPlatform.isLinux -> MprisSession.create(callbacks)
                HostPlatform.isMac -> com.aurora.music.desktop.mac.MacNowPlaying.create(callbacks)
                else -> null
            }
        }
    }

    internal fun attach(players: StateFlow<PlayerController>, onRaise: () -> Unit, open: (MediaSession.Callbacks) -> MediaSession?) {
        if (session != null) return
        this.players = players
        raise = onRaise
        val created = runCatching { open(Callbacks()) }
            .onFailure { AppLog.w(TAG, "System media controls are unavailable", it) }
            .getOrNull() ?: return
        session = created
        job = scope.launch(Dispatchers.IO) {
            created.buttons()
            launch { publishMetadata(created) }
            var status: SmtcStatus? = null
            var shuffle: Boolean? = null
            var repeat: SmtcRepeat? = null
            var track: Pair<String, Int>? = null
            var sentAt = 0L
            var sentPosition = 0L
            var sentSpeed = 1f
            while (isActive) {
                val s = player.state.value
                val now = System.nanoTime() / 1_000_000
                val nextStatus = when {
                    !s.hasTrack -> SmtcStatus.STOPPED
                    s.isPlaying -> SmtcStatus.PLAYING
                    else -> SmtcStatus.PAUSED
                }
                val position = (s.positionSec * 1000).toLong()
                val expected = sentPosition + if (status == SmtcStatus.PLAYING) ((now - sentAt) * sentSpeed).toLong() else 0L
                val key = s.current.id to s.durationSec
                if (nextStatus != status || key != track || now - sentAt >= 5_000 || abs(position - expected) > 1_500) {
                    created.timeline(position, s.durationSec * 1000L)
                    track = key
                    sentAt = now
                    sentPosition = position
                    sentSpeed = s.speed
                }
                if (nextStatus != status) created.status(nextStatus)
                status = nextStatus
                if (s.shuffle != shuffle) created.shuffle(s.shuffle)
                shuffle = s.shuffle
                val nextRepeat = when (s.repeat) {
                    RepeatMode.OFF -> SmtcRepeat.NONE
                    RepeatMode.ONE -> SmtcRepeat.TRACK
                    RepeatMode.ALL -> SmtcRepeat.LIST
                }
                if (nextRepeat != repeat) created.repeat(nextRepeat)
                repeat = nextRepeat
                delay(500)
            }
        }
    }

    // a stalled artwork fetch is abandoned rather than joined so the next title shows at once
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun publishMetadata(target: MediaSession) = coroutineScope {
        var thumbnail: Job? = null
        players.flatMapLatest { it.state }.map { it.shown }.distinctUntilChanged().collect { song ->
            thumbnail?.cancel()
            synchronized(metadataLock) {
                if (song.id.isEmpty()) target.metadata(null, null) else target.metadata(song.title, song.artist, song.album)
            }
            val url = song.artworkUrl.takeIf { song.id.isNotEmpty() && it.isNotBlank() } ?: return@collect
            thumbnail = launch {
                val bytes = artwork(url) ?: return@launch
                synchronized(metadataLock) {
                    if (isActive && player.state.value.shown == song) target.metadata(song.title, song.artist, song.album, thumbnail = bytes)
                }
            }
        }
    }

    override fun close() {
        job?.cancel()
        session?.close()
        session = null
    }

    // native callbacks arrive on the aurora-native thread and must return quickly
    private inner class Callbacks : MediaSession.Callbacks {
        override fun onButton(button: SmtcButton) {
            scope.launch {
                when (button) {
                    SmtcButton.PLAY -> player.play()
                    SmtcButton.PAUSE, SmtcButton.STOP -> player.pause()
                    SmtcButton.NEXT -> player.next()
                    SmtcButton.PREVIOUS -> player.previous()
                    else -> Unit
                }
            }
        }

        // the published status is up to half a second old, so the player decides
        override fun onToggle() {
            scope.launch { player.togglePlay() }
        }

        override fun onSeek(positionMs: Long) {
            scope.launch {
                val duration = player.state.value.durationSec
                if (duration > 0) player.seekTo(positionMs / (duration * 1000f))
            }
        }

        override fun onShuffle(enabled: Boolean) {
            scope.launch { player.setShuffle(enabled) }
        }

        override fun onRepeat(mode: SmtcRepeat) {
            scope.launch {
                player.setRepeat(when (mode) {
                    SmtcRepeat.NONE -> RepeatMode.OFF
                    SmtcRepeat.TRACK -> RepeatMode.ONE
                    SmtcRepeat.LIST -> RepeatMode.ALL
                })
            }
        }

        override fun onRaise() = raise()
    }

    private companion object {
        const val TAG = "AuroraMediaControls"
    }
}

private const val MAX_ARTWORK_BYTES = 8L * 1024 * 1024

internal suspend fun artworkBytes(url: String, http: OkHttpClient, repository: ArtworkRepository): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        when {
            ArtworkUrls.isArtwork(url) -> ArtworkUrls.decode(url)?.let { request -> repository.open(request) { it.readBytes() } }
            url.startsWith("file:") -> Files.readAllBytes(Path.of(URI(url)))
            url.startsWith("http://") || url.startsWith("https://") -> {
                val call = http.newCall(Request.Builder().url(url).build()).apply { timeout().timeout(30, TimeUnit.SECONDS) }
                call.execute().use { response ->
                    val body = response.takeIf { it.isSuccessful }?.body?.source() ?: return@use null
                    // the address can come from a feed, or a list of stations anybody may add to
                    if (body.request(MAX_ARTWORK_BYTES + 1)) null else body.readByteArray()
                }
            }
            else -> null
        }
    }.getOrNull()
}
