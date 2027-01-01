package com.aurora.music.data

import com.aurora.music.playback.network.SharedAudio

/** what is known about a song that plays on another device. */
data class NetworkPathFacts(
    val kind: String,
    val name: String,
    val active: Boolean,
    // null until the first song is ready
    val audio: SharedAudio? = null,
    // samples other than those of the source, by processing, rate, depth or channels
    val changed: Boolean = false,
    val processing: String = "",
    val sourceRate: Int = 0,
    val takesNext: Boolean = false,
    val error: String? = null,
    val correction: String? = null,
)

private val FILE_NAMES = mapOf("audio/wav" to "WAV", "audio/flac" to "FLAC", "audio/mpeg" to "MP3", "audio/mp4" to "MP4",
    "audio/aac" to "AAC", "audio/ogg" to "Ogg", "audio/webm" to "WebM", "audio/L16" to "LPCM", "audio/L24" to "LPCM")

/** tells what left this device. What the receiver makes of it can't be seen from here. */
fun networkSignalPath(f: NetworkPathFacts): SignalPath {
    val audio = f.audio
    // another aurora gets the songs' own files, apart from parts of an album file and types an older one can't play
    val own = f.kind == "Aurora"
    val original = audio?.original ?: own
    val file = audio?.let { FILE_NAMES[it.mimeType] ?: it.mimeType.substringAfter('/') }.orEmpty()
    val format = audio?.takeIf { it.sampleRate > 0 || it.bits > 0 }?.let {
        SignalFormat(it.sampleRate.takeIf { rate -> rate > 0 }, it.bits.takeIf { bits -> bits > 0 }, it.channels.takeIf { count -> count > 0 },
            if (original) file else "PCM")
    }
    val resampled = audio != null && !original && f.sourceRate > 0 && f.sourceRate != audio.sampleRate
    val sent = when {
        own && original -> "The original audio file is sent, and the receiver applies its own settings."
        audio == null -> "The song is still being prepared."
        original -> "The original $file file is sent without any change."
        f.changed -> "Sent as ${audio.sampleRate} Hz, ${audio.bits}-bit stereo $file made on this device."
        else -> "Sent as ${audio.sampleRate} Hz, ${audio.bits}-bit stereo $file with the samples of the source unchanged."
    }
    return SignalPath(active = f.active, correction = f.correction, output = "${f.kind} · ${f.name}",
        preservation = if (f.changed && !original) Preservation.MODIFIED else Preservation.UNKNOWN,
        note = f.error ?: if (own) "Receiver owns DSP and audio output." else sent,
        reasons = listOf(sent, "Receiver decoding, volume and hardware output are not measured by the sender."),
        source = SignalStage("Source", if (original) "Private copy of the original audio file" else "Private source decoded on this device"),
        decoder = SignalStage("Decoder", if (original) "${f.kind} receiver; decoder is remote" else "Local PCM reader or FFmpeg decoder"),
        processing = SignalStage("Processing", f.processing, "Track preparation snapshot; later edits apply to the next prepared track"),
        resampling = SignalStage("Resampling", when {
            original -> "Bypassed on sender"
            audio == null -> "Unknown"
            resampled -> "Bandlimited conversion from ${f.sourceRate} Hz to ${audio.sampleRate} Hz"
            else -> "Not needed; the song's own rate is sent"
        }),
        outputStage = SignalStage("Output", when {
            own && original -> "Original audio file; receiver output unmeasured"
            audio == null -> "Unknown"
            original -> "Original $file file; receiver output unmeasured"
            else -> "$file · ${audio.sampleRate} Hz · ${audio.bits}-bit · stereo"
        }, "Scoped HTTP media stream", format),
        device = SignalStage("Device", f.name, "Remote transport status"),
        latency = SignalStage("Latency", if (f.takesNext) "Full-track preparation plus receiver buffering; the receiver is told the next song ahead of time and joins them by itself"
            else "Full-track preparation plus receiver buffering; songs are sent one at a time, so a gap between them is likely"))
}
