package com.aurora.music.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.data.SignalPath
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.compare.ComparisonPlayback
import com.aurora.music.desktop.audio.compare.ComparisonRenderer
import com.aurora.music.desktop.audio.defaultOutputBackend
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.RulePublisher
import com.aurora.music.desktop.player.volumeGain
import com.aurora.music.playback.compare.AbxTrial
import com.aurora.music.playback.compare.ComparisonChoice
import com.aurora.music.playback.compare.ComparisonException
import com.aurora.music.playback.compare.ComparisonLevels
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.playback.compare.ComparisonSelection
import com.aurora.music.playback.compare.ComparisonUiState
import com.aurora.music.playback.compare.comparisonSides
import com.aurora.music.playback.compare.whileItMoves
import com.aurora.music.playback.measure.bypassesSettings
import com.aurora.music.ui.screens.settings.testVolume
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// the player pauses while two renders of the same selection play, and resumes afterwards unless something else took over
class ComparisonViewModel(private val container: DesktopContainer, private val player: PlayerController,
    private val backend: () -> OutputBackend = { defaultOutputBackend() }) : ViewModel() {
    private val store = container.settingsStore
    private val mutable = MutableStateFlow(ComparisonUiState())
    val state = mutable.asStateFlow()
    private var task: Job? = null
    private var playback: ComparisonPlayback? = null
    private var trial: AbxTrial? = null
    private var restorePlaying = false
    private var originalId: String? = null
    private var frozen = false
    private var sharing = false
    private var generation = 0L
    private var measuredLevels: ComparisonLevels? = null
    private val runs = container.comparisonRuns
    private var pair: Any? = null
    private val output by lazy(backend)

    /** [song] tells songs apart, a stream can get a new address every time. */
    fun start(source: ResolvedStream, song: String, startSeconds: Int, a: ComparisonChoice, b: ComparisonChoice, blind: Boolean) {
        if (mutable.value.active || mutable.value.preparing) return
        val session = ++generation
        trial = null
        measuredLevels = null
        mutable.value = ComparisonUiState(preparing = true, blind = blind, a = a, b = b)
        task = viewModelScope.launch {
            try {
                if (store.presetRuleContext.current.frozen) throw ComparisonException(ComparisonProblem.BUSY)
                store.presetRuleContext.setFrozen(true); frozen = true
                // both are read before the player pauses, what it plays with is not known any more then
                val path = pathNow()
                val volume = player.volume.value
                val (_, listening) = testVolume(path, volumeGain(volume).toDouble(), container.listeningLevels.fullScaleDb())
                // only dsd goes out untouched, any other song gets the settings on the same output
                val untouched = path.bypassesSettings && whileItMoves { ComparisonRenderer.isDsd(source) }
                val sides = store.comparisonSides(a, b, if (untouched) path else SignalPath())
                val playing = player.state.value
                originalId = playing.current.id.takeIf { it.isNotEmpty() }
                restorePlaying = playing.isPlaying
                if (playing.isPlaying) player.togglePlay()
                // a player in exclusive mode keeps the device while it is paused
                player.shareOutput(true); sharing = true
                val deviceId = withContext(Dispatchers.IO) {
                    val key = store.processingRoutes.current.route.key
                    output.devices().firstOrNull { RulePublisher.routeKey(it.id) == key }?.id
                }
                val rate = withContext(Dispatchers.IO) { output.mixRate(deviceId) } ?: 48_000
                val audio = whileItMoves { moved ->
                    ComparisonRenderer.prepare(source, startSeconds, sides, rate, listening) { progress ->
                        moved()
                        mutable.update { if (generation == session && it.preparing) it.copy(progress = progress) else it }
                    }
                }
                if (player.state.value.isPlaying || player.state.value.current.id.takeIf { it.isNotEmpty() } != originalId ||
                    sides.followVolume && player.volume.value != volume) {
                    restorePlaying = false
                    throw ComparisonException(ComparisonProblem.CHANGED)
                }
                if (blind && audio.same) throw ComparisonException(ComparisonProblem.SAME)
                measuredLevels = audio.levels
                pair = runs.pair(sides, song, startSeconds)
                val sound = ComparisonPlayback(output, deviceId, audio, { volumeGain(player.volume.value) }) { reason ->
                    viewModelScope.launch { if (generation == session) stop(reason) }
                }
                playback = sound
                sound.start()
                sound.awaitReady()
                trial = if (blind) AbxTrial() else null
                mutable.value = ComparisonUiState(active = true, blind = blind, levels = if (blind) null else audio.levels,
                    rate = audio.rate, selectionFrames = audio.frames, a = a, b = b, same = audio.same, bypassed = sides.bypassed)
                while (mutable.value.active) {
                    delay(250)
                    if (player.state.value.current.id.takeIf { it.isNotEmpty() } != originalId || player.state.value.isPlaying) {
                        restorePlaying = false
                        stop(ComparisonProblem.PLAYBACK_CHANGED); break
                    }
                    if (sides.followVolume && player.volume.value != volume) { stop(ComparisonProblem.VOLUME_CHANGED); break }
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

    // the path is only kept up to date while somebody looks at it
    private suspend fun pathNow() = withTimeoutOrNull(1_000) { player.signalPath.drop(1).first() } ?: player.signalPath.value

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
        val sound = playback
        playback = null
        val unfreeze = frozen
        frozen = false
        val unshare = sharing
        sharing = false
        val resume = restorePlaying && sound?.invalidation == null
        val mediaId = originalId
        restorePlaying = false
        fun complete() {
            if (unfreeze) store.presetRuleContext.setFrozen(false)
            if (unshare) player.shareOutput(false)
            if (resume && player.state.value.current.id == mediaId && !player.state.value.isPlaying) player.togglePlay()
        }
        if (sound == null) complete() else {
            sound.whenClosed(::complete)
            sound.close()
        }
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }
}
