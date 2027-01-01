package com.aurora.music.desktop.player

import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.mix.MixCommand
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixPlaybackState
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/**
 * A mix plays beside the player, through an output of its own. While it is what was heard last, the space bar, the tray and the
 * media keys belong to it, otherwise they would start the player's old queue over it.
 */
class MixControls(private val mix: MixController, private val scope: CoroutineScope) {
    private val heardLast = MutableStateFlow(false)

    init {
        scope.launch { mix.state.map { it.playing }.distinctUntilChanged().collect { if (it) heardLast.value = true } }
    }

    /** Whether a mix was heard last, playing or paused, and not the player. */
    val heard: Boolean get() = heardLast.value && mix.state.value.projectId.isNotEmpty()

    /** The space bar in a window that shows [player]. */
    fun togglePlay(player: PlayerController) {
        if (heard) toggle() else if (player.state.value.hasTrack) player.togglePlay()
    }

    /** What the tray and the media keys act on: the player in control, or the mix in its place. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun over(players: StateFlow<PlayerController>): StateFlow<PlayerController> {
        scope.launch { players.flatMapLatest { it.state }.map { it.isPlaying }.distinctUntilChanged().collect { if (it) heardLast.value = false } }
        val instead = combine(heardLast, mix.state) { last, now -> last && now.projectId.isNotEmpty() }.distinctUntilChanged()
        return players.flatMapLatest { player ->
            instead.transformLatest<Boolean, PlayerController> {
                if (it) coroutineScope { emit(Mixed(player, combine(player.state, mix.state, ::shown).stateIn(this))) } else emit(player)
            }
        }.stateIn(scope, SharingStarted.Eagerly, players.value)
    }

    private fun toggle() { mix.commands.tryEmit(MixCommand.Toggle) }

    private fun shown(player: PlayerUiState, now: MixPlaybackState): PlayerUiState {
        val project = mix.activeProject
        val seconds = project?.durationSec?.toInt() ?: 0
        val song = Song("aurora-mix:${now.projectId}", project?.name.orEmpty(), appString(R.string.text_mix_studio_668363), "",
            project?.clips?.firstOrNull()?.song?.artworkUrl.orEmpty(), seconds)
        return player.copy(current = song, radioNowPlaying = null, isPlaying = now.playing, positionSec = now.positionSec, speed = 1f, pitch = 0,
            isMix = true, isLive = false, timelineDurationSec = seconds)
    }

    private inner class Mixed(player: PlayerController, override val state: StateFlow<PlayerUiState>) : PlayerController by player {
        override fun togglePlay() = toggle()
        override fun play() { if (!mix.state.value.playing) toggle() }
        override fun pause() { if (mix.state.value.playing) toggle() }
        override fun seekTo(fraction: Float) { mix.commands.tryEmit(MixCommand.Seek(fraction.coerceIn(0f, 1f) * state.value.durationSec)) }
        // one long piece, like on android: there is nothing to skip to
        override fun next() = Unit
        override fun previous() = Unit
    }
}
