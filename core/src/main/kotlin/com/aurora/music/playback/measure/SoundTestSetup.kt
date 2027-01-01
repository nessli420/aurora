package com.aurora.music.playback.measure

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackSpaceMode
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.ir.ImpulseLibraryFiles
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.activeFor
import com.aurora.music.playback.engine.OutputRateNegotiator
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.loudness.GainPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** All that shapes the sound between a decoder and the output. */
data class SoundTestSetup(
    val sound: DspChainSettings,
    val sourceRate: Int,
    val outputRate: Int = sourceRate,
    val encoding: PcmEncoding = PcmEncoding.FLOAT_32_LE,
    val sourcePrecision: SamplePrecision = SamplePrecision.PCM_SIGNED_16,
    val policy: OutputRatePolicy = OutputRatePolicy(),
    val reverb: ReverbPrefs = ReverbPrefs(),
    val impulse: ImpulseResponse? = null,
    val impulses: Map<String, ImpulseResponse> = emptyMap(),
    /** what Aurora itself turns the samples down by behind the chain. */
    val volume: Double = 1.0,
    val listening: ListeningVolume = ListeningVolume(volume),
    /** the equalizer of the system also changes the sound, where nothing here can see it. */
    val systemEffects: Boolean = false,
    /** android's path of 16 bits, which rounds a song with more digits before the effects too. */
    val sixteenBit: Boolean = false,
    /** nothing plays, so a common format is taken. */
    val assumed: Boolean = false,
    /** the same, but because what plays doesn't tell its format. */
    val unknown: Boolean = false,
    /** the output of now takes songs without any of these settings. */
    val bypassed: Boolean = false,
)

/** What loudness stages go by: the gain of the volume, its share of the steps and the level of a full scale sine, where known. */
data class ListeningVolume(val gain: Double = 1.0, val fraction: Double = Double.NaN, val fullScaleDb: Double = Double.NaN)

/** Why a number is left out. */
enum class LeftOut { SYSTEM_EFFECTS, FOLLOWS_LEVEL, ADDS_SOUND, MOVES, RINGS, FOLLOWS_VOLUME, MIXES_SIDES, REPLAY_GAIN, SAME_RATE, SILENT, NO_TIME }

/** The settings that play now, with the impulse responses that can be read. */
class SoundNow(val sound: DspChainSettings, val policy: OutputRatePolicy, val reverb: ReverbPrefs, val impulse: ImpulseResponse?,
    val impulses: Map<String, ImpulseResponse>, val bypassed: Boolean)

suspend fun SettingsStore.soundNow(): SoundNow {
    val settings = processingSettings.first(); val pinned = pinnedCorrection.first()
    val entries = engineImpulseAssets.first(); val audio = settings.audio
    val (legacy, rooms) = withContext(Dispatchers.IO) {
        audio.dspConvIrPath.takeIf { it.isNotBlank() }?.let { ImpulseResponse.loadWavResult(File(it)).getOrNull() } to entries.mapNotNull { entry ->
            ImpulseLibraryFiles.validateAsset(entry, entry.prepared != null).getOrNull()?.let { ImpulseResponse.loadWavResult(it).getOrNull() }?.let { entry.id to it }
        }.toMap()
    }
    return SoundNow(DspChainSettings(audio, settings.playback.monoAudio, settings.rack, GainPolicy.of(audio, settings.playback), pinned.playing),
        outputRatePolicy.first(), reverbPrefs.first(), legacy, rooms, pinned.bypassed)
}

/** what plays now goes to the output without any of these settings. */
val SignalPath.bypassesSettings: Boolean
    get() = active && processing.detail.let { "processor chain bypassed" in it || "processing bypassed" in it || it.startsWith("Bypassed") }

/** What the settings that play now do, for the format that plays now. [sixteenBit] is android's path of 16 bits, which never changes the rate. */
suspend fun SettingsStore.soundTestSetup(path: SignalPath, volume: Double = 1.0, listening: ListeningVolume = ListeningVolume(volume),
    systemEffects: Boolean = false, sixteenBit: Boolean = false): SoundTestSetup {
    val now = soundNow(); val policy = now.policy
    val bypassed = now.bypassed || path.bypassesSettings
    val format = if (bypassed) null else soundTestFormat(path)
    val source = format?.sourceRate ?: 44_100
    return SoundTestSetup(
        now.sound,
        source, format?.outputRate ?: if (sixteenBit) source else OutputRateNegotiator.choose(source, policy, COMMON_RATES).sampleRate,
        format?.encoding ?: if (sixteenBit) PcmEncoding.SIGNED_16_LE else PcmEncoding.FLOAT_32_LE, format?.sourcePrecision ?: SamplePrecision.PCM_SIGNED_16, policy, now.reverb, now.impulse, now.impulses,
        volume.coerceIn(0.0, 1.0), listening, systemEffects && now.sound.audio.systemEffects, sixteenBit, format == null && !path.active, format == null && path.active, bypassed)
}

class SoundTestFormat(val sourceRate: Int, val sourcePrecision: SamplePrecision, val outputRate: Int, val encoding: PcmEncoding)

/** The formats that are open now, null while nothing plays or something on the way doesn't tell. */
fun soundTestFormat(path: SignalPath): SoundTestFormat? {
    if (!path.active) return null
    val source = path.source.format ?: return null; val decoded = path.decoder.format ?: return null; val out = path.outputStage.format ?: return null
    val rate = decoded.rateHz?.takeIf { it in RATES } ?: return null
    val outputRate = out.rateHz?.takeIf { it in RATES } ?: return null
    val encoding = if (out.encoding == FLOAT) PcmEncoding.FLOAT_32_LE else when (out.bitDepth) {
        16 -> PcmEncoding.SIGNED_16_LE; 24 -> PcmEncoding.SIGNED_24_LE; 32 -> PcmEncoding.SIGNED_32_LE
        else -> return null
    }
    // a mix of more channels or a halved rate has more digits than the file
    val whole = listOf(decoded, source.takeIf { it.rateHz == rate && (it.channels ?: 2) <= 2 }).firstOrNull { it?.encoding == INTEGER }
    val precision = when (whole?.bitDepth) {
        8 -> SamplePrecision.PCM_SIGNED_8; 16 -> SamplePrecision.PCM_SIGNED_16; 24 -> SamplePrecision.PCM_SIGNED_24; 32 -> SamplePrecision.PCM_SIGNED_32
        else -> if (source.encoding == FLOAT || source.encoding == INTEGER || source.encoding == "DSD") SamplePrecision.FLOAT_64 else SamplePrecision.FLOAT_32
    }
    return SoundTestFormat(rate, precision, outputRate, encoding)
}

private const val INTEGER = "integer PCM"
private const val FLOAT = "float PCM"
private val RATES = 8_000..768_000
private val COMMON_RATES = intArrayOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)

internal val AudioPrefs.systemEffects get() = dspMode == DspMode.SYSTEM && (eqEnabled || bassBoost > 0 || virtualizer > 0 || loudnessGain > 0)

private fun MutableSet<LeftOut>.addAll(audio: AudioPrefs) {
    if (audio.dspCompEnabled) add(LeftOut.FOLLOWS_LEVEL)
    if (audio.dspSaturation > 0) add(LeftOut.ADDS_SOUND)
    if (audio.dspCrossfeed > 0 || audio.dspWidth != 1f) add(LeftOut.MIXES_SIDES)
}

/** what in the settings makes one curve or one number misleading. */
internal fun SoundTestSetup.effects(): Set<LeftOut> = buildSet {
    if (systemEffects) add(LeftOut.SYSTEM_EFFECTS)
    if (sound.mono) add(LeftOut.MIXES_SIDES)
    if (reverb.enabled) add(LeftOut.RINGS)
    val rack = sound.rack.activeFor(sound.audio.dspMode)
    if (rack == null) { if (sound.audio.dspMode == DspMode.CUSTOM) addAll(sound.audio); return@buildSet }
    for (node in rack.nodes) if (!node.bypass && node.wet > 0f) when (node.kind) {
        RackNodeKind.LEGACY_DSP -> addAll(node.audio)
        RackNodeKind.COMPRESSOR, RackNodeKind.DYNAMIC_EQ, RackNodeKind.MULTIBAND, RackNodeKind.DYNAMICS -> add(LeftOut.FOLLOWS_LEVEL)
        RackNodeKind.SATURATION -> if (node.audio.dspSaturation > 0) add(LeftOut.ADDS_SOUND)
        RackNodeKind.TONE -> if (node.tone?.bends != false) add(LeftOut.ADDS_SOUND)
        RackNodeKind.CROSSFEED -> if (node.audio.dspCrossfeed > 0) add(LeftOut.MIXES_SIDES)
        RackNodeKind.STEREO -> if (node.audio.dspWidth != 1f) add(LeftOut.MIXES_SIDES)
        RackNodeKind.SPACE -> add(LeftOut.RINGS)
        RackNodeKind.MODULATION -> add(LeftOut.MOVES)
        RackNodeKind.LOUDNESS -> add(LeftOut.FOLLOWS_VOLUME)
        // what these do to one side or how long they ring is measured
        RackNodeKind.UTILITY, RackNodeKind.CONVOLUTION, RackNodeKind.GAIN, RackNodeKind.EQ, RackNodeKind.LIMITER, RackNodeKind.DELAY, RackNodeKind.ALIGNMENT_DELAY -> {}
    }
}
