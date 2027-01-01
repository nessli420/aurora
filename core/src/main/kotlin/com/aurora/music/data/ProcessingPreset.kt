package com.aurora.music.data

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID
import com.aurora.music.data.ir.ImpulseLibraryCodec
import com.aurora.music.data.ir.ImpulseLibraryEntry
import com.aurora.music.playback.engine.OutputRatePolicy

/** Playback choices captured together with audio settings and the ordered processing graph. */
data class ProcessingPlaybackPrefs(
    val skipSilence: Boolean = false,
    val crossfadeSec: Int = 0,
    val crossfadeCurve: String = "SMOOTH",
    val crossfadeHeadroom: Boolean = true,
    val gapless: Boolean = true,
    val defaultSpeed: Float = 1f,
    val monoAudio: Boolean = false,
    val preferHighRes: Boolean = true,
    val bitPerfectUsb: Boolean = false,
    val independentOutput: Boolean = false,
    val outputRatePolicy: OutputRatePolicy = OutputRatePolicyCodec.DEFAULT,
    val usbOutputMode: UsbOutputMode = UsbOutputMode.DIRECT,
    val usbFallbackPolicy: UsbFallbackPolicy = UsbFallbackPolicy.PAUSE,
) {
    companion object {
        fun from(p: PlaybackPrefs) = ProcessingPlaybackPrefs(p.skipSilence, p.crossfadeSec,
            p.crossfadeCurve, p.crossfadeHeadroom, p.gapless, p.defaultSpeed, p.monoAudio,
            p.preferHighRes, p.bitPerfectUsb, p.independentOutput, p.outputRatePolicy, p.usbOutputMode, p.usbFallbackPolicy)
    }
}

data class ProcessingSnapshot(
    val audio: AudioPrefs,
    val playback: ProcessingPlaybackPrefs,
    val activeEqProfile: String = "",
    val rack: ProcessingRack = ProcessingRack.legacy(audio, playback.monoAudio),
)

data class ProcessingSettings(val audio: AudioPrefs, val playback: PlaybackPrefs,
    val rack: ProcessingRack = ProcessingRack.legacy(audio, playback.monoAudio))

data class ProcessingPreset(
    val id: String,
    val name: String,
    val schemaVersion: Int = ProcessingPresetCodec.SCHEMA_VERSION,
    val createdAtMs: Long,
    val audio: AudioPrefs,
    val playback: ProcessingPlaybackPrefs,
    val activeEqProfile: String = "",
    val irSha256: String = "",
    val rack: ProcessingRack = ProcessingRack.legacy(audio, playback.monoAudio),
    val rackImpulseAssets: List<ImpulseLibraryEntry> = emptyList(),
)

data class ProcessingPresetLibrary(val presets: List<ProcessingPreset> = emptyList(), val error: String? = null)
data class ProcessingPresetApplyResult(val presetName: String, val restartRequired: Boolean)

/** what the preset sets, a rack that is on always plays. */
val ProcessingPreset.appliedAudio: AudioPrefs get() = if (rack.enabled) audio.copy(dspMode = DspMode.CUSTOM) else audio

fun ProcessingPreset.requiresImpulseResponse(): Boolean =
    if (rack.enabled) rack.nodes.any { it.kind == RackNodeKind.CONVOLUTION && !it.bypass && it.wet > 0 && it.impulseId == null }
    else audio.dspConvEnabled

// Only this nullable envelope is deserialized from storage. Nested objects are type-checked in full
// before Gson may construct their non-null Kotlin domain classes; missing values never become zeroes.
private data class ProcessingPresetDto(
    val id: String? = null,
    val name: String? = null,
    val schemaVersion: Int? = null,
    val createdAtMs: Long? = null,
    val audio: JsonObject? = null,
    val playback: JsonObject? = null,
    val activeEqProfile: String? = null,
    val irSha256: String? = null,
    val rack: JsonObject? = null,
)

object ProcessingPresetCodec {
    const val SCHEMA_VERSION = 7
    const val MAX_PRESETS = 100
    private const val MAX_JSON_CHARS = 2_000_000
    private val gson = Gson()
    private val audioShape = gson.toJsonTree(AudioPrefs()).asJsonObject
    private val playbackShape = gson.toJsonTree(ProcessingPlaybackPrefs()).asJsonObject

    fun name(value: String): String = value.trim().also {
        require(it.isNotBlank() && it.length <= 80 && it.none(Char::isISOControl)) {
            "Use a preset name between 1 and 80 characters."
        }
    }

    fun decode(json: String?): ProcessingPresetLibrary {
        if (json.isNullOrBlank()) return ProcessingPresetLibrary()
        return try {
            require(json.length <= MAX_JSON_CHARS) { "Saved presets exceed the supported size." }
            val root = ProcessingRackCodec.strictJson(json)
            require(root.isJsonArray) { "Saved presets are not a list." }
            require(root.asJsonArray.size() <= MAX_PRESETS) { "Too many saved presets." }
            val presets = root.asJsonArray.map { read(it) }
            require(presets.map { it.id }.distinct().size == presets.size) { "Duplicate preset identifiers." }
            ProcessingPresetLibrary(presets)
        } catch (e: Exception) {
            ProcessingPresetLibrary(error = "Saved presets could not be read: ${e.message ?: "invalid data"}")
        }
    }

    fun encode(presets: List<ProcessingPreset>): String {
        require(presets.size <= MAX_PRESETS) { "You can save up to $MAX_PRESETS presets." }
        val json = com.google.gson.JsonArray().apply { presets.forEach { preset ->
            val objectValue = gson.toJsonTree(preset.copy(schemaVersion = SCHEMA_VERSION)).asJsonObject
            objectValue.add("rackImpulseAssets", JsonParser.parseString(ImpulseLibraryCodec.encodeLibrary(preset.rackImpulseAssets))
                .asJsonObject.get("entries"))
            add(objectValue)
        } }.toString()
        val decoded = decode(json)
        require(decoded.error == null) { decoded.error.orEmpty() }
        return json
    }

    private fun read(element: JsonElement): ProcessingPreset {
        require(element.isJsonObject) { "A saved preset is not an object." }
        val o = element.asJsonObject
        val version = number(o, "schemaVersion")
        require(version in setOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, SCHEMA_VERSION.toDouble())) { "Unsupported preset schema version." }
        val keys = setOf("id", "name", "schemaVersion", "createdAtMs", "audio", "playback", "activeEqProfile", "irSha256")
        require(o.keySet() == when { version == 1.0 -> keys; version >= 4.0 -> keys + setOf("rack", "rackImpulseAssets"); else -> keys + "rack" }) { "Preset fields are incomplete or unsupported." }
        string(o, "id"); string(o, "name"); number(o, "createdAtMs")
        string(o, "activeEqProfile"); string(o, "irSha256")
        val dto = gson.fromJson(o, ProcessingPresetDto::class.java)
        val id = requireNotNull(dto.id)
        require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "Invalid preset identifier." }
        val title = name(requireNotNull(dto.name))
        val created = requireNotNull(dto.createdAtMs)
        require(created >= 0 && number(o, "createdAtMs") == created.toDouble()) { "Invalid preset creation time." }
        val audio = requireNotNull(dto.audio) { "Missing audio settings." }
        val playback = requireNotNull(dto.playback) { "Missing playback settings." }
        if (version < 4.0) {
            require(!playback.has("outputRatePolicy")) { "Output policy requires preset version 4." }
            playback.add("outputRatePolicy", gson.toJsonTree(OutputRatePolicyCodec.LEGACY))
        }
        if (version < 5.0) {
            require(!playback.has("usbOutputMode") && !playback.has("usbFallbackPolicy")) { "USB policy requires preset version 5." }
            playback.addProperty("usbOutputMode", UsbOutputMode.DIRECT.name)
            playback.addProperty("usbFallbackPolicy", UsbFallbackPolicy.PAUSE.name)
        }
        if (version in 4.0..6.0) {
            // dither was two switches, and the resampler had no choice
            val old = playback.getAsJsonObject("outputRatePolicy").deepCopy().apply { addProperty("schemaVersion", 2) }
            if (version < 6.0 && !old.has("noiseShaping")) old.addProperty("noiseShaping", false)
            playback.add("outputRatePolicy", gson.toJsonTree(OutputRatePolicyCodec.decode(old.toString()).getOrThrow()))
        }
        validateShape(playback, playbackShape)
        val hasCurve = version >= 7.0 || audio.has("dspEqCurve"); val hasModel = version >= 7.0 || audio.has("dspCrossfeedModel")
        val stored = readAudio(audio, hasCurve = version >= 7.0)
        // the same choices as for preferences without them, or a preset in use would look changed
        val a = stored.copy(dspEqCurve = if (hasCurve) stored.dspEqCurve else curveFromBefore(stored.dspParametric.isEmpty() && stored.dspGraphicBands.all { it == 0f }),
            dspCrossfeedModel = if (hasModel) stored.dspCrossfeedModel else crossfeedFromBefore(stored.dspCrossfeed))
        val outputJson = playback.getAsJsonObject("outputRatePolicy").deepCopy().apply { addProperty("schemaVersion", 3) }
        val outputPolicy = OutputRatePolicyCodec.decode(outputJson.toString()).getOrThrow()
        val mode = UsbOutputPolicy.decodeMode(string(playback, "usbOutputMode")).getOrThrow()
        val fallback = UsbOutputPolicy.decodeFallback(string(playback, "usbFallbackPolicy")).getOrThrow()
        val p = gson.fromJson(playback, ProcessingPlaybackPrefs::class.java).copy(
            outputRatePolicy = outputPolicy, usbOutputMode = mode, usbFallbackPolicy = fallback)
        validatePlayback(p)
        val rack = if (version == 1.0) ProcessingRack.legacy(stored, p.monoAudio)
            else ProcessingRackCodec.read(requireNotNull(dto.rack) { "Missing processing rack." })
        val hash = requireNotNull(dto.irSha256)
        require(hash.isEmpty() || hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid impulse response checksum." }
        require(dto.activeEqProfile.orEmpty().length <= 500) { "Profile label is too long." }
        val assets = if (version < 4.0) emptyList() else ImpulseLibraryCodec.decodeLibrary(
            "{\"schemaVersion\":2,\"entries\":${o["rackImpulseAssets"]}}").getOrThrow()
        require(assets.map { it.id }.toSet() == rack.nodes.mapNotNull { it.impulseId }.toSet()) { "Preset impulse assets are incomplete or unreferenced." }
        return ProcessingPreset(id, title, SCHEMA_VERSION, created, a, p,
            dto.activeEqProfile.orEmpty(), hash, rack, assets)
    }

    private fun validateShape(actual: JsonObject, expected: JsonObject) {
        require(actual.keySet() == expected.keySet()) { "Preset settings are incomplete or unsupported." }
        expected.entrySet().forEach { (key, template) ->
            val v = actual.get(key)
            when {
                template.isJsonObject -> {
                    require(v.isJsonObject) { "Invalid $key settings." }
                    validateShape(v.asJsonObject, template.asJsonObject)
                }
                template.isJsonArray -> {
                    require(v.isJsonArray && v.asJsonArray.size() <= 128) { "Invalid $key bands." }
                    v.asJsonArray.forEach { band ->
                        if (key == "dspParametric") {
                            require(band.isJsonObject) { "Invalid parametric band." }
                            ParamBandCodec.read(band.asJsonObject)
                        } else {
                            require(band.isJsonPrimitive && band.asJsonPrimitive.isNumber && band.asDouble.isFinite()) { "Invalid $key gain." }
                            if (key == "eqBands") require(band.asDouble == band.asInt.toDouble()) { "Invalid system EQ gain." }
                        }
                    }
                }
                template.asJsonPrimitive.isBoolean -> require(v.isJsonPrimitive && v.asJsonPrimitive.isBoolean) { "Invalid $key switch." }
                template.asJsonPrimitive.isString -> string(actual, key)
                else -> {
                    val n = number(actual, key)
                    if (!template.toString().contains('.')) require(n == v.asInt.toDouble()) { "Invalid $key value." }
                }
            }
        }
    }

    private fun string(o: JsonObject, key: String): String {
        val v = o.get(key)
        require(v != null && v.isJsonPrimitive && v.asJsonPrimitive.isString) { "Missing or invalid $key." }
        return v.asString.also { require(it.length <= 4096) { "$key is too long." } }
    }

    private fun number(o: JsonObject, key: String): Double {
        val v = o.get(key)
        require(v != null && v.isJsonPrimitive && v.asJsonPrimitive.isNumber) { "Missing or invalid $key." }
        return v.asDouble.also { require(it.isFinite()) { "Invalid $key number." } }
    }

    // settings from before the choices were made with the older curve and crossfeed
    internal fun readAudio(audio: JsonObject, hasCurve: Boolean): AudioPrefs {
        if (!hasCurve && !audio.has("dspEqCurve")) audio.addProperty("dspEqCurve", EqCurve.COMPATIBLE.name)
        if (!hasCurve && !audio.has("dspCrossfeedModel")) audio.addProperty("dspCrossfeedModel", CrossfeedModel.CLASSIC.name)
        validateShape(audio, audioShape)
        require(EqCurve.entries.any { it.name == audio.get("dspEqCurve").asString }) { "Unsupported equalizer curve." }
        require(CrossfeedModel.entries.any { it.name == audio.get("dspCrossfeedModel").asString }) { "Unsupported crossfeed model." }
        return validateAudio(gson.fromJson(audio, AudioPrefs::class.java).copy(
            dspParametric = audio.getAsJsonArray("dspParametric").map { ParamBandCodec.read(it.asJsonObject) }))
    }

    fun validateAudio(a: AudioPrefs): AudioPrefs {
        fun range(v: Float, low: Float, high: Float) = v.isFinite() && v in low..high
        require(a.eqBands.size <= 128 && a.dspGraphicBands.size <= 128 && a.dspParametric.size <= 128) { "Too many equalizer bands." }
        require(a.dspConvIrPath.length <= 4096 && a.dspConvIrName.length <= 4096) { "Impulse response label or path is too long." }
        require(a.dspMode in 0..2 && a.replayGain in 0..2 && a.dspGraphicLayout in 0..com.aurora.music.playback.DspCoeffBuilder.CUSTOM_LAYOUT) { "Unsupported processing mode." }
        require(a.eqPreset >= -1 && a.eqBands.all { it in -2400..2400 } && a.bassBoost in 0..1000 &&
            a.virtualizer in 0..1000 && a.loudnessGain in 0..3000) { "Invalid system effect value." }
        require(a.dspGraphicBands.all { range(it, -24f, 24f) }) { "Invalid equalizer band." }
        require(range(a.dspPreampDb, -60f, 24f) && range(a.dspBalance, -1f, 1f) &&
            range(a.dspWidth, 0f, 2f) && range(a.dspCrossfeed, 0f, 1f) && range(a.dspSaturation, 0f, 1f)) { "Invalid processing gain." }
        require(range(a.dspLimiterCeilingDb, -60f, 0f) && range(a.dspCompThreshDb, -100f, 0f) &&
            range(a.dspCompRatio, 1f, 100f) && range(a.dspConvMakeupDb, -60f, 24f)) { "Invalid dynamics value." }
        require(range(a.dspDelayLeftMs, 0f, 100f) && range(a.dspDelayRightMs, 0f, 100f) &&
            range(a.dspTrimLeftDb, -60f, 24f) && range(a.dspTrimRightDb, -60f, 24f)) { "Invalid channel adjustment." }
        return a.copy(dspParametric = a.dspParametric.map(ParamBandCodec::validate))
    }

    fun validatePlayback(p: ProcessingPlaybackPrefs): ProcessingPlaybackPrefs {
        fun range(v: Float, low: Float, high: Float) = v.isFinite() && v in low..high
        require(p.crossfadeSec in 0..30 && p.crossfadeCurve in setOf("LINEAR", "SMOOTH", "POWER") &&
            range(p.defaultSpeed, 0.25f, 4f)) { "Invalid playback processing value." }
        OutputRatePolicyCodec.validate(p.outputRatePolicy)
        return p
    }
}
