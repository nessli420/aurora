package com.aurora.music.data

import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofState

/** Runtime evidence only. This is deliberately not persisted with preferences. */
enum class Preservation { PRESERVED, MODIFIED, UNKNOWN }

// the playing item's source format, published apart from the signal path so watching it stays cheap
data class StreamFormat(val mediaId: String, val codec: String, val sampleRateHz: Int, val bitDepth: Int, val bitrateKbps: Int)

private val LOSSLESS_FILES = setOf("flac", "alac", "wav", "aiff", "aif", "aifc", "ape", "wv", "tta", "dsf", "dff", "iso")

/** An m4a or mp4 holds aac as often as alac, so its [suffix] says nothing and the codec being played has to. */
fun suffixHidesCodec(suffix: String): Boolean = suffix.lowercase() in setOf("m4a", "mp4")

fun isLossless(suffix: String, codec: String?): Boolean =
    if (suffixHidesCodec(suffix)) PlayContext.losslessCodec(codec) == true
    // a wavpack file can be lossy, only playing it tells
    else suffix.lowercase() in LOSSLESS_FILES && codec?.contains("lossy", ignoreCase = true) != true

data class SignalFormat(
    val rateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val encoding: String? = null,
) {
    fun describe(): String = listOfNotNull(
        rateHz?.let { "$it Hz" }, bitDepth?.let { "$it-bit" },
        channels?.let { "$it channels" }, encoding,
    ).joinToString(" · ").ifBlank { "Unknown format" }
}

data class SignalStage(
    val title: String,
    val detail: String = "Unknown",
    val evidence: String = "Not observed",
    val format: SignalFormat? = null,
)

data class UsbDiagnostics(val completedFrames: Long, val pendingFrames: Long, val packetErrors: Long, val timeouts: Long)

data class SignalPath(
    val active: Boolean = false,
    // These compatibility fields describe the selected source, never the hardware output.
    val codec: String = "",
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val output: String = "",
    val bitPerfect: Boolean = false,
    val note: String = "Start playback to inspect its signal path.",
    val preservation: Preservation = Preservation.UNKNOWN,
    val reasons: List<String> = listOf("No active playback path"),
    val source: SignalStage = SignalStage("Source"),
    val decoder: SignalStage = SignalStage("Decoder"),
    val processing: SignalStage = SignalStage("Processing"),
    val resampling: SignalStage = SignalStage("Resampling"),
    val outputStage: SignalStage = SignalStage("Output"),
    val device: SignalStage = SignalStage("Device"),
    val latency: SignalStage = SignalStage("Latency", "Processor, sink and downstream latency are not measured"),
    val measurements: AudioMeasurements? = null,
    /** The first samples are still on their way, so what can be measured is not known yet. */
    val opening: Boolean = false,
    /** Effects of the system change the sound behind every measurement. */
    val systemEffects: Boolean = false,
    /** Media3 AudioTrack underrun notifications for the primary player's lifetime; null elsewhere. */
    val audioTrackUnderruns: Long? = null,
    /** How often a desktop output ran dry while it played, since the app started; null where nothing tells. */
    val dropouts: Long? = null,
    val usbDiagnostics: UsbDiagnostics? = null,
    val nodeMeters: List<com.aurora.music.playback.engine.RackNodeMeter> = emptyList(),
    /** The song this describes, where the player tells; never part of the report. */
    val songId: String? = null,
    /** What the stages say about a headphone correction, with the name somebody gave it, which the report leaves out. */
    val correction: String? = null,
    // samples go out past every effect of aurora
    val untouched: Boolean = false,
    // what the running comparison found, null while nobody looks; put in with [withProof]
    val proof: ProofReport? = null,
) {
    // a difference takes the claim back, and nothing it finds makes one; [bitPerfect] stays what the settings say
    fun withProof(report: ProofReport?): SignalPath {
        if (report?.state != ProofState.DIFFERENT || preservation != Preservation.PRESERVED) return copy(proof = report)
        return copy(proof = report, preservation = Preservation.MODIFIED, note = PROOF_DIFFERENT, reasons = listOf(PROOF_DIFFERENT) + (reasons - SENT_UNCHANGED))
    }

    /** what a stage does right now; the last reading stays behind when the music pauses. */
    fun liveMeter(id: String) = nodeMeters.firstOrNull { it.id == id && measurements?.playing != false }

    val stages: List<SignalStage> get() = listOf(source, decoder, processing, resampling, outputStage, device, latency)

    /** Only allowlisted technical facts enter this report; no media URLs, account/device IDs or titles. */
    fun toDiagnosticReport(): String = buildString {
        appendLine("Aurora Signal Path · diagnostic v1")
        appendLine("State: ${if (active) "Active" else "Idle"}")
        appendLine("Sample preservation: ${preservation.name.lowercase().replaceFirstChar { it.uppercase() }}")
        reasons.forEach { appendLine("- $it") }
        audioTrackUnderruns?.let { appendLine("Primary player AudioTrack underruns since creation: $it") }
        dropouts?.let { appendLine("Output dropouts since the app started: $it") }
        usbDiagnostics?.let {
            appendLine("USB completed/pending frames: ${it.completedFrames} / ${it.pendingFrames}")
            appendLine("USB packet errors/timeouts: ${it.packetErrors} / ${it.timeouts}")
        }
        proof?.let { p ->
            appendLine("Bit-perfect check: ${p.state.name.lowercase()}" + listOfNotNull(p.reason, p.point).joinToString("") { ", ${it.name.lowercase()}" })
            if (p.comparedFrames > 0) appendLine("Compared frames/samples: ${p.comparedFrames} / ${p.comparedSamples} at ${p.rate} Hz and ${p.bits} bits, ${p.bitsUsed} of them used")
            appendLine("Different samples: ${p.differentSamples}, largest difference ${p.largest} of 2147483648")
            p.first?.let { appendLine("First difference: frame ${it.frame}, channel ${it.channel}, after ${it.after} compared frames, ${it.expected} became ${it.actual}") }
            appendLine("Frames lost/left out/not recorded: ${p.lostFrames} / ${p.leftOutFrames} / ${p.unseenFrames}")
            appendLine("Interruptions seen: ${p.interruptions}")
        }
        stages.forEach {
            appendLine()
            appendLine("${it.title}: ${it.detail}")
            it.format?.let { format -> appendLine("Format: ${format.describe()}") }
            appendLine("Evidence: ${it.evidence}")
        }
        measurements?.let { m ->
            appendLine()
            appendLine("Digital sample levels: independent 100 ms windows, not aligned to audible output")
            fun appendLevels(label: String, level: PcmLevels?) {
                if (level == null) { appendLine("$label: unavailable"); return }
                appendLine("$label: ${level.sampleRate} Hz, ${level.channels} channels, ${level.windowFrames} frames")
                appendLine("Peak L/R (linear full scale): ${level.leftPeak} / ${level.rightPeak}")
                appendLine("RMS L/R (linear full scale): ${level.leftRms} / ${level.rightRms}")
                appendLine("Full-scale / invalid samples since reset: ${level.fullScaleSamples} / ${level.invalidSamples}")
            }
            appendLevels("Before app processing", m.before)
            appendLevels(if (usbDiagnostics != null) "After app processing and USB software gain" else "After app processing, before player/system gain", m.after)
            if (m.overlappingPlayers) appendLine("Primary player only; crossfade sum unmeasured")
        }
        appendLine()
        appendLine("Hardware behavior beyond the reported output boundary is not verified.")
    }.let { report -> correction?.let { report.replace(it, "Headphone correction") } ?: report }
}

private const val SENT_UNCHANGED = "Source samples are sent to the USB DAC unchanged; what the DAC does with them is not verified"
private const val PROOF_DIFFERENT = "The comparison found changed samples"

enum class PlaybackPathKind { IDLE, ANDROID, NATIVE_USB, DECODED_USB, PROCESSED_USB, CAST, MIX }

enum class MonoProcessingLocation { OFF, PROCESSOR, CUSTOM_DSP, BYPASSED }

fun monoProcessingLocation(requested: Boolean, customDspActive: Boolean, monoProcessorActive: Boolean): MonoProcessingLocation = when {
    !requested -> MonoProcessingLocation.OFF
    customDspActive -> MonoProcessingLocation.CUSTOM_DSP
    monoProcessorActive -> MonoProcessingLocation.PROCESSOR
    else -> MonoProcessingLocation.BYPASSED
}

/** Input to the pure decision function: observations and requests remain separate. */
data class SignalPathFacts(
    val kind: PlaybackPathKind = PlaybackPathKind.IDLE,
    val sourceCopy: String = "Unknown playable copy",
    val codec: String = "",
    val sourceFormat: SignalFormat? = null,
    val sourceBitrate: Int? = null,
    val decoderName: String? = null,
    val decodedFormat: SignalFormat? = null,
    val processorPath: String = "Waiting for sink configuration",
    val activeNodes: List<String> = emptyList(),
    val bypassedNodes: List<String> = emptyList(),
    val modifications: List<String> = emptyList(),
    val unknowns: List<String> = emptyList(),
    val androidTrackFormat: SignalFormat? = null,
    val nativeTransportFormat: SignalFormat? = null,
    val nativeClockAccepted: Boolean = false,
    val nativeTailSubmitted: Boolean = false,
    val nativeContainerBits: Int? = null,
    val nativeClockRate: Int? = null,
    val nativePacketErrors: Long = 0,
    val mixerGrant: Boolean = false,
    val mixerGrantMatchesFormat: Boolean = false,
    val mixerRequestDetail: String? = null,
    /** bits of the file that are in the track as they were, whatever carried them there. */
    val carriedBits: Int? = null,
    val requestedDevice: String? = null,
    val confirmedDevice: com.aurora.music.data.routes.OutputDeviceCategory? = null,
    val exclusiveRequested: Boolean = false,
    val restartRequired: Boolean = false,
)

// lossless source samples, written as they were to an exclusive usb stream that holds all of them
private fun reachesUsbUnchanged(f: SignalPathFacts): Boolean {
    val source = f.sourceFormat ?: return false
    val decoded = f.decodedFormat ?: return false
    val transport = f.nativeTransportFormat ?: return false
    val bits = source.bitDepth ?: return false
    return f.kind in setOf(PlaybackPathKind.NATIVE_USB, PlaybackPathKind.DECODED_USB) && f.nativeClockAccepted &&
        PlayContext.losslessCodec(f.codec) == true && listOf(source, decoded, transport).all { it.encoding == "integer PCM" } &&
        source.rateHz != null && source.rateHz == decoded.rateHz && source.rateHz == transport.rateHz &&
        source.channels != null && source.channels == decoded.channels && source.channels == transport.channels &&
        bits <= (decoded.bitDepth ?: 0) && bits <= (transport.bitDepth ?: 0)
}

/** No preference alone, connected device or mixer grant is proof of preserved samples. */
fun buildSignalPath(f: SignalPathFacts): SignalPath {
    if (f.kind == PlaybackPathKind.IDLE) return SignalPath()
    if (f.kind == PlaybackPathKind.CAST) return SignalPath(
        active = true, output = "Cast receiver", note = "Receiver processing and output are unknown",
        reasons = listOf("Cast receiver decoding, volume and downstream output are not observed"),
        source = SignalStage("Source", "Media handed to Cast receiver", "Remote playback session"),
        decoder = SignalStage("Decoder", "Receiver decoder unknown"),
        processing = SignalStage("Processing", "Aurora's local DSP does not travel with direct Cast", "Direct media handoff"),
        outputStage = SignalStage("Output", "Cast receiver; format unknown", "Active Cast session"),
        device = SignalStage("Device", "Cast receiver; hardware route unknown", "Active Cast session"),
    )
    if (f.kind == PlaybackPathKind.MIX) return SignalPath(
        active = true, output = "Android audio · Mix", preservation = Preservation.MODIFIED,
        note = "Mix playback applies per-deck processing and gains",
        reasons = listOf("Mix uses independent decoded decks, per-clip processing and timeline gains"),
        source = SignalStage("Source", "Multiple mix clips; no single source format", "Active Mix player"),
        decoder = SignalStage("Decoder", "Independent Media3 decoders; per-deck formats not instrumented", "Active Mix player"),
        processing = SignalStage("Processing", "Per-deck stereo conversion → clip DSP → global processing → timeline gains",
            "Mix processing schedule; clip DSP, Custom DSP and convolution use binary64 arithmetic/state, with float32 between them. Per-deck activation and timeline gain are not measured here"),
        outputStage = SignalStage("Output", "Android audio; per-deck AudioTrack and hardware formats unknown", "Active Mix player"),
        device = SignalStage("Device", f.confirmedDevice?.let { "${it.label}; downstream hardware format unknown" }
            ?: "Active Android route unknown", if (f.confirmedDevice != null) "Active deck AudioTrack routed-device observations"
            else "Deck routes are not confirmed to agree"),
    )
    val usb = f.kind in setOf(PlaybackPathKind.NATIVE_USB, PlaybackPathKind.DECODED_USB, PlaybackPathKind.PROCESSED_USB)
    val modified = f.modifications.toMutableList()
    val unknown = f.unknowns.toMutableList()
    val input = f.decodedFormat
    val transport = if (usb) f.nativeTransportFormat else f.androidTrackFormat
    if (input?.rateHz != null && transport?.rateHz != null && input.rateHz != transport.rateHz) {
        modified += "Observed input and output transport sample rates differ"
    }
    if (input?.channels != null && transport?.channels != null && input.channels != transport.channels) {
        modified += "Channel count changes before output"
    }
    val carried = f.carriedBits != null && transport?.bitDepth != null && f.carriedBits <= transport.bitDepth
    if (input?.bitDepth != null && transport?.bitDepth != null && input.bitDepth > transport.bitDepth && !carried) {
        modified += "Output transport reduces sample precision"
    }
    if (f.nativeTailSubmitted) unknown += "Native crossfade was submitted; completion is not reported by the driver"
    if (usb) {
        if (!f.nativeClockAccepted) unknown += "USB clock or alternate-setting request was not confirmed"
        if (f.nativePacketErrors > 0) unknown += "${f.nativePacketErrors} USB packets failed since the USB stream started, so some samples did not arrive"
    } else {
        if (f.mixerGrant && !f.mixerGrantMatchesFormat) unknown += "Mixer grant does not match the current AudioTrack format"
        unknown += if (f.mixerGrant && f.mixerGrantMatchesFormat)
            if (f.confirmedDevice != null) "Matching mixer preference accepted; HAL behavior is not observed"
            else "Matching mixer preference accepted; actual route and HAL behavior are not observed"
        else "Android mixer, active hardware format and downstream processing are not observed"
    }
    val preserved = modified.isEmpty() && unknown.isEmpty() && reachesUsbUnchanged(f)
    if (usb) unknown += if (preserved) SENT_UNCHANGED
        else "USB transport conversion and downstream DAC behavior are not independently verified"
    val reasons = (modified + unknown).distinct()
    val verdict = if (modified.isNotEmpty()) Preservation.MODIFIED else if (preserved) Preservation.PRESERVED else Preservation.UNKNOWN
    val processing = buildList {
        add(f.processorPath)
        if (f.activeNodes.isNotEmpty()) add("Active: " + f.activeNodes.joinToString(" → "))
        else add("No active Aurora sample-processing node observed")
        if (f.bypassedNodes.isNotEmpty()) add("Bypassed / unapplied: " + f.bypassedNodes.joinToString(", "))
        if (f.restartRequired) add("Output mode preference changed; stop the playback service or restart the app to rebuild its sink")
    }.joinToString(". ")
    val outputName = if (f.kind == PlaybackPathKind.PROCESSED_USB) "Processed USB transport" else if (usb) "Direct USB transport" else "Android audio"
    return SignalPath(
        active = true, codec = f.codec, sampleRateHz = f.sourceFormat?.rateHz ?: 0,
        bitDepth = f.sourceFormat?.bitDepth ?: 0, channels = f.sourceFormat?.channels ?: 0,
        output = outputName, bitPerfect = preserved, note = reasons.firstOrNull() ?: "Unknown", preservation = verdict, reasons = reasons,
        source = SignalStage("Source", listOfNotNull(f.sourceCopy, f.codec.takeIf { it.isNotBlank() },
            f.sourceBitrate?.let { "$it bit/s" }).joinToString(" · "),
            "Selected playable copy and current decoder metadata; upstream original format and transcoding history may be unknown", f.sourceFormat),
        decoder = SignalStage("Decoder", f.decoderName ?: "Decoder implementation unknown",
            if (f.kind == PlaybackPathKind.NATIVE_USB) "Native FLAC engine metadata" else "Media3 decoder event and sink input configuration", f.decodedFormat),
        processing = SignalStage("Processing", processing, "Current sink configuration and runtime processing state"),
        resampling = SignalStage("Resampling", if (input?.rateHz != null && transport?.rateHz != null)
            "${input.rateHz} Hz input → ${transport.rateHz} Hz transport; downstream conversion unknown"
            else "Input/output rate comparison unavailable; downstream conversion unknown", "Configured transport boundary, not a hardware measurement"),
        outputStage = SignalStage("Output", if (usb) listOfNotNull(f.nativeContainerBits?.let { "$it-bit USB container" },
                f.nativeClockRate?.let { "$it Hz clock readback" }, "Downstream DAC processing unknown").joinToString(" · ")
            else "Android AudioTrack configuration; downstream hardware format unknown" +
                if (f.exclusiveRequested) "; exclusive USB requested but native transport is unavailable" else "",
            if (usb) "Native USB stream started; clock request ${if (f.nativeClockAccepted) "accepted" else "not confirmed"}"
            else f.mixerRequestDetail ?: if (f.mixerGrant) "AudioTrack event; mixer preference accepted (route unverified)"
                else "Media3 AudioTrack initialization event", transport),
        device = SignalStage("Device", if (usb) "USB audio device claimed by the native driver; hardware gain unknown"
            else f.confirmedDevice?.let { "${it.label}; hardware format and downstream processing unknown" }
                ?: ("Active route unknown" + (f.requestedDevice?.let { "; requested $it" } ?: "")),
            if (usb) "Live native USB stream; identifying device details omitted"
            else if (f.confirmedDevice != null) "AudioTrack routed-device observation"
            else "Preferred-device selection is not proof of the routed device"),
    )
}
