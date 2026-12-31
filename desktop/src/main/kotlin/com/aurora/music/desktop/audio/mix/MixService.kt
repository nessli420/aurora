package com.aurora.music.desktop.audio.mix

import com.aurora.music.R
import com.aurora.music.data.SettingsStore
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.bindSound
import com.aurora.music.desktop.audio.defaultOutputBackend
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.volumeGain
import com.aurora.music.localization.appString
import com.aurora.music.mix.MixCommand
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixProject
import com.aurora.music.mix.MixPlaybackState
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

// the desktop counterpart of android's mix session: one mix at a time, and the regular player and the mix never play together
class MixService(
    private val bus: MixController,
    private val settings: SettingsStore,
    private val resolve: (Song) -> ResolvedStream,
    private val scope: CoroutineScope,
    private val report: (String) -> Unit = {},
    private val backend: () -> OutputBackend = { defaultOutputBackend() },
) : AutoCloseable {
    private val output by lazy(backend)
    @Volatile private var player: DesktopMixPlayer? = null
    @Volatile private var main: PlayerController? = null
    private var binding: Job? = null
    private var sharing = false

    init {
        scope.launch {
            bus.commands.collect { command ->
                val mix = player ?: return@collect
                when (command) {
                    MixCommand.Toggle -> { if (!mix.playing) takeOver(); mix.toggle() }
                    MixCommand.Stop -> stop()
                    is MixCommand.Seek -> mix.seek(command.seconds)
                    is MixCommand.Update -> mix.update(command.project)
                }
            }
        }
    }

    fun attach(controller: PlayerController, scope: CoroutineScope) {
        main = controller
        // only a start counts: the player goes on reporting that it plays for a moment after the mix has paused it
        scope.launch { controller.state.map { it.isPlaying }.distinctUntilChanged().collect { if (it) giveWay() } }
        scope.launch { controller.preferredOutput.drop(1).collect { player?.followDevice() } }
    }

    @Synchronized
    fun start(project: MixProject, fromSec: Float) {
        end()
        val sound = MixSound(awaited = true)
        val mix = try {
            DesktopMixPlayer(project, bus, resolve, output, { main?.preferredOutput?.value }, fromSec, sound,
                { volumeGain(main?.volume?.value ?: 1f).toDouble() }, { report(appString(R.string.playback_song_skipped, it.title)) },
                { runBlocking { settings.outputRatePolicy.first().resampler } })
        } catch (e: Exception) {
            share(false)
            throw e
        }
        binding = sound.bindSound(settings, scope)
        takeOver()
        player = mix
        mix.play()
    }

    @Synchronized
    fun stop() {
        end()
        share(false)
        bus.state.value = MixPlaybackState()
    }

    /** The player's sleep timer runs out for a mix just the same. */
    fun sleepFade(ms: Int) { player?.sleepFade(ms) }

    private fun end() {
        binding?.cancel()
        player?.close()
        player = null
    }

    @Synchronized
    private fun takeOver() {
        main?.let { if (it.state.value.isPlaying) it.togglePlay() }
        share(true)
    }

    // the mix's stream is closed before the player claims the device for itself again
    @Synchronized
    private fun giveWay() {
        player?.release()
        share(false)
    }

    private fun share(share: Boolean) {
        if (sharing == share) return
        sharing = share
        main?.shareOutput(share)
    }

    override fun close() = stop()
}
