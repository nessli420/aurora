package com.aurora.music.viewmodel

import android.app.Application
import android.content.ComponentName
import android.media.AudioManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aurora.music.AuroraApplication
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.playback.PlaybackService
import com.aurora.music.playback.compare.*
import com.aurora.music.playback.measure.ListeningVolume
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ComparisonViewModel internal constructor(app: Application,
    private val prepareAudio: suspend (Application, Uri, Int, ComparisonSides, ListeningVolume, (Float) -> Unit) -> ComparisonAudio,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, { context, uri, start, sides, volume, progress -> ComparisonRenderer.prepare(context, uri, start, sides, volume, progress) })
    private val container = (app as AuroraApplication).container
    private val store = container.settingsStore
    private val manager = app.getSystemService(AudioManager::class.java)
    private val mutable = MutableStateFlow(ComparisonUiState())
    val state = mutable.asStateFlow()
    private var controller: MediaController? = null
    @OptIn(UnstableApi::class)
    private val controllerFuture = MediaController.Builder(app, SessionToken(app,
        ComponentName(app, PlaybackService::class.java))).buildAsync()
    private var task: Job? = null
    private var playback: ComparisonPlayback? = null
    private var trial: AbxTrial? = null
    private var restorePlaying = false
    private var originalId: String? = null
    private var frozen = false
    private var generation = 0L
    private var closing = false
    private var cleared = false
    private var controllerReleased = false
    private var measuredLevels: ComparisonLevels? = null
    private val runs = container.comparisonRuns
    private var pair: Any? = null

    init {
        controllerFuture.addListener({ runCatching { controller = controllerFuture.get() } }, ContextCompat.getMainExecutor(app))
    }

    fun start(uri: Uri, startSeconds: Int, a: ComparisonChoice, b: ComparisonChoice, blind: Boolean) {
        if (mutable.value.active || mutable.value.preparing || closing || cleared) return
        val session = ++generation
        trial = null
        measuredLevels = null
        mutable.value = ComparisonUiState(preparing = true, blind = blind, a = a, b = b)
        task = viewModelScope.launch {
            try {
                val player = controller ?: throw ComparisonException(ComparisonProblem.CONNECTING)
                val route = store.processingRoutes.current.route
                if (route.kind != ProcessingRouteKind.ANDROID && route.kind != ProcessingRouteKind.IDLE) throw ComparisonException(ComparisonProblem.OTHER_OUTPUT)
                val expectedDeviceId = route.androidDeviceId
                val preferredDeviceId = container.preferredAudioDeviceId.value
                if (route.kind == ProcessingRouteKind.ANDROID && expectedDeviceId == null) throw ComparisonException(ComparisonProblem.UNCONFIRMED_OUTPUT)
                if (store.presetRuleContext.current.frozen) throw ComparisonException(ComparisonProblem.BUSY)
                store.presetRuleContext.setFrozen(true); frozen = true
                // read before the player pauses, what it plays with is not known any more then
                val sides = store.comparisonSides(a, b, container.signalPath.value, systemEffects = true)
                originalId = player.currentMediaItem?.mediaId
                restorePlaying = player.playWhenReady
                player.pause()
                val volume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val relativeVolume = com.aurora.music.playback.StreamVolume(manager).gain(AudioManager.STREAM_MUSIC, volume,
                    maximum, expectedDeviceId)
                val fullScaleDb = container.listeningLevels.fullScaleDb() ?: Double.NaN
                fun checkContext() {
                    if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) != volume || player.currentMediaItem?.mediaId != originalId ||
                        player.playWhenReady || container.preferredAudioDeviceId.value != preferredDeviceId) {
                        restorePlaying = false
                        throw ComparisonException(ComparisonProblem.CHANGED)
                    }
                }
                val listening = ListeningVolume(relativeVolume, volume.toDouble() / maximum.coerceAtLeast(1), fullScaleDb)
                val audio = whileItMoves { moved ->
                    val source = withContext(Dispatchers.IO) { Uri.parse(container.serverMedia.signed(uri.toString())) }
                    prepareAudio(getApplication(), source, startSeconds, sides, listening) { progress ->
                        moved()
                        mutable.update { if (generation == session && it.preparing) it.copy(progress = progress) else it }
                    }
                }
                checkContext()
                if (blind && audio.same) throw ComparisonException(ComparisonProblem.SAME)
                measuredLevels = audio.levels
                pair = runs.pair(sides, uri.toString(), startSeconds)
                val output = ComparisonPlayback(getApplication(), audio, expectedDeviceId,
                    preferredDeviceId) { reason -> viewModelScope.launch {
                    if (generation == session) stop(reason)
                } }
                playback = output
                output.start()
                output.awaitReady()
                checkContext()
                trial = if (blind) AbxTrial() else null
                mutable.value = ComparisonUiState(active = true, blind = blind, levels = if (blind) null else audio.levels,
                    rate = audio.rate, selectionFrames = audio.frames, a = a, b = b, same = audio.same, bypassed = sides.bypassed)
                while (mutable.value.active) {
                    delay(250)
                    if (manager.getStreamVolume(AudioManager.STREAM_MUSIC) != volume) {
                        stop(ComparisonProblem.VOLUME_CHANGED); break
                    }
                    if (container.preferredAudioDeviceId.value != preferredDeviceId) {
                        stop(ComparisonProblem.OUTPUT_CHANGED); break
                    }
                    if (player.currentMediaItem?.mediaId != originalId || player.playWhenReady) {
                        restorePlaying = false
                        stop(ComparisonProblem.PLAYBACK_CHANGED); break
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure !is ComparisonException || failure.cause != null) AppLog.w("AuroraComparison", "A comparison could not be prepared", failure)
                if (generation == session) mutable.value = mutable.value.copy(preparing = false, active = false,
                    problem = (failure as? ComparisonException)?.problem ?: ComparisonProblem.SOURCE)
            } finally {
                if (generation == session) {
                    releaseOutput()
                    mutable.value = mutable.value.copy(preparing = false, active = false)
                }
            }
        }
    }

    fun select(selection: ComparisonSelection) {
        if (!mutable.value.active) return
        val a = when (selection) {
            ComparisonSelection.A -> true
            ComparisonSelection.B -> false
            ComparisonSelection.X -> trial?.takeIf { it.active }?.xIsA() ?: return
        }
        playback?.select(a)
        mutable.value = mutable.value.copy(selection = selection)
    }

    fun guess(a: Boolean) {
        val current = trial?.takeIf { it.active && mutable.value.active } ?: return
        current.guess(a)
        if (current.complete) {
            generation++
            task?.cancel(); task = null
            mutable.value = mutable.value.copy(active = false, answered = current.answered, result = current.result(), levels = measuredLevels,
                runs = pair?.let(runs::finish) ?: 0)
            releaseOutput()
        } else {
            mutable.value = mutable.value.copy(answered = current.answered)
            select(ComparisonSelection.A)
        }
    }

    fun stop(reason: ComparisonProblem? = null) {
        generation++
        if (reason != null) restorePlaying = false
        trial?.takeIf { it.active }?.interrupt()
        mutable.value = mutable.value.copy(active = false, preparing = false, problem = reason,
            result = trial?.takeIf { !it.active }?.result(), levels = measuredLevels)
        task?.cancel(); task = null
        releaseOutput()
    }

    private fun releaseOutput() {
        if (closing) return
        val output = playback
        playback = null
        val unfreeze = frozen
        frozen = false
        val resume = restorePlaying && output?.invalidation == null
        val mediaId = originalId
        restorePlaying = false
        fun complete() {
            if (unfreeze) store.presetRuleContext.setFrozen(false)
            if (resume && controller?.currentMediaItem?.mediaId == mediaId && controller?.playWhenReady == false) {
                runCatching { controller?.play() }
            }
            closing = false
            if (cleared) releaseController()
        }
        if (output == null) complete() else {
            closing = true
            output.whenClosed(::complete)
            output.close()
        }
    }

    override fun onCleared() {
        cleared = true
        stop()
        super.onCleared()
    }

    private fun releaseController() {
        if (controllerReleased) return
        controllerReleased = true
        MediaController.releaseFuture(controllerFuture)
    }
}
