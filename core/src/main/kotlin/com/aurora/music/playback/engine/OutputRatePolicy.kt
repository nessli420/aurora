package com.aurora.music.playback.engine

enum class OutputRateMode { FOLLOW_SOURCE, FIXED, COMPATIBLE_MAXIMUM }

data class OutputRatePolicy(
    val mode: OutputRateMode = OutputRateMode.FOLLOW_SOURCE,
    val fixedRate: Int = 48_000,
    val preserveFamily: Boolean = true,
    val maximumRate: Int = 192_000,
    val dither: DitherChoice = DitherChoice.AUTOMATIC,
    val resampler: ResamplerQuality = ResamplerQuality.HIGH,
) {
    /** what changed samples get on their way into [encoding]. Automatic only covers up the steps of 16 bits. */
    fun ditherMode(encoding: PcmEncoding): OutputDitherMode = if (encoding.integerBits == 0) OutputDitherMode.OFF else when (dither) {
        DitherChoice.AUTOMATIC -> if (encoding.integerBits <= 16) OutputDitherMode.TPDF else OutputDitherMode.OFF
        DitherChoice.OFF -> OutputDitherMode.OFF
        DitherChoice.TPDF -> OutputDitherMode.TPDF
        DitherChoice.NOISE_SHAPED -> OutputDitherMode.NOISE_SHAPED
    }

    fun ditherLabel(encoding: PcmEncoding, sampleRate: Int): String? = when (ditherMode(encoding)) {
        OutputDitherMode.OFF -> null
        OutputDitherMode.TPDF -> "TPDF dither"
        OutputDitherMode.NOISE_SHAPED -> when {
            sampleRate < NoiseShapedDither.MIN_SHAPED_RATE -> "TPDF dither"
            sampleRate < NoiseCurve.ULTRASONIC_RATE -> "9th-order noise-shaped dither (hearing-weighted)"
            else -> "9th-order noise-shaped dither (noise moved above 20 kHz)"
        }
    }
}

data class OutputRateDecision(val sampleRate: Int, val fallbackReason: String? = null)

object OutputRateNegotiator {
    fun choose(sourceRate: Int, policy: OutputRatePolicy, supportedRates: IntArray): OutputRateDecision {
        require(sourceRate in 8_000..768_000)
        val supported = supportedRates.filter { it in 8_000..384_000 }.distinct().sorted()
        if (policy.mode == OutputRateMode.FOLLOW_SOURCE) return OutputRateDecision(sourceRate)
        if (supported.isEmpty()) return OutputRateDecision(sourceRate, "Output rates are unknown; following source.")
        val requested = when (policy.mode) {
            OutputRateMode.FIXED -> policy.fixedRate
            OutputRateMode.COMPATIBLE_MAXIMUM -> {
                val family = if (sourceRate % 11_025 == 0) 44_100 else 48_000
                supported.filter { it <= policy.maximumRate && (!policy.preserveFamily || it % family == 0) }.maxOrNull()
                    ?: return OutputRateDecision(sourceRate, "No supported rate in the source family; following source.")
            }
            else -> sourceRate
        }
        return if (requested in supported) OutputRateDecision(requested)
        else OutputRateDecision(sourceRate, "$requested Hz is unavailable; following source.")
    }
}
