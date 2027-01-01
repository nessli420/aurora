package com.aurora.music.desktop.audio.decode

import com.aurora.music.playback.engine.StereoDownmix
import java.io.EOFException
import java.io.File
import java.io.IOException

enum class SampleKind { INTEGER, FLOAT, LOSSY }

data class SourceSampleFormat(val kind: SampleKind, val bits: Int) {
    val lossless: Boolean get() = kind != SampleKind.LOSSY
}

data class StreamInfo(
    val codec: String,
    val container: String,
    val sampleRate: Int,
    val channels: Int,
    val sampleFormat: SourceSampleFormat,
    val bitrate: Long,
    val durationMs: Long,
    val seekable: Boolean,
    // worked out from the file's size and the bit rate it starts with
    val durationGuessed: Boolean = false,
    // the rate it decodes at when that is more than the chain takes, else 0
    val decimatedFrom: Int = 0,
    // the rate of a dsd file's bits where aurora reads them itself, else 0
    val dsdRate: Int = 0,
    // its frames are bits for a dac and no samples
    val dop: Boolean = false,
    // the places of its channels, 0 where the file doesn't name them and -1 where they are none of ffmpeg's own
    val speakers: Long = 0,
) {
    /** how more than two channels become stereo, null where that is left to ffmpeg. */
    val downmix: StereoDownmix? get() = foldOf(channels, speakers)
    // dsd counts in bytes here
    val fileRate: Int get() = if (dsdRate > 0) dsdRate / 8 else if (decimatedFrom > 0) decimatedFrom else sampleRate
    val dsd: Boolean get() = codec.startsWith("dsd_") || codec == "dst"
}

internal fun foldOf(channels: Int, speakers: Long): StereoDownmix? = when {
    channels <= 2 || speakers < 0 -> null
    speakers == 0L -> StereoDownmix(channels)
    else -> StereoDownmix.ofMask(speakers)
}

data class AudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val track: Int? = null,
    val disc: Int? = null,
    val date: String? = null,
    val genre: String? = null,
    val trackGainDb: Float? = null,
    val albumGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null,
    val r128TrackGainDb: Float? = null,
    val r128AlbumGainDb: Float? = null,
    val all: Map<String, String> = emptyMap(),
)

data class HttpOptions(
    val headers: Map<String, String> = emptyMap(),
    val userAgent: String? = null,
    val timeoutMs: Int = 15_000,
    val reconnect: Boolean = true,
    // whoever waits for a lost connection itself wants to know soon, ffmpeg alone would go on trying for half a minute
    val patient: Boolean = true,
    // youtube throttles one long download of a file but serves ranged requests at full speed; never for live streams
    val rangedRequests: Boolean = false,
    // a station has no length and no place to go back to, so a dropped connection just starts a new one
    val live: Boolean = false,
    // whom https servers are checked against, as a pem file; null for whom the app trusts
    val certificates: File? = null,
) {
    init {
        require(timeoutMs > 0)
        require((headers.keys + headers.values + listOfNotNull(userAgent)).none { '\r' in it || '\n' in it }) {
            "Headers cannot contain line breaks"
        }
    }
}

class ProbeResult(val info: StreamInfo, val tags: AudioTags, val cover: ByteArray?)

open class DecoderException(message: String, val code: Int = 0, cause: Throwable? = null) : IOException(message, cause)

class DecoderInterruptedException : DecoderException("Decoding was interrupted")

/** A stream that ended well before its length, because the connection or the links to its segments were gone. */
class StreamCutException(message: String) : DecoderException(message, cause = EOFException())
