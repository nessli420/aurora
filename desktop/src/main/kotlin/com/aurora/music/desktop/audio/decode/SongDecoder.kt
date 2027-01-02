package com.aurora.music.desktop.audio.decode

import com.aurora.music.data.CueClip
import com.aurora.music.data.SacdLink
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A song as frames of two channels, whatever reads it. */
interface SongDecoder : AutoCloseable {
    val info: StreamInfo
    val tags: AudioTags
    val decoderName: String
    /** it gives 32-bit floats, which hold 24 bits of a sample. */
    val floats: Boolean get() = false
    /** What a live stream says it is playing, read as it plays. */
    val streamTitle: String? get() = null
    val overHttp: Boolean
    val positionFrames: Long
    val positionMs: Long get() = positionFrames * 1000 / info.sampleRate
    /** The song is a part of an album file that does not begin with it. */
    val cutFromAlbum: Boolean
    /** How many frames went into [target], or -1 at the end. */
    fun read(target: DoubleArray, maxFrames: Int = target.size / 2): Int
    fun seek(positionMs: Long) = seekToFrame(positionMs.coerceAtLeast(0) * info.sampleRate / 1000)
    fun seekToFrame(frame: Long)
}

/** With [raw], asked for the rate of its bits, dsd comes as it is: 16 bits of each channel to a frame, as whole numbers. */
fun openSong(source: String, http: HttpOptions = HttpOptions(), interrupt: AtomicBoolean = AtomicBoolean(), raw: (Int) -> Boolean = { false }): SongDecoder {
    val disc = SacdLink.of(source)
    if (disc != null || !isHttp(source) && source.endsWith(".iso", ignoreCase = true)) {
        val image = disc?.source ?: source
        if (isHttp(image)) throw DecoderException("Disc images only play from this computer")
        return dsdDecoder(SacdSource(File(if (image.startsWith("file:", ignoreCase = true)) localPath(image) else image), disc?.track), raw, interrupt)
    }
    FfmpegRuntime.init()
    val clip = CueClip.of(source)
    val input = FfmpegInput(clip?.source ?: source, http, interrupt)
    return if (DsdPackets.fit(input)) dsdDecoder(DsdPackets(input, clip), raw, interrupt) else FfmpegDecoder.open(input, clip, interrupt)
}

private fun dsdDecoder(source: DsdSource, raw: (Int) -> Boolean, interrupt: AtomicBoolean): DsdDecoder = try {
    DsdDecoder(source, raw(source.bitRate), interrupt)
} catch (e: Throwable) {
    source.close()
    throw e
}
