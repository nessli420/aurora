package com.aurora.music.playback

import androidx.media3.common.C

data class MixerFormat(val sampleRate: Int, val encoding: Int, val channelMask: Int)

/** The [format] the samples of a file can go out in untouched, or the [reason] there is none. */
data class MixerChoice(val format: MixerFormat?, val reason: String? = null)

object BitPerfectMixerChoice {
    private const val MONO = 0x4
    private const val STEREO = 0xc

    /** What holds every sample of the file: its own encoding, or else the next wider integer. A file without a depth gets the widest. */
    fun forFile(supported: List<MixerFormat>, rate: Int, channels: Int, fileEncoding: Int): MixerChoice {
        if (supported.isEmpty()) return MixerChoice(null, "This output offers no bit-perfect mixer")
        val mask = when (channels) { 1 -> MONO; 2 -> STEREO; else -> 0 }
        val sameRate = supported.filter { it.sampleRate == rate }
        if (sameRate.isEmpty()) return MixerChoice(null, "This output has no bit-perfect mixer for $rate Hz")
        val fitting = sameRate.filter { it.channelMask == mask && integerBits(it.encoding) > 0 }.sortedBy { integerBits(it.encoding) }
        if (fitting.isEmpty()) return MixerChoice(null, "This output has no bit-perfect mixer for integer audio with $channels channel(s)")
        val bits = integerBits(fileEncoding)
        val chosen = if (bits == 0) fitting.last() else fitting.firstOrNull { integerBits(it.encoding) >= bits }
        return if (chosen != null) MixerChoice(chosen) else MixerChoice(null, "This output has no bit-perfect mixer for $bits-bit samples")
    }

    /** For exclusive USB that plays through Android instead: the track's own format, or the most precise one at its rate. */
    fun nearest(supported: List<MixerFormat>, track: MixerFormat): MixerFormat? = supported.firstOrNull { it == track }
        ?: supported.filter { it.sampleRate == track.sampleRate && it.channelMask == track.channelMask }.maxByOrNull { precision(it.encoding) }

    /** Zero for anything that is no little-endian integer PCM from 16 bits on. */
    fun integerBits(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_32BIT -> 32
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_16BIT -> 16
        else -> 0
    }

    private fun precision(encoding: Int): Int = if (encoding == C.ENCODING_PCM_FLOAT) 64 else integerBits(encoding)
}
