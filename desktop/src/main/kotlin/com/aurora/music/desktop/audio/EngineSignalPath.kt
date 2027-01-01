package com.aurora.music.desktop.audio

import com.aurora.music.data.AudioMeasurements
import com.aurora.music.data.AudioSpectrum
import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.PcmLevels
import com.aurora.music.data.Preservation
import com.aurora.music.data.SignalFormat
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.playback.PcmSpectrumAnalyzer
import com.aurora.music.playback.chain.DspChainReport
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.engine.RackNodeMeter
import java.util.Locale

fun PlaybackEngine.signalPath(): SignalPath {
    val before = beforeMeter.snapshot()
    return state.value.signalPath(dspReport(), before, afterMeter.snapshot(), rackMeters(), before?.let { spectrum(it) },
        afterMeter.loudnessSnapshot(), beforeMeter.loudnessSnapshot())
}

fun PlaybackEngine.takeSpectrum(on: Boolean) {
    beforeMeter.spectrumEnabled = on
    afterMeter.spectrumEnabled = on
}

fun PlaybackEngine.watchLoudness(on: Boolean) {
    beforeMeter.watchLoudness(on)
    afterMeter.watchLoudness(on)
}

fun PlaybackEngine.startLoudnessOver() {
    beforeMeter.startLoudnessOver()
    afterMeter.startLoudnessOver()
}

/** Of a mix, which has decks and an output of its own that nothing measures. */
internal fun mixSignalPath() = SignalPath(
    active = true, output = "${outputApi(false)} shared · Mix", preservation = Preservation.MODIFIED,
    note = "Mix playback applies per-deck processing and gains",
    reasons = listOf("Mix uses independent decoded decks, per-clip processing and timeline gains"),
    source = SignalStage("Source", "Multiple mix clips; no single source format", "Active mix"),
    decoder = SignalStage("Decoder", "Independent FFmpeg decoders; per-deck formats not instrumented", "Active mix"),
    processing = SignalStage("Processing", "Per-deck processing → timeline gains → sum → global processing → volume", "Mix processing order; what is active is not measured here"),
    resampling = SignalStage("Resampling", "Each deck to the rate of the output where it differs", "Mix processing order"),
    outputStage = SignalStage("Output", "Shared ${outputApi(false)} stream · 32-bit float", "Active mix", SignalFormat(bitDepth = 32, channels = 2, encoding = "float PCM")),
    device = SignalStage("Device", "Hardware format and downstream processing unknown"),
)

// as old as the levels beside it, so that a pause keeps both and an earlier song's never shows
private fun PlaybackEngine.spectrum(levels: PcmLevels): AudioSpectrum? {
    if (!beforeMeter.spectrumEnabled) return null
    return PcmSpectrumAnalyzer.snapshot(beforeMeter.spectrum.windows(), afterMeter.spectrum.windows(),
        minOf(System.nanoTime(), levels.measuredAtNanos + 1_000_000_000L))
}

private fun EngineState.levelText(): String? {
    val level = processing.level?.takeIf { it.db != 0.0 } ?: return null
    return (if (level.tagged) "ReplayGain " else "A level for songs without ReplayGain of ") + String.format(Locale.US, "%+.1f dB", level.db) +
        if (level.held > 0.05) String.format(Locale.US, " (%.1f dB held back so the peak of the song fits)", level.held) else ""
}

private fun semitones(pitch: Int) = "%+d ".format(Locale.US, pitch) + if (pitch in -1..1) "semitone" else "semitones"

private fun EngineState.paceText(): String? {
    val pace = pace
    val pieces = (if (pace.stretches) ", short pieces of sound are repeated or left out" else "") + ", then resampled"
    return when {
        pace == Pace.NONE -> null
        !keepPitch -> "Playback speed ${speed}x changes tempo and pitch"
        !pace.changesPitch -> "Playback speed ${speed}x keeps the pitch, short pieces of sound are repeated or left out"
        pace.speed == 1.0 -> "Pitch ${semitones(pitch)} at the same speed$pieces"
        else -> "Playback speed ${speed}x and pitch ${semitones(pitch)}$pieces"
    }
}

// what the part that changes speed and pitch does to the rate, which is nothing when it only stretches
private fun StageFacts.resamplingText(rate: Int): String? = when {
    quality != null -> "${if (this.rate == rate) "At $rate Hz" else "$rate → ${this.rate} Hz"} for speed and pitch · Bandlimited SRC, ${quality.label}"
    this.rate != rate -> "$rate Hz samples play at ${this.rate} Hz for the speed"
    else -> null
}

fun EngineState.signalPath(report: DspChainReport?, before: PcmLevels?, after: PcmLevels?, nodeMeters: List<RackNodeMeter>,
    spectrum: AudioSpectrum? = null, loudness: LiveLoudness? = null, sourceLoudness: LiveLoudness? = null): SignalPath {
    if (current == null) return SignalPath()
    val info = source
    val out = output
    if (info == null || out == null) {
        return SignalPath(active = true, opening = true, note = "Opening the source", reasons = listOf("The decoder or the output is not open yet"))
    }
    val format = info.sampleFormat
    val dop = info.dop && out.dop
    val chainRate = processing.stage?.rate ?: info.sampleRate
    val paced = processing.stage?.resamplingText(info.sampleRate)
    val fitsOutput = dop || format.kind == SampleKind.INTEGER && format.bits <= out.encoding.validBits && info.channels <= 2 && info.decimatedFrom == 0 && !info.dsd
    val modified = buildList {
        if (info.channels > 2) add("${info.channels} channels are mixed down to stereo by ITU-R BS.775, a separate bass channel (LFE) is left out")
        else if (info.channels != 2 && !dop) add("Channel count changes from ${info.channels} to 2")
        if (info.dsdRate > 0 && !dop) add("DSD converted to ${info.sampleRate} Hz float PCM with a low-pass decimator")
        else if (info.dsd && !dop) add("DSD converted to PCM at ${info.fileRate} Hz")
        if (info.decimatedFrom > 0) add("Decimated from ${info.decimatedFrom} Hz to ${info.sampleRate} Hz in the decoder")
        if (processing.dspActive) add("Aurora processing changes samples")
        if (processing.resampling) add("Resampled from $chainRate Hz to ${out.sampleRate} Hz")
        paceText()?.let(::add)
        levelText()?.let { add("$it is applied before processing") }
        if (processing.gainApplied) add("Volume or crossfade gain is applied")
        if (!out.encoding.isFloat && (processing.quantized || !fitsOutput)) {
            add("Samples are quantized to ${out.encoding.validBits}-bit integers" + (processing.ditherLabel?.let { " with $it" } ?: ""))
        }
    }
    val unknown = listOfNotNull(
        "The DSD bits go out as they are (DoP). Volume in software, equalizer, effects, ReplayGain and crossfade are left out".takeIf { dop },
        out.fallbackReason,
        processing.rateFallbackReason,
        report?.measuredRoomFailure?.let { "The measured room could not be prepared, the modelled one plays instead. $it" },
        report?.convolutionUnavailableReason,
        if (out.exclusive) "Driver and DAC behavior beyond the exclusive ${outputApi(true)} stream are not verified"
        else if (HostPlatform.isWindows) "Windows mixes shared-mode audio in 32-bit float; system volume, effects and other streams are not observed"
        else "The system sound server mixes shared-mode audio; system volume, effects and other streams are not observed",
    )
    val reasons = (modified + unknown).distinct()
    val preserved = modified.isEmpty() && processing.bitPerfect
    val processingDetail = buildList {
        if (dop) add("Bypassed" + if (info.channels == 1) ". The one channel goes to both sides" else "")
        // a stage that can't run is named even when nothing else changes the samples
        else add(if (processing.dspActive || "(unavailable: " in processing.dspDescription) processing.dspDescription.ifBlank { "Custom DSP" }
            else "No active Aurora sample-processing node")
        if (processing.gainApplied) add("Gain applied after processing")
        if (crossfading) add("Two decks are crossfading")
    }.joinToString(". ")
    return SignalPath(
        active = true, codec = info.codec, sampleRateHz = if (info.dsdRate > 0) info.dsdRate else info.fileRate, bitDepth = format.bits, channels = info.channels,
        output = if (dop) "DoP · ${outputApi(true)} exclusive" else if (out.exclusive) "${outputApi(true)} exclusive" else "${outputApi(false)} shared", bitPerfect = preserved,
        note = reasons.first(), preservation = when {
            modified.isNotEmpty() -> Preservation.MODIFIED
            preserved -> Preservation.PRESERVED
            else -> Preservation.UNKNOWN
        },
        reasons = reasons,
        source = SignalStage("Source", listOfNotNull(info.container, info.codec, info.bitrate.takeIf { it > 0 }?.let { "$it bit/s" })
            .joinToString(" · "), if (info.container == "sacd") "Table of contents of the disc image" else "FFmpeg stream probe; upstream transcoding history may be unknown",
            if (info.dsd) SignalFormat(info.fileRate * 8, 1, info.channels, "DSD")
            else SignalFormat(info.fileRate, format.bits.takeIf { it > 0 }, info.channels, when (format.kind) {
                SampleKind.INTEGER -> "integer PCM"
                SampleKind.FLOAT -> "float PCM"
                SampleKind.LOSSY -> "lossy"
            })),
        decoder = if (dop) SignalStage("Decoder", decoderName ?: "Raw DSD", "No PCM conversion", SignalFormat(info.dsdRate, 1, info.channels, "DSD"))
            else if (info.dsdRate > 0) SignalStage("Decoder", decoderName ?: "Decoder unknown", "The bits go through a low-pass filter with 48 kHz as its corner, straight to binary64 stereo",
                SignalFormat(info.sampleRate, 64, 2, "float PCM"))
            else SignalStage("Decoder", decoderName ?: "Decoder unknown", "FFmpeg decoder output converted to binary64 stereo" + (if (info.decimatedFrom > 0) ", low-pass filtered and decimated" else "") +
            if (info.channels > 2) ". The mix is lowered by the power the channels can add up to, and a limiter holds peaks above full scale" else "",
            SignalFormat(info.sampleRate, 64, 2, "float PCM")),
        processing = SignalStage("Processing", processingDetail,
            if (dop) "Equalizer, effects, ReplayGain, crossfade, volume in software, dither and PCM meters are bypassed" else "Current chain configuration and runtime processing state"),
        resampling = if (dop) SignalStage("Resampling", "None", "Original DSD bit rate") else SignalStage("Resampling", listOfNotNull(
            if (info.dsdRate > 0) "DSD${info.dsdRate / 44_100} → ${info.sampleRate} Hz · Decimated in the decoder" else null,
            if (info.decimatedFrom > 0) "${info.decimatedFrom} → ${info.sampleRate} Hz · Decimated in the decoder" else null,
            paced,
            processing.rateFallbackReason ?: when {
                processing.resampling -> "$chainRate → ${out.sampleRate} Hz · Bandlimited SRC" + (report?.resamplerQuality?.let { ", ${it.label}" } ?: "")
                info.decimatedFrom > 0 || info.dsdRate > 0 || paced != null -> null
                else -> "Following source rate"
            },
        ).joinToString(". "), "Configured chain rates"),
        outputStage = SignalStage("Output", "${if (out.exclusive) "Exclusive" else "Shared"} ${outputApi(out.exclusive)} stream · ${out.encoding.label}" + if (dop) " · DoP" else "",
            "Open ${outputApi(out.exclusive)} stream format" +
                if (out.realtimeRefused) "; the system refused the output thread realtime priority, so a busy computer can cause dropouts" else "",
            SignalFormat(out.sampleRate, out.encoding.validBits, 2, if (dop) "DoP carrier" else if (out.encoding.isFloat) "float PCM" else "integer PCM")),
        device = SignalStage("Device", listOfNotNull(if (out.followsDefault) "System default output" else "Selected output",
            out.hardwareVolumeDb?.let { "DAC hardware volume " + String.format(Locale.US, "%.1f dB", it) }).joinToString(" · "),
            if (dop) "Active ${outputApi(true)} endpoint; whether the DAC recognizes DSD is not reported back"
            else "Active ${outputApi(out.exclusive)} endpoint; hardware format and downstream processing unknown"),
        latency = if (report == null || dop) SignalStage("Latency", "Processor delay unavailable") else SignalStage("Latency",
            "Rack: ${report.latencyFrames} frames · SRC: ${report.resamplerLookaheadFrames} frames" +
                (processing.stage?.takeIf { it.quality != null }?.let { " · Speed and pitch SRC: ${it.lookaheadFrames} frames" } ?: "") + " · Tail: ${report.tailFrames} frames",
            "Compiled processor delay; output buffer and hardware latency are not included"),
        // a dac with its own volume gets the samples at full level
        measurements = AudioMeasurements(before.takeUnless { dop }, after.takeUnless { dop }, isPlaying, after != null && !dop, crossfading, spectrum.takeUnless { dop },
            loudness.takeUnless { dop }, sourceLoudness.takeUnless { dop }, volumeIncluded = out.hardwareVolumeDb == null),
        opening = after == null && !dop,
        dropouts = dropouts,
        nodeMeters = nodeMeters,
        songId = current?.song?.id,
        correction = report?.correction,
    )
}

private val OutputEncoding.label: String get() = when (this) {
    OutputEncoding.S16 -> "16-bit integer"
    OutputEncoding.S24 -> "24-bit integer"
    OutputEncoding.S24_IN_32 -> "24-bit integer in 32-bit container"
    OutputEncoding.S32 -> "32-bit integer"
    OutputEncoding.F32 -> "32-bit float"
}
