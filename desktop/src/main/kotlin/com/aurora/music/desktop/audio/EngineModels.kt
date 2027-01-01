package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.model.Song
import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.playback.loudness.GainPolicy

enum class RepeatMode { OFF, ALL, ONE }

enum class EnginePhase { IDLE, BUFFERING, READY, ENDED }

enum class TransitionReason { AUTO, REPEAT, SEEK, QUEUE_CHANGED }

enum class ShuffleTarget { ON, OFF, TOGGLE }

data class QueueEntry(val uid: Long, val song: Song)

data class PlaybackFailure(val kind: Kind, val message: String) {
    enum class Kind { UNSUPPORTED_SOURCE, SOURCE_UNAVAILABLE, DECODE, OUTPUT }
}

data class OutputInfo(
    val deviceId: String?,
    val deviceName: String?,
    val exclusive: Boolean,
    val sampleRate: Int,
    val encoding: OutputEncoding,
    val followsDefault: Boolean,
    val fallbackReason: String? = null,
    val hardwareVolumeDb: Double? = null,
    val realtimeRefused: Boolean = false,
    // the stream carries dsd, which only looks like pcm
    val dop: Boolean = false,
)

/** The part that changes speed and pitch: the rate it gives out, and the filter it resamples with, null where it does not. */
data class StageFacts(val rate: Int, val quality: ResamplerQuality?, val lookaheadFrames: Int)

data class ProcessingFacts(
    val dspActive: Boolean = false,
    val dspDescription: String = "",
    val preparation: ConvolutionPreparationState = ConvolutionPreparationState.IDLE,
    val resampling: Boolean = false,
    val stage: StageFacts? = null,
    val gainApplied: Boolean = false,
    val level: GainPolicy.Level? = null,
    val quantized: Boolean = false,
    val ditherLabel: String? = null,
    val bitPerfect: Boolean = false,
    val rateFallbackReason: String? = null,
)

data class EngineState(
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = -1,
    val positionMs: Long = 0,
    val durationMs: Long = -1,
    val playWhenReady: Boolean = false,
    val phase: EnginePhase = EnginePhase.IDLE,
    val live: Boolean = false,
    // the song a live stream names in its metadata; blank once it names none, null if it never has
    val streamTitle: String? = null,
    val shuffle: Boolean = false,
    val shuffleRestoreIds: List<String>? = null,
    val repeat: RepeatMode = RepeatMode.OFF,
    val speed: Float = 1f,
    // in semitones, and without effect while the pitch follows the speed
    val pitch: Int = 0,
    val keepPitch: Boolean = false,
    val volume: Float = 1f,
    val crossfading: Boolean = false,
    val source: StreamInfo? = null,
    val decoderName: String? = null,
    val output: OutputInfo? = null,
    val processing: ProcessingFacts = ProcessingFacts(),
    // how often the output ran dry while it played, null while no output could tell
    val dropouts: Long? = null,
    val error: PlaybackFailure? = null,
) {
    val current: QueueEntry? get() = entries.getOrNull(index)
    val isPlaying: Boolean get() = playWhenReady && phase == EnginePhase.READY
    /** What speed and pitch come to, [Pace.NONE] when the song plays as it is. */
    val pace: Pace get() = Pace.of(speed.toDouble(), pitch, keepPitch)
    val effectivelyPlaying: Boolean get() = isPlaying || playWhenReady && phase == EnginePhase.BUFFERING
}

sealed interface EngineEvent {
    data class Transition(val from: QueueEntry?, val to: QueueEntry?, val reason: TransitionReason, val endPositionMs: Long?) : EngineEvent
    data class Discontinuity(val entry: QueueEntry, val fromMs: Long, val toMs: Long) : EngineEvent
    data object Ended : EngineEvent
    data class Failed(val entry: QueueEntry?, val failure: PlaybackFailure) : EngineEvent
    /** The song's stream is out of reach and playback waits for it to come back. */
    data class ConnectionLost(val entry: QueueEntry) : EngineEvent
    data class OutputFallback(val reason: String) : EngineEvent
    data class HardwareVolumeChanged(val gain: Float) : EngineEvent
}

/** How long the engine keeps a device it does not need, waits for one it needs, and leaves exclusive mode alone after a refusal. */
data class OutputTimes(
    val releaseMs: Long = 5_000,
    val defaultMs: Long = 2_000,
    val refusedMs: Long = 30_000,
    // how long a song that starts in its middle takes to come in
    val rampMs: Int = 8,
    // silence for a dac that has just been opened, since many mute while they lock to a rate
    val settleMs: Int = 150,
)

data class EngineConfig(
    val crossfadeMs: Int = 0,
    val crossfadeCurve: String = "POWER",
    val crossfadeHeadroom: Boolean = true,
    val gapless: Boolean = true,
    val replayGain: GainPolicy = GainPolicy(),
    val outputRatePolicy: OutputRatePolicy = OutputRatePolicy(),
    val bufferMs: Int = 250,
    val maxConsecutiveFailures: Int = 5,
    val silentOutputMs: Long = 5_000,
    val hardwareVolume: Boolean = true,
    // dsd goes to an exclusive output as it is, for a dac that knows dop
    val dop: Boolean = false,
)
