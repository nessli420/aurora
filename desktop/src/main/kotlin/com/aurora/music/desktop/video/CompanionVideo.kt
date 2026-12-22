package com.aurora.music.desktop.video

import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.desktop.youtube.YoutubeResolver
import com.aurora.music.model.Song
import com.aurora.music.util.writeAtomically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

data class CompanionVideoState(val ready: Boolean = false, val loading: Boolean = false, val qualityHeight: Int? = null,
    val canvas: Boolean = false, val player: VideoPlayer? = null)

/** How wide a music video of this quality is painted: its own size, but never more pixels than the screen has. Null is the best that fits. */
internal fun paintedWidth(quality: Int?, screenWidth: Int): Int = if (quality == null) screenWidth else minOf((quality * 16 + 8) / 9, screenWidth)

// the window can be moved to any of them
private fun largestScreen(): Dimension = runCatching {
    GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration }
        .map { Dimension((it.bounds.width * it.defaultTransform.scaleX).roundToInt(), (it.bounds.height * it.defaultTransform.scaleY).roundToInt()) }
        .maxBy { it.width * it.height }
}.getOrDefault(Dimension(1920, 1080))

/** A song's canvas, or its music video kept in step with the audio; the video is always muted. */
open class CompanionVideo(
    private val resolver: () -> YoutubeResolver,
    private val canvasFor: suspend (Song) -> String?,
    private val sourceFor: (Song) -> ResolvedStream,
    private val http: () -> OkHttpClient,
    private val canvasDir: File,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutable = MutableStateFlow(CompanionVideoState())
    val state: StateFlow<CompanionVideoState> = mutable.asStateFlow()
    private var job: Job? = null
    private var alignJob: Job? = null
    private var qualityJob: Job? = null
    @Volatile private var songId: String? = null
    @Volatile private var videoId: String? = null
    @Volatile private var plan: VideoSyncPlan? = null
    private val planCache = LinkedHashMap<Pair<String, String>, VideoSyncPlan>()
    // what the page asks for and whether the window is there are kept apart: the page of a window in the tray may never hear of it
    @Volatile private var wanted = false
    @Volatile private var windowShown = true
    private val visible get() = wanted && windowShown
    private var activeOffset = 0L
    private var lastSeek = 0L
    private var lastAudio: Triple<Long, Boolean, Float> = Triple(0L, false, 1f)

    @Synchronized fun request(song: Song, wantCanvas: Boolean, onUnavailable: () -> Unit) {
        if (song.id.isBlank() || song.title.isBlank() || mutable.value.loading) return
        if (songId == song.id && mutable.value.ready && mutable.value.canvas == wantCanvas) return
        clear()
        songId = song.id
        mutable.value = CompanionVideoState(loading = true)
        job = scope.launch {
            if (wantCanvas) {
                val url = runCatching { canvasFor(song) }.getOrNull()
                ensureActive()
                if (url == null || songId != song.id) { giveUp(onUnavailable); return@launch }
                val local = withContext(Dispatchers.IO) { localCopy(url) }
                ensureActive()
                start(local, canvas = true, quality = null, onUnavailable)
                return@launch
            }
            if (song.artist.isBlank()) { giveUp(onUnavailable); return@launch }
            val match = withContext(Dispatchers.IO) { resolver().findMusicVideo(song.artist, song.title, song.durationSec) }
            ensureActive()
            if (match == null || songId != song.id) { giveUp(onUnavailable); return@launch }
            videoId = match.videoId
            val key = song.id to match.videoId
            synchronized(planCache) { planCache[key] }?.let { plan = it }
            if (plan == null) alignJob = scope.launch(Dispatchers.IO) {
                val audio = runCatching { resolver().resolveVideo(match.videoId) }.getOrNull() ?: return@launch
                val found = runCatching {
                    VideoAudioAligner.plan(sourceFor(song), ResolvedStream(audio, userAgent = YoutubeResolver.USER_AGENT))
                }.getOrNull() ?: return@launch
                if (songId != song.id || videoId != match.videoId) return@launch
                plan = found
                synchronized(planCache) { if (planCache.size >= 64) planCache.remove(planCache.keys.first()); planCache[key] = found }
                sync(lastAudio.first, lastAudio.second, lastAudio.third, forceSeek = true)
            }
            start(match.streamUrl, canvas = false, quality = 720, onUnavailable)
        }
    }

    private suspend fun start(url: String, canvas: Boolean, quality: Int?, onUnavailable: () -> Unit) {
        val http = HttpOptions(userAgent = YoutubeResolver.USER_AGENT)
        val player = if (canvas) VideoPlayer(url, http, loop = true) else VideoPlayer(url, http, maxWidth = paintedWidth(quality, largestScreen().width))
        if (!show(player, quality, canvas)) giveUp(onUnavailable)
    }

    // the song can have changed meanwhile, and what the next one asked for stays
    private suspend fun giveUp(onUnavailable: () -> Unit) {
        val context = currentCoroutineContext()
        synchronized(this) { context.ensureActive(); clear() }
        onUnavailable()
    }

    // nobody else knows the player before it is shown, so one that fails or that the song didn't wait for ends here
    private suspend fun show(player: VideoPlayer, quality: Int?, canvas: Boolean): Boolean {
        var shown = false
        try {
            withTimeoutOrNull(20_000) { merge(player.ready, player.failed).first { it } }
            val context = currentCoroutineContext()
            synchronized(this) {
                context.ensureActive()
                if (!player.ready.value) return false
                mutable.value.player?.close()
                mutable.value = CompanionVideoState(ready = true, qualityHeight = quality, canvas = canvas, player = player)
                shown = true
            }
        } finally {
            if (!shown) player.close()
        }
        sync(lastAudio.first, lastAudio.second, lastAudio.third, forceSeek = true)
        return true
    }

    // a canvas loops for as long as it shows, so it plays from a local copy instead of fetching the clip every pass
    private fun localCopy(url: String): String {
        val file = File(canvasDir, "${url.hashCode().toUInt()}.mp4")
        if (file.isFile) return desktopFileUri(file.path)
        return runCatching {
            canvasDir.mkdirs()
            canvasDir.listFiles()?.forEach { it.delete() }
            http().newCall(Request.Builder().url(url).header("User-Agent", YoutubeResolver.USER_AGENT).build()).execute().use { response ->
                val body = response.body?.takeIf { response.isSuccessful } ?: return url
                file.writeAtomically { body.byteStream().copyTo(it) }
            }
            desktopFileUri(file.path)
        }.getOrDefault(url)
    }

    fun clearIfSongChanged(currentSongId: String) {
        if (songId != null && songId != currentSongId) clear()
    }

    fun setVisible(value: Boolean) {
        wanted = value
        sync(lastAudio.first, lastAudio.second, lastAudio.third, forceSeek = visible)
    }

    fun setWindowShown(value: Boolean) {
        windowShown = value
        sync(lastAudio.first, lastAudio.second, lastAudio.third, forceSeek = visible)
    }

    // the video follows the audio clock: a seek, a new alignment segment or a long drift re-seeks it
    open fun sync(audioMs: Long, playing: Boolean, speed: Float, forceSeek: Boolean = false) {
        lastAudio = Triple(audioMs, playing, speed)
        val current = mutable.value
        val player = current.player ?: return
        if (!visible || current.canvas) {
            if (visible && playing) player.play() else player.pause()
            return
        }
        player.setSpeed(speed)
        val offset = plan?.offsetAt(audioMs) ?: 0L
        val segmentChanged = offset != activeOffset
        activeOffset = offset
        val target = audioMs + offset
        if (target < 0) { player.pause(); return }
        val now = System.currentTimeMillis()
        val drift = playing && abs(player.positionMs - target) > 1_500 && now - lastSeek > 5_000
        if (forceSeek || segmentChanged || drift) { player.seek(target); lastSeek = now }
        if (playing) player.play() else player.pause()
    }

    @Synchronized fun setQuality(height: Int?) {
        val current = mutable.value
        val id = videoId ?: return
        if (!current.ready || current.canvas || height == current.qualityHeight) return
        qualityJob?.cancel()
        mutable.value = current.copy(loading = true)
        qualityJob = scope.launch {
            val screen = largestScreen()
            val url = withContext(Dispatchers.IO) { runCatching { resolver().resolveVisualStream(id, height?.coerceAtLeast(144) ?: screen.height) }.getOrNull() }
            ensureActive()
            val shown = url != null &&
                show(VideoPlayer(url, HttpOptions(userAgent = YoutubeResolver.USER_AGENT), maxWidth = paintedWidth(height, screen.width)), height, canvas = false)
            if (!shown) synchronized(this@CompanionVideo) { ensureActive(); mutable.value = mutable.value.copy(loading = false) }
        }
    }

    @Synchronized fun clear() {
        job?.cancel(); job = null
        alignJob?.cancel(); alignJob = null
        qualityJob?.cancel(); qualityJob = null
        mutable.value.player?.close()
        songId = null
        videoId = null
        plan = null
        activeOffset = 0L
        lastSeek = 0L
        wanted = false
        mutable.value = CompanionVideoState()
    }

    suspend fun awaitIdle() { state.first { !it.loading } }
}
