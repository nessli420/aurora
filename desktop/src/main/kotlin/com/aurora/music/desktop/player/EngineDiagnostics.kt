package com.aurora.music.desktop.player

import com.aurora.music.data.SignalPath
import com.aurora.music.desktop.audio.EngineEvent
import com.aurora.music.desktop.audio.EngineState
import com.aurora.music.desktop.audio.OutputInfo
import com.aurora.music.desktop.audio.PlaybackEngine
import com.aurora.music.desktop.audio.signalPath
import com.aurora.music.desktop.audio.QueueEntry
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticLevel
import com.aurora.music.diagnostics.DiagnosticProbe
import com.aurora.music.diagnostics.DiagnosticProbes
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.diagnostics.StuckPlayback
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

/** What a running diagnostic gets to hear from the engine. */
internal fun engineProbes(engine: PlaybackEngine): List<DiagnosticProbe> = listOf(
    DiagnosticProbe(DiagnosticArea.PLAYBACK) {
        var before: EngineState? = null
        engine.state.collect { state ->
            changes(before, state).forEach { Diagnostics.note(DiagnosticArea.PLAYBACK) { it } }
            state.error?.takeIf { it != before?.error }?.let { Diagnostics.note(DiagnosticArea.PLAYBACK, DiagnosticLevel.ERROR) { "${it.kind.name.lowercase()}: ${it.message}" } }
            before = state
        }
    },
    DiagnosticProbe(DiagnosticArea.PLAYBACK) { engine.events.collect(::tell) },
    DiagnosticProbe(DiagnosticArea.PLAYBACK) {
        val stuck = StuckPlayback()
        while (true) {
            val state = engine.state.value
            stuck.sample(state.effectivelyPlaying, state.positionMs, System.nanoTime() / 1_000_000)
            delay(1_000)
        }
    },
    DiagnosticProbes.changes(DiagnosticArea.AUDIO, flow { while (true) { emit(engine.state.value); delay(500) } }) { state ->
        "decoder ${state.decoderName ?: "none"}, ${state.output.told()}, processing ${if (state.processing.dspActive) state.processing.dspDescription.ifBlank { "on" } else "off"}" +
            state.processing.rateFallbackReason?.let { ", $it" }.orEmpty()
    },
    DiagnosticProbes.signalPath { runCatching { engine.signalPath() }.getOrDefault(SignalPath()) },
)

private fun OutputInfo?.told() = if (this == null) "no output" else
    "output ${if (exclusive) "exclusive" else "shared"} at $sampleRate Hz $encoding${if (followsDefault) " on the default device" else ""}${fallbackReason?.let { " ($it)" }.orEmpty()}"

private fun QueueEntry?.told() = if (this == null) "nothing" else
    "${Diagnostics.song(song.id, song.title, song.artist)} from ${song.streamUrl.substringBefore(':', "an unknown source")}"

private fun changes(old: EngineState?, now: EngineState): List<String> = buildList {
    if (old?.current?.uid != now.current?.uid) add("current: ${now.current.told()}, ${now.index + 1} of ${now.entries.size}")
    else if (old?.entries?.size != now.entries.size) add("the queue holds ${now.entries.size} songs")
    if (old?.playWhenReady != now.playWhenReady) add(if (now.playWhenReady) "play" else "pause")
    if (old?.phase != now.phase) add("${now.phase.name.lowercase()} at ${now.positionMs} ms of ${now.durationMs} ms")
    if (old?.shuffle != now.shuffle) add("shuffle ${if (now.shuffle) "on" else "off"}")
    if (old?.repeat != now.repeat) add("repeat ${now.repeat.name.lowercase()}")
    if (old?.speed != now.speed) add("speed ${now.speed}")
    if (old?.pitch != now.pitch || old?.keepPitch != now.keepPitch) add(if (now.keepPitch) "pitch ${now.pitch} semitones" else "pitch follows the speed")
    if (old != null && old.crossfading != now.crossfading) add(if (now.crossfading) "crossfade begins" else "crossfade ends")
}

private fun tell(event: EngineEvent) = when (event) {
    is EngineEvent.Transition -> Diagnostics.note(DiagnosticArea.PLAYBACK) { "${event.from.told()} to ${event.to.told()} (${event.reason.name.lowercase()}), left at ${event.endPositionMs} ms" }
    is EngineEvent.Discontinuity -> Diagnostics.note(DiagnosticArea.PLAYBACK) { "moved from ${event.fromMs} ms to ${event.toMs} ms" }
    EngineEvent.Ended -> Diagnostics.note(DiagnosticArea.PLAYBACK) { "at the end of the queue" }
    is EngineEvent.Failed -> Diagnostics.note(DiagnosticArea.PLAYBACK, DiagnosticLevel.ERROR) { "${event.entry.told()} failed, ${event.failure.kind.name.lowercase()}: ${event.failure.message}" }
    is EngineEvent.ConnectionLost -> Diagnostics.note(DiagnosticArea.PLAYBACK, DiagnosticLevel.WARN) { "${event.entry.told()}: connection lost, waiting" }
    is EngineEvent.OutputFallback -> Diagnostics.note(DiagnosticArea.PLAYBACK, DiagnosticLevel.WARN) { "another output: ${event.reason}" }
    is EngineEvent.HardwareVolumeChanged -> Unit
}
