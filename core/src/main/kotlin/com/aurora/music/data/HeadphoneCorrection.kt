package com.aurora.music.data

import com.aurora.music.data.routes.ProcessingRoute
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Filters that even out a pair of headphones or a speaker. [source] says where they come from. */
data class HeadphoneCorrection(val name: String, val eq: ParsedEq, val source: String = "", val curve: EqCurve = EqCurve.COMPATIBLE) {
    /** how the signal path calls it. */
    val title: String get() = "Headphone correction: $name"
}

data class DeviceCorrection(val deviceKey: String, val deviceLabel: String, val correction: HeadphoneCorrection)

/** One correction for each output, apart from the listener's own equalizer. [enabled] off is for comparing. */
data class HeadphoneCorrections(val enabled: Boolean = true, val devices: List<DeviceCorrection> = emptyList()) {
    fun of(route: ProcessingRoute): DeviceCorrection? = devices.firstOrNull { it.deviceKey == route.correctionKey }
        ?: devices.firstOrNull { it.deviceKey == route.legacyKey }

    fun on(route: ProcessingRoute) = PinnedCorrection(of(route)?.correction?.takeIf { enabled }, route.bypassesProcessing)
}

/** What belongs to the output in use. Direct USB and an original file sent to a receiver leave no room for it. */
data class PinnedCorrection(val correction: HeadphoneCorrection? = null, val bypassed: Boolean = false) {
    val playing: HeadphoneCorrection? get() = correction?.takeUnless { bypassed }
}

object HeadphoneCorrectionCodec {
    const val PREFERENCE_KEY = "headphone_corrections_v1"
    const val MAX_FILTERS = ProcessingRackCodec.MAX_PARAMETRIC_BANDS
    private const val MAX_DEVICES = 64
    private const val MAX_TEXT = 120
    private const val MAX_KEY = 300
    private val deviceFields = setOf("key", "label", "name", "source", "preampDb", "bands", "left", "right")

    fun text(value: String): String = value.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(MAX_TEXT).trim()

    fun validate(correction: HeadphoneCorrection): HeadphoneCorrection {
        val name = text(correction.name)
        require(name.isNotEmpty()) { "Name the correction first." }
        val eq = RackEqTextCodec.validate(correction.eq)
        require(eq.preampDb != 0f || eq.filterCount > 0) { "This correction has no filters." }
        return correction.copy(name = name, eq = eq, source = text(correction.source))
    }

    fun encode(value: HeadphoneCorrections): String {
        require(value.devices.size <= MAX_DEVICES) { "Up to $MAX_DEVICES outputs can have a correction." }
        require(value.devices.map { it.deviceKey }.distinct().size == value.devices.size) { "Duplicate output." }
        return JsonObject().apply {
            addProperty("version", 1); addProperty("enabled", value.enabled)
            add("devices", JsonArray().apply { value.devices.forEach { device ->
                require(device.deviceKey.isNotBlank() && device.deviceKey.length <= MAX_KEY) { "Invalid output identity." }
                val correction = validate(device.correction)
                add(JsonObject().apply {
                    addProperty("key", device.deviceKey); addProperty("label", text(device.deviceLabel))
                    addProperty("name", correction.name); addProperty("source", correction.source)
                    addProperty("preampDb", correction.eq.preampDb)
                    if (correction.curve != EqCurve.COMPATIBLE) addProperty("curve", correction.curve.name)
                    add("bands", bands(correction.eq.bands)); add("left", bands(correction.eq.left)); add("right", bands(correction.eq.right))
                })
            } })
        }.toString()
    }

    fun decode(json: String?): Result<HeadphoneCorrections> = runCatching {
        if (json == null) return@runCatching HeadphoneCorrections()
        val root = ProcessingRackCodec.strictJson(json)
        require(root.isJsonObject && root.asJsonObject.keySet() == setOf("version", "enabled", "devices")) { "Invalid headphone corrections." }
        val o = root.asJsonObject
        require(o["version"].isJsonPrimitive && o["version"].asJsonPrimitive.isNumber && o["version"].asDouble == 1.0) { "Unsupported headphone correction version." }
        require(o["enabled"].isJsonPrimitive && o["enabled"].asJsonPrimitive.isBoolean && o["devices"].isJsonArray) { "Invalid headphone corrections." }
        val devices = o["devices"].asJsonArray.map { element ->
            require(element.isJsonObject && element.asJsonObject.keySet() - "curve" == deviceFields) { "Invalid headphone correction." }
            val device = element.asJsonObject
            fun string(key: String): String { val v = device[key]; require(v.isJsonPrimitive && v.asJsonPrimitive.isString) { "Invalid correction $key." }; return v.asString }
            fun filters(key: String): List<ParamBand> { require(device[key].isJsonArray) { "Invalid correction $key." }
                return device[key].asJsonArray.map { row ->
                    require(row.isJsonPrimitive && row.asJsonPrimitive.isString) { "Invalid correction filter." }
                    requireNotNull(ParamBandCodec.decodePreference(row.asString).singleOrNull()) { "Invalid correction filter." }
                } }
            require(device["preampDb"].isJsonPrimitive && device["preampDb"].asJsonPrimitive.isNumber) { "Invalid correction preamp." }
            val key = string("key")
            require(key.isNotBlank() && key.length <= MAX_KEY) { "Invalid output identity." }
            DeviceCorrection(key, text(string("label")), validate(HeadphoneCorrection(string("name"),
                ParsedEq(device["preampDb"].asFloat, filters("bands"), filters("left"), filters("right")), string("source"),
                if (device.has("curve")) EqCurve.valueOf(string("curve")) else EqCurve.COMPATIBLE)))
        }
        require(devices.size <= MAX_DEVICES && devices.map { it.deviceKey }.distinct().size == devices.size) { "Invalid headphone corrections." }
        HeadphoneCorrections(o["enabled"].asBoolean, devices)
    }

    private fun bands(bands: List<ParamBand>) = JsonArray().apply { bands.forEach { add(ParamBandCodec.encodePreference(listOf(it))) } }
}
