package com.aurora.music.playback.engine

import kotlin.math.floor

enum class OutputDitherMode { OFF, TPDF, NOISE_SHAPED }
enum class DitherChoice { AUTOMATIC, OFF, TPDF, NOISE_SHAPED }

interface PcmDither {
    fun prepare(format: AudioStreamFormat, encoding: PcmEncoding) = Unit
    fun quantize(value: Double, scale: Double, channel: Int): Long
    fun reset()
}

// dither whose error is fed back through a 9th order filter, so the noise lands where it is heard least
class NoiseShapedDither(seed: Int = 0x51a72e3b) : PcmDither {
    private val noise = arrayOf(TpdfDither(seed), TpdfDither(seed xor 0x6d2b79f5))
    private val flat = TpdfDither(seed)
    // the last errors of each channel, the newest at its place
    private val errors = Array(2) { DoubleArray(RING) }
    private val places = IntArray(2)
    private var format: AudioStreamFormat? = null
    private var encoding: PcmEncoding? = null
    private var curve: DoubleArray? = null

    override fun prepare(format: AudioStreamFormat, encoding: PcmEncoding) {
        if (this.format != format || this.encoding != encoding) {
            reset()
            this.format = format
            this.encoding = encoding
            curve = if (encoding.integerBits > 0 && format.sampleRate >= MIN_SHAPED_RATE) NoiseCurve.of(format.sampleRate) else null
        }
    }

    override fun quantize(value: Double, scale: Double, channel: Int): Long {
        val curve = curve
        if (curve == null) return flat.quantize(value, scale, channel)
        if (!value.isFinite()) { remember(channel, 0.0); return 0 }
        val source = value.coerceIn(-1.0, 1.0) * scale
        // a sample that clips anyway leaves no error behind, so nothing can wind up
        if (value < -1.0 || source > scale - 1.0) {
            remember(channel, 0.0)
            return floor(source + 0.5).coerceIn(-scale, scale - 1.0).toLong()
        }
        val past = errors[channel]; val place = places[channel]
        var input = source
        for (i in 0 until NoiseCurve.ORDER) input += curve[i] * past[(place + i) and (RING - 1)]
        val rounded = floor(input + noise[channel].nextLsb() + 0.5)
        val limited = rounded.coerceIn(-scale, scale - 1.0)
        remember(channel, if (rounded == limited) rounded - input else 0.0)
        return limited.toLong()
    }

    private fun remember(channel: Int, error: Double) {
        val place = (places[channel] - 1) and (RING - 1)
        errors[channel][place] = error
        places[channel] = place
    }

    override fun reset() {
        errors.forEach { it.fill(0.0) }
        places.fill(0)
        noise.forEach { it.reset() }
        flat.reset()
    }

    companion object {
        const val MIN_SHAPED_RATE = 44_100
        private const val RING = 16
    }
}

class OutputDither(seed: Int = LAST) {
    private val flat = TpdfDither(seed)
    private val shaped = NoiseShapedDither(seed)
    private var selected = OutputDitherMode.OFF

    fun select(mode: OutputDitherMode): PcmDither? {
        if (mode != selected) { reset(); selected = mode }
        return when (mode) {
            OutputDitherMode.OFF -> null
            OutputDitherMode.TPDF -> flat
            OutputDitherMode.NOISE_SHAPED -> shaped
        }
    }

    fun reset() { flat.reset(); shaped.reset() }

    companion object {
        const val LAST = 0x51a72e3b
        /** for sound that is dithered again later, equal noise twice would add up louder. */
        const val EARLIER = 0x2f6b1c97
    }
}
