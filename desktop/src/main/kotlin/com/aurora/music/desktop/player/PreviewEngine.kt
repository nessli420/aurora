package com.aurora.music.desktop.player

import com.aurora.music.data.PreviewOutput
import com.aurora.music.data.PreviewWindow
import com.aurora.music.data.PreviewedPlayer
import com.aurora.music.desktop.audio.EnginePhase
import com.aurora.music.desktop.audio.EngineState
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.model.Song
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.math.abs

/** Plays song previews on an engine of their own, on the chosen device and at the player's volume. */
class PreviewEngine(
    private val device: suspend () -> String?,
    private val volume: StateFlow<Float>,
    private val open: () -> PlaybackEngine,
) : PreviewOutput {
    override suspend fun play(song: Song, startMs: suspend (Long) -> Long, onPlaying: (Long) -> Unit) {
        val engine = open()
        var fade = 0f
        fun level(value: Float) { fade = value; engine.setVolume(volumeGain(volume.value) * value) }
        try {
            engine.setOutput(device(), exclusive = false)
            level(0f)
            val listed = song.durationSec * 1000L
            // the stream opens while the lyrics are looked up
            engine.setQueue(listOf(song), 0, listed * 2 / 5, play = false)
            if (listed > 0) engine.seekTo(startMs(listed))
            val opened = withTimeout(LOAD_MS) { engine.reach { it.phase == EnginePhase.READY && (it.durationMs > 0 || listed > 0) } }
            val length = opened.durationMs.takeIf { it > 0 } ?: listed
            // the stream can be another length than the library said
            val wanted = startMs(length)
            val start = opened.positionMs.takeIf { abs(it - wanted) < 500 } ?: wanted.also(engine::seekTo)
            val end = minOf(start + PreviewWindow.LENGTH_MS, length)
            engine.play()
            val began = withTimeout(LOAD_MS) { engine.reach { it.isPlaying && it.positionMs in (start + 1)..end } }
            onPlaying(end - began.positionMs)
            var last = began.positionMs
            var stalled = 0L
            while (true) {
                val now = engine.state.value
                now.check()
                if (now.phase == EnginePhase.ENDED || !now.playWhenReady || now.positionMs >= end) break
                stalled = if (now.positionMs != last) 0 else stalled + STEP_MS
                if (stalled > LOAD_MS) error("The preview stopped loading.")
                last = now.positionMs
                level(minOf(1f, ((end - now.positionMs).toFloat() / FADE_OUT_MS).coerceAtLeast(0f), fade + STEP_MS.toFloat() / FADE_IN_MS))
                delay(STEP_MS)
            }
        } finally {
            withContext(NonCancellable) {
                val from = fade
                if (engine.state.value.isPlaying && from > 0f) for (step in 4 downTo 0) { level(from * step / 5); delay(20) }
                engine.close()
            }
        }
    }

    private suspend fun PlaybackEngine.reach(wanted: (EngineState) -> Boolean) = state.first { it.check(); wanted(it) }

    private fun EngineState.check() { error?.let { error(it.message) } }

    private companion object {
        const val LOAD_MS = 20_000L
        const val STEP_MS = 25L
        const val FADE_IN_MS = 400
        const val FADE_OUT_MS = 800
    }
}

/** Pauses whatever aurora is playing, here or on a connected device, and frees a device this one holds for itself. */
class PausedForPreview(private val player: PlayerController) : PreviewedPlayer {
    override val playing: Flow<Boolean> = player.state.map { it.isPlaying }.distinctUntilChanged()

    override fun hold() {
        if (player.state.value.isPlaying) player.togglePlay()
        player.shareOutput(true)
    }

    override fun release(resume: Boolean) {
        player.shareOutput(false)
        if (resume && !player.state.value.isPlaying) player.togglePlay()
    }
}
