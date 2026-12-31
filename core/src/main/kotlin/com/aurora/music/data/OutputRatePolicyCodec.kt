package com.aurora.music.data

import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality
import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

object OutputRatePolicyCodec {
    const val PREFERENCE_KEY = "output_rate_policy_v1"
    /** what applies until somebody chooses. */
    val DEFAULT = OutputRatePolicy()
    private val rateFields = setOf("schemaVersion", "mode", "fixedRate", "preserveFamily", "maximumRate")
    val RATES = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)
    // how policies sounded that were stored before dither could be automatic and the resampler could be chosen
    val LEGACY = OutputRatePolicy(dither = DitherChoice.OFF, resampler = ResamplerQuality.STANDARD)

    fun validate(policy: OutputRatePolicy): OutputRatePolicy {
        require(policy.fixedRate in RATES && policy.maximumRate in RATES) { "Choose a supported output rate." }
        return policy
    }
    fun encode(policy: OutputRatePolicy): String = Gson().toJson(linkedMapOf(
        "schemaVersion" to 3, "mode" to validate(policy).mode.name, "fixedRate" to policy.fixedRate,
        "preserveFamily" to policy.preserveFamily, "maximumRate" to policy.maximumRate,
        "dither" to policy.dither.name, "resampler" to policy.resampler.name))

    fun decode(json: String?): Result<OutputRatePolicy> = runCatching {
        if (json == null) return@runCatching DEFAULT
        require(json.length <= 2048) { "Output policy is too large." }
        JsonReader(StringReader(json)).use { reader ->
            reader.isLenient = false
            val values = mutableMapOf<String, Any>()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(key !in values) { "Duplicate output field." }
                values[key] = when (key) {
                    "schemaVersion", "fixedRate", "maximumRate" -> {
                        require(reader.peek() == JsonToken.NUMBER)
                        reader.nextString().toBigDecimal().intValueExact()
                    }
                    "preserveFamily", "tpdfDither", "noiseShaping" -> { require(reader.peek() == JsonToken.BOOLEAN); reader.nextBoolean() }
                    "mode", "dither", "resampler" -> { require(reader.peek() == JsonToken.STRING); reader.nextString() }
                    else -> error("Unsupported output field.")
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            val version = values["schemaVersion"]
            require(values.keys == rateFields + when (version) {
                1 -> setOf("tpdfDither")
                2 -> setOf("tpdfDither", "noiseShaping")
                3 -> setOf("dither", "resampler")
                else -> error("Unsupported output policy version.")
            })
            validate(LEGACY.copy(mode = enumValueOf(values["mode"] as String), fixedRate = values["fixedRate"] as Int,
                preserveFamily = values["preserveFamily"] as Boolean, maximumRate = values["maximumRate"] as Int,
                dither = if (version == 3) enumValueOf(values["dither"] as String) else when {
                    values["tpdfDither"] == false -> DitherChoice.OFF
                    values["noiseShaping"] == true -> DitherChoice.NOISE_SHAPED
                    else -> DitherChoice.TPDF
                },
                resampler = if (version == 3) enumValueOf(values["resampler"] as String) else LEGACY.resampler))
        }
    }
}
