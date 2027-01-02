package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.model.Song
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.PcmLevelMeter
import com.aurora.music.playback.VisualizerController
import com.aurora.music.playback.chain.DspChainReport
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.engine.RackNodeMeter
import com.aurora.music.playback.proof.NoProof
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** How many semitones a song goes up or down at most. */
const val MAX_PITCH = 6

/** Something that plays with the listener's equaliser, effects and room. */
interface SoundTarget {
    fun applyDsp(settings: DspChainSettings)
    fun setLegacyImpulse(impulse: ImpulseResponse?, makeupDb: Float)
    fun setRackImpulses(impulses: Map<String, ImpulseResponse>)
    fun setReverb(prefs: com.aurora.music.data.ReverbPrefs) {}
}

private val NothingToProve: StateFlow<ProofTarget> = MutableStateFlow(NoProof(ProofReason.NOTHING_PLAYING))

interface PlaybackEngine : SoundTarget, AutoCloseable {
    val state: StateFlow<EngineState>
    val events: SharedFlow<EngineEvent>
    val outputs: StateFlow<List<AudioDevice>>
    val exclusiveAvailable: Boolean get() = true
    val config: EngineConfig
    val beforeMeter: PcmLevelMeter
    val afterMeter: PcmLevelMeter
    /** what the bit-perfect check can look at now. */
    val proof: StateFlow<ProofTarget> get() = NothingToProve
    /** the level in dB SPL of a full scale sine with aurora's own volume all the way up, null when no calibration knows it. */
    fun calibrate(fullScaleDb: Double?) = Unit
    var visualizer: VisualizerController?

    fun setQueue(songs: List<Song>, startIndex: Int = 0, startPositionMs: Long = 0, play: Boolean = true)
    fun insert(index: Int, songs: List<Song>)
    fun append(songs: List<Song>)
    /** Adds what was still missing of the list this queue was started with, in its order: behind its last song, or mixed in while shuffled. */
    fun fill(songs: List<Song>)
    fun move(from: Int, to: Int)
    fun remove(fromIndex: Int, toIndex: Int = fromIndex + 1)
    fun replace(index: Int, song: Song)
    fun clear()
    fun seekTo(index: Int, positionMs: Long)
    fun seekTo(positionMs: Long)
    /** Plays [index] again from the start with its stream looked up afresh, for when what it resolves to has changed. */
    fun reload(index: Int) = seekTo(index, 0)
    // puts [song] at [index] with its stream looked up afresh, carrying on from [positionMs]
    fun swap(index: Int, song: Song, positionMs: Long) { replace(index, song); seekTo(index, positionMs) }
    fun next()
    fun previousItem()
    fun play()
    fun pause()
    fun stop()
    fun setRepeat(mode: RepeatMode)
    // [originalOrder] is what turning shuffle off goes back to, right away when it is off
    fun setShuffle(target: ShuffleTarget, originalOrder: List<String>? = null)
    /** [pitch] in semitones from -[MAX_PITCH] to [MAX_PITCH], which only counts while the pitch is kept. */
    fun setSpeed(speed: Float, pitch: Int = 0)
    /** Off, the pitch follows the speed. */
    fun setKeepPitch(keep: Boolean) {}
    fun setVolume(volume: Float, unmute: Boolean = false)
    /** The volume that counts now, which a dac may have set. */
    val volume: Float get() = state.value.volume
    fun sleepFade(fadeMs: Int)
    fun wakeFade(fadeMs: Int)
    /** While on, songs are heard to their end: none fades into the next. */
    fun playWhole(on: Boolean) {}
    fun configure(config: EngineConfig)
    /** [briefly] when an exclusive device is only shared until something else has played on it. */
    fun setOutput(deviceId: String?, exclusive: Boolean, briefly: Boolean = false)
    /** the id of the output that [setOutput] would play on, as the state names it while it plays; null for a nameless one. */
    fun reportedDevice(deviceId: String?, exclusive: Boolean): String? = deviceId ?: outputs.value.firstOrNull { it.isDefault }?.id
    fun dspReport(): DspChainReport?
    fun rackMeters(): List<RackNodeMeter>
}
