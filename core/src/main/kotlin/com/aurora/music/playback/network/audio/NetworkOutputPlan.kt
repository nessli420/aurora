package com.aurora.music.playback.network.audio

import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.network.PcmForm

/** how decoded samples become the ones of [form]. [sourceBits] is 0 for float, [processed] when anything touches them. */
class NetworkOutputPlan(
    private val sourceRate: Int, sourceBits: Int, sourceChannels: Int, processed: Boolean,
    private val form: PcmForm, private val policy: OutputRatePolicy,
) {
    private val resampled = sourceRate != form.sampleRate
    // samples that fit as they are go out as they are
    private val rounded = processed || resampled || sourceBits == 0 || sourceBits > form.bits
    val dither: OutputDitherMode = if (rounded) policy.ditherMode(form.encoding) else OutputDitherMode.OFF
    val changed: Boolean = rounded || sourceChannels != 2
    val summary: String = (if (resampled) " → $sourceRate to ${form.sampleRate} Hz (${policy.resampler.label})" else "") +
        if (rounded) policy.ditherLabel(form.encoding, form.sampleRate)?.let { " → $it" }.orEmpty() else ""

    companion object {
        /** the depth worth sending: 16 bits hold a file of 16 bits, but not what processing or a decoder makes. */
        fun bits(sourceBits: Int, processed: Boolean): Int = if (processed || sourceBits !in 1..16) 24 else 16
    }
}
