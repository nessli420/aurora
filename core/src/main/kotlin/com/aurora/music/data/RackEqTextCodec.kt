package com.aurora.music.data

import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.playback.engine.RackHeadroomAnalyzer
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** Reads the filter files of Equalizer APO, AutoEQ, REW and Poweramp and says which lines it could not use. */
object RackEqTextCodec {
    const val MAX_TEXT_BYTES = 256 * 1024
    const val MAX_LINES = 2048
    const val MAX_LINE_CHARS = 32 * 1024
    private const val MAX_NUMBER_CHARS = 64
    private const val MAX_SKIPPED_CHARS = 160
    private const val FORMAT = "aurora.parametric.v1"
    // the shelf slope Equalizer APO takes when a line gives none
    private const val DEFAULT_SLOPE = .9
    private const val NUMBER = "([+\\-\u2212]?[0-9.,][0-9.,eE+\\-]*)"
    private val whitespace = Regex("[ \\t]+")
    private val digitGroupSpace = Regex("(?<=[0-9])[\u00A0\u2009\u202F](?=[0-9]{3}(?![0-9]))")
    private val wideSpace = Regex("[\u00A0\u2009\u202F]")
    private val decimal = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private val thousands = Regex("[+-]?[1-9][0-9]{0,2}(?:,[0-9]{3})+(?:\\.[0-9]*)?")
    private val pointThousands = Regex("[1-9][0-9]{0,2}(?:\\.[0-9]{3})+")
    private val number = Regex("[0-9.,]+")
    private val command = Regex("^(?:Filter[^:]*|Preamp|Graphic ?EQ|Channel)[ \\t]*:", RegexOption.IGNORE_CASE)
    private val preampValue = option("^$NUMBER(?:\\s*dB)?$")
    private val slopeValue = option("^$NUMBER\\s*dB(?:/oct)?(?:\\s|$)")
    private val frequencyValue = option("(?:^|\\s)Fc\\s+$NUMBER\\s*(k?)Hz(?:\\s|$)")
    private val gainValue = option("(?:^|\\s)Gain\\s+$NUMBER\\s*dB(?:\\s|$)")
    private val qValue = option("(?:^|\\s)Q\\s+$NUMBER(?:\\s|$)")
    private val octavesValue = option("(?:^|\\s)BW\\s+Oct\\s+$NUMBER(?:\\s|$)")

    private fun option(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private class Skip(val reason: EqSkipReason) : Exception()
    private fun refuse(reason: EqSkipReason): Nothing = throw Skip(reason)

    private enum class Side { BOTH, LEFT, RIGHT }

    /** Which lines of an Equalizer APO file count: the first device it names, playback, and the first branch of a condition. */
    private class Scope {
        private var device: String? = null
        private var deviceOn = true
        private var stageOn = true
        private val branches = ArrayDeque<Boolean>()
        val open get() = deviceOn && stageOn && branches.all { it }

        fun follow(key: String, value: String) {
            when (key) {
                "if" -> branches.addLast(true)
                "elseif", "else" -> if (branches.isNotEmpty()) branches[branches.lastIndex] = false
                "endif" -> branches.removeLastOrNull()
                "device" -> if (branches.all { it }) {
                    val name = value.lowercase(Locale.ROOT).replace(whitespace, " ")
                    val all = name.split(';').any { it.trim() == "all" }
                    if (!all && device == null) device = name
                    deviceOn = all || name == device
                }
                // a device that is left out can't change the stage of the others
                "stage" -> if (deviceOn && branches.all { it }) stageOn = value.lowercase(Locale.ROOT).split(whitespace).any { it == "pre-mix" || it == "post-mix" }
            }
        }
    }

    private class Profile {
        private val bands = Side.entries.associateWith { ArrayList<ParamBand>() }
        private val curves = Side.entries.associateWith { ArrayList<List<Pair<Double, Double>>>() }
        private val curveLines = ArrayList<Pair<Int, String>>()
        private val sideDb = DoubleArray(Side.entries.size)
        private var preamp: Float? = null
        private val skipped = ArrayList<SkippedEqLine>()
        var approximated = 0

        fun skip(line: Int, text: String, reason: EqSkipReason) {
            skipped += SkippedEqLine(line, text.replace('\t', ' ').trim().take(MAX_SKIPPED_CHARS), reason)
        }

        fun preamp(side: Side, value: Float) {
            if (side != Side.BOTH) { sideDb[side.ordinal] += value.toDouble(); return }
            val sum = preamp?.let { it + value } ?: value
            preamp = within(sum, -60f, 24f)
        }

        fun add(side: Side, band: ParamBand) {
            if (bands.values.sumOf { it.size } >= ProcessingRackCodec.MAX_PARAMETRIC_BANDS) refuse(EqSkipReason.LIMIT)
            bands.getValue(side) += band
        }

        fun curve(side: Side, points: List<Pair<Double, Double>>, line: Int, text: String) {
            curves.getValue(side) += points
            curveLines += line to text
        }

        fun finish(): EqImport {
            var error: Float? = null
            var level = 0.0
            if (curveLines.isNotEmpty()) {
                val shared = curves.getValue(Side.BOTH)
                val sides = if (curves.getValue(Side.LEFT).isEmpty() && curves.getValue(Side.RIGHT).isEmpty()) listOf(Side.BOTH) else listOf(Side.LEFT, Side.RIGHT)
                val fits = sides.associateWith { side -> GraphicEqFit.fit(if (side == Side.BOTH) shared else shared + curves.getValue(side)) }
                if (bands.values.sumOf { it.size } + fits.values.sumOf { it.bands.size } > ProcessingRackCodec.MAX_PARAMETRIC_BANDS)
                    curveLines.forEach { (line, text) -> skip(line, text, EqSkipReason.LIMIT) }
                else {
                    fits.forEach { (side, fit) ->
                        bands.getValue(side) += fit.bands
                        if (side == Side.BOTH) level = fit.offsetDb else sideDb[side.ordinal] += fit.offsetDb
                    }
                    error = fits.values.maxOf { it.errorDb }.toFloat()
                }
            }
            val left = sideDb[Side.LEFT.ordinal]; val right = sideDb[Side.RIGHT.ordinal]
            // the louder side sets the shared level, the other one is turned down by the rest
            val louder = max(left, right)
            for ((side, db) in listOf(Side.LEFT to left, Side.RIGHT to right)) if (louder - db > .001) {
                if (bands.values.sumOf { it.size } >= ProcessingRackCodec.MAX_PARAMETRIC_BANDS) skip(0, "Preamp", EqSkipReason.LIMIT)
                else bands.getValue(side) += ParamBand(1000f, 0f, 1f, FilterType.CUSTOM_BIQUAD.code,
                    coefficients = listOf(10.0.pow((db - louder) / 20), 0.0, 0.0, 0.0, 0.0))
            }
            val total = if (level == 0.0 && louder == 0.0) preamp ?: 0f else ((preamp ?: 0f) + level + louder).toFloat()
            val eq = validate(ParsedEq(total, bands.getValue(Side.BOTH).toList(), bands.getValue(Side.LEFT).toList(), bands.getValue(Side.RIGHT).toList()))
            return EqImport(eq, skipped.toList(), error, approximated)
        }
    }

    /** The letters of a file: UTF-8, UTF-16 with its mark, or else what older Windows programs write. */
    fun text(bytes: ByteArray): String {
        val mark = bytes.take(2).map { it.toInt() and 0xff }
        if (mark == listOf(0xff, 0xfe) || mark == listOf(0xfe, 0xff)) return String(bytes, Charsets.UTF_16)
        return runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }.getOrElse { String(bytes, charset("windows-1252")) }
    }

    /** Fails only when there is nothing to read; what a file holds but cannot be used is listed in the result. */
    fun read(text: String): Result<EqImport> = runCatching {
        if (text.length > MAX_TEXT_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES)
            fail(1, "EQ text exceeds 256 KiB.")
        val source = text.removePrefix("\uFEFF")
        if (source.trimStart().firstOrNull().let { it == '{' || it == '[' }) readJson(source) else readText(source)
    }

    private fun readText(text: String): EqImport {
        val profile = Profile()
        val scope = Scope()
        var side: Side? = Side.BOTH
        var sawCommand = false
        var header = false
        for ((index, raw) in text.lineSequence().withIndex()) {
            val line = index + 1
            if (line > MAX_LINES) fail(line, "EQ text exceeds $MAX_LINES lines.")
            if (raw.length > MAX_LINE_CHARS) fail(line, "Line exceeds $MAX_LINE_CHARS characters.")
            if (raw.any { it.isISOControl() && it != '\t' }) fail(line, "Unsupported control character.")
            val content = raw.substringBefore('#').replace(digitGroupSpace, "").replace(wideSpace, " ").trim()
            if (content.isEmpty()) continue
            // REW starts with a few lines about the measurement
            if (!sawCommand && content.startsWith("Filter Settings", true)) header = true
            val known = command.containsMatchIn(content)
            if (known) header = false
            if (header) continue
            sawCommand = true
            val key = content.substringBefore(':').trim().lowercase(Locale.ROOT)
            val value = content.substringAfter(':', "").trim()
            if (':' in content) scope.follow(key, value)
            try {
                when {
                    known && !scope.open -> refuse(EqSkipReason.SCOPE)
                    !known -> refuse(if (':' in content) EqSkipReason.COMMAND else EqSkipReason.VALUES)
                    key == "channel" -> side = channel(value).also { if (it == null) profile.skip(line, content, EqSkipReason.CHANNEL) }
                    else -> {
                        val target = side ?: refuse(EqSkipReason.CHANNEL)
                        when {
                            key == "preamp" -> profile.preamp(target, within(read(preampValue.find(value), value), -60f, 24f))
                            key.startsWith("graphic") -> profile.curve(target, curve(value), line, content)
                            else -> filter(value)?.let { profile.add(target, it) }
                        }
                    }
                }
            } catch (e: Skip) {
                profile.skip(line, content, e.reason)
            }
        }
        if (!sawCommand) fail(1, "No Preamp or active filters found.")
        return profile.finish()
    }

    // null for speakers a stereo player does not have
    private fun channel(value: String): Side? {
        val names = value.uppercase(Locale.ROOT).split(whitespace).filter { it.isNotEmpty() }
        if (names.isEmpty()) refuse(EqSkipReason.VALUES)
        val all = "ALL" in names
        val left = all || names.any { it == "L" || it == "1" }
        val right = all || names.any { it == "R" || it == "2" }
        return if (left && right) Side.BOTH else if (left) Side.LEFT else if (right) Side.RIGHT else null
    }

    private fun curve(value: String): List<Pair<Double, Double>> {
        val points = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { point ->
            val parts = point.split(whitespace)
            if (parts.size != 2) refuse(EqSkipReason.VALUES)
            number(parts[0], value, hertz = true).toDouble() to number(parts[1], value).toDouble()
        }.filter { it.first > 0 }.sortedBy { it.first }
        if (points.isEmpty()) refuse(EqSkipReason.VALUES)
        return points
    }

    private fun filter(value: String): ParamBand? {
        val tokens = value.split(whitespace)
        val on = when (tokens[0].uppercase(Locale.ROOT)) { "ON" -> true; "OFF" -> false; else -> refuse(EqSkipReason.VALUES) }
        val name = tokens.getOrNull(1)?.uppercase(Locale.ROOT)
        // an empty slot
        if (name == "NONE" || name == null && !on) return null
        if (name == null) refuse(EqSkipReason.VALUES)
        val type = when (name) {
            "PK", "PEQ", "PEAK", "PEAKING", "MODAL" -> FilterType.PEAK
            "LS", "LSC", "LSQ" -> FilterType.LOW_SHELF
            "HS", "HSC", "HSQ" -> FilterType.HIGH_SHELF
            "LP", "LPQ" -> FilterType.LOW_PASS
            "HP", "HPQ" -> FilterType.HIGH_PASS
            "BP" -> FilterType.BAND_PASS
            "NO" -> FilterType.NOTCH
            "AP" -> FilterType.ALL_PASS
            "IIR" -> refuse(EqSkipReason.SAMPLE_RATE)
            else -> refuse(EqSkipReason.FILTER_TYPE)
        }
        val rest = tokens.drop(2).joinToString(" ")
        val fc = frequencyValue.find(rest) ?: refuse(EqSkipReason.VALUES)
        val hertz = fc.groupValues[2].isEmpty()
        var frequency = number(fc.groupValues[1], rest, hertz) * if (hertz) 1f else 1000f
        val gain = if (type.hasGain) within(read(gainValue.find(rest), rest), -30f, 30f) else 0f
        val shelf = type == FilterType.LOW_SHELF || type == FilterType.HIGH_SHELF
        val q = qValue.find(rest)?.let { read(it, rest) }
            ?: octavesValue.find(rest)?.let { octavesToQ(within(read(it, rest), .01f, 20f)) }
            ?: when {
                shelf -> {
                    val slope = slopeValue.find(rest)?.let { read(it, rest) / 12.0 } ?: DEFAULT_SLOPE
                    if (slope <= 0) refuse(EqSkipReason.RANGE)
                    // without the c the frequency is where the shelf begins, not its middle
                    if (!name.endsWith("C")) {
                        val shift = 10.0.pow(abs(gain) / 80.0 / slope)
                        frequency = (if (type == FilterType.LOW_SHELF) frequency * shift else frequency / shift).toFloat()
                    }
                    slopeToQ(gain, slope)
                }
                type == FilterType.PEAK || type == FilterType.ALL_PASS -> refuse(EqSkipReason.VALUES)
                type == FilterType.NOTCH -> 30f
                else -> .7071f
            }
        return ParamBand(within(frequency, 10f, 24_000f), gain, within(q, .1f, 100f), type.code, enabled = on)
    }

    private fun octavesToQ(octaves: Float): Float = 2.0.pow(octaves.toDouble()).let { sqrt(it) / (it - 1) }.toFloat()

    private fun slopeToQ(gainDb: Float, slope: Double): Float {
        val a = 10.0.pow(gainDb / 40.0)
        val inverse = (a + 1 / a) * (1 / slope - 1) + 2
        return if (inverse > 0) (1 / sqrt(inverse)).toFloat() else refuse(EqSkipReason.RANGE)
    }

    private fun read(match: MatchResult?, line: String): Float = number(match?.groupValues?.get(1) ?: refuse(EqSkipReason.VALUES), line)

    private fun number(token: String, line: String, hertz: Boolean = false): Float {
        if (token.length > MAX_NUMBER_CHARS) refuse(EqSkipReason.VALUES)
        val sign = token.replace('\u2212', '-')
        val plain = when {
            hertz && pointThousands.matches(sign) && pointGroups(line) -> sign.replace(".", "")
            ',' !in sign -> sign
            '.' in sign -> if (sign.lastIndexOf('.') > sign.lastIndexOf(',')) sign.replace(",", "") else sign.replace(".", "").replace(',', '.')
            thousands.matches(sign) && !pointGroups(line) && commaGroups(line, hertz) -> sign.replace(",", "")
            else -> sign.replace(',', '.')
        }
        if (!decimal.matches(plain)) refuse(EqSkipReason.VALUES)
        val value = plain.toFloat()
        val lost = value == 0f && plain.takeWhile { it != 'e' && it != 'E' }.any { it in '1'..'9' }
        if (!value.isFinite() || lost) refuse(EqSkipReason.RANGE)
        return value
    }

    // 1,000 is a thousand next to numbers with a point, and for a frequency also when no other number has a decimal comma
    private fun commaGroups(line: String, hertz: Boolean): Boolean {
        val others = number.findAll(line).map { it.value }.toList()
        return others.any { '.' in it && ',' !in it } || hertz && others.none { ',' in it && !thousands.matches(it) }
    }

    // 10.000 is ten thousand next to a decimal comma, when no other point on the line is a decimal one
    private fun pointGroups(line: String): Boolean {
        val all = number.findAll(line).map { it.value }.toList()
        return all.any { ',' in it && '.' !in it && !thousands.matches(it) } && all.all { '.' !in it || pointThousands.matches(it) }
    }

    private fun within(value: Float, low: Float, high: Float): Float = if (value in low..high) value else refuse(EqSkipReason.RANGE)

    fun encode(profile: ParsedEq): String {
        val valid = validate(profile)
        val sides = listOf(valid.bands, valid.left, valid.right)
        if (sides.any { bands -> bands.any { it.type >= FilterType.TILT.code } }) return Gson().toJson(JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("preampDb", valid.preampDb)
            add("bands", Gson().toJsonTree(valid.bands))
            if (valid.left.isNotEmpty() || valid.right.isNotEmpty()) {
                add("left", Gson().toJsonTree(valid.left)); add("right", Gson().toJsonTree(valid.right))
            }
        })
        return buildString {
            append("Preamp: ").append(valid.preampDb.toString()).append(" dB\n")
            var number = 0
            sides.forEachIndexed { side, bands ->
                if (side > 0 && bands.isNotEmpty()) append(if (side == 1) "Channel: L\n" else "Channel: R\n")
                bands.forEach { band ->
                    val type = listOf("PK", "LSC", "HSC", "LPQ", "HPQ", "BP", "NO", "AP")[band.type]
                    append("Filter ").append(++number).append(if (band.isEnabled) ": ON " else ": OFF ").append(type)
                        .append(" Fc ").append(band.freqHz.toString()).append(" Hz")
                    if (band.filterType.hasGain) append(" Gain ").append(band.gainDb.toString()).append(" dB")
                    append(" Q ").append(band.q.toString()).append('\n')
                }
            }
        }
    }

    /** An EQ stage as another program needs it: sliders as bells, and a preamp that keeps its boosts below full scale. */
    fun exported(node: ProcessingRackNode): ParsedEq {
        val layout = DspCoeffBuilder.graphicLayout(node.audio.dspGraphicLayout, node.audio.dspGraphicBands)
        val sliders = node.audio.dspGraphicBands.take(layout.freqs.size).mapIndexedNotNull { i, gain ->
            if (gain == 0f) null else ParamBand(layout.freqs[i], gain, layout.q)
        }
        val alone = ProcessingRack(nodes = listOf(node.copy(bypass = false, wet = 1f, inputs = null)))
        val boost = RackHeadroomAnalyzer.analyze(alone, 48_000, null).estimatedBoostDb
        val preamp = if (boost > .001) -(ceil(boost * 10) / 10).toFloat() else 0f
        val bands = sliders + node.audio.dspParametric
        return when (node.eqChannel) {
            RackEqChannel.LEFT -> ParsedEq(preamp, emptyList(), left = bands)
            RackEqChannel.RIGHT -> ParsedEq(preamp, emptyList(), right = bands)
            else -> ParsedEq(preamp, bands)
        }
    }

    private fun readJson(text: String): EqImport {
        val root = ProcessingRackCodec.strictJson(text, MAX_TEXT_BYTES, 32_768)
        if (root.isJsonArray) return readPoweramp(root.asJsonArray.toList())
        val o = root.asJsonObject
        if (o.has("format")) return EqImport(readAurora(o))
        if (o.has("bands")) return readPoweramp(listOf(o))
        require(o.get("filters")?.isJsonArray == true) { "This file has no list of filters." }
        val sampleRate = if (o.has("fs")) jsonNumber(o, "fs") else 48_000f
        require(sampleRate in 8000f..768000f && sampleRate % 1f == 0f) { "Invalid AutoEq sample rate." }
        val profile = Profile()
        (o.keySet() - setOf("fs", "filters", "preamp")).forEach { profile.skip(0, it, EqSkipReason.COMMAND) }
        if (o.has("preamp")) attempt(profile, 0, o.get("preamp")) { profile.preamp(Side.BOTH, within(jsonNumber(o, "preamp"), -60f, 24f)) }
        o.getAsJsonArray("filters").forEachIndexed { index, element -> attempt(profile, index + 1, element) {
            if (!element.isJsonObject) refuse(EqSkipReason.VALUES)
            val filter = element.asJsonObject
            if ((filter.keySet() - setOf("type", "fc", "q", "gain")).isNotEmpty()) refuse(EqSkipReason.COMMAND)
            val type = when (filter.get("type")?.takeIf { it.isJsonPrimitive }?.asString) {
                "PEAKING" -> FilterType.PEAK
                "LOW_SHELF" -> FilterType.LOW_SHELF
                "HIGH_SHELF" -> FilterType.HIGH_SHELF
                else -> refuse(EqSkipReason.FILTER_TYPE)
            }
            val frequency = jsonNumber(filter, "fc")
            if (frequency >= sampleRate / 2f) refuse(EqSkipReason.RANGE)
            profile.add(Side.BOTH, jsonBand(frequency, jsonNumber(filter, "gain"), jsonNumber(filter, "q"), type))
        } }
        return profile.finish()
    }

    private fun readAurora(o: JsonObject): ParsedEq {
        val fields = setOf("format", "preampDb", "bands")
        require(o.keySet() == fields || o.keySet() == fields + setOf("left", "right")) { "Unsupported EQ JSON fields." }
        require(o.get("format").isJsonPrimitive && o.get("format").asJsonPrimitive.isString && o.get("format").asString == FORMAT) { "Unsupported EQ JSON format." }
        fun bands(key: String): List<ParamBand> {
            val list = o.get(key) ?: return emptyList()
            require(list.isJsonArray) { "EQ bands must be a list." }
            return list.asJsonArray.map { require(it.isJsonObject) { "Invalid EQ band." }; ParamBandCodec.read(it.asJsonObject) }
        }
        val preamp = try { jsonNumber(o, "preampDb") } catch (e: Skip) { throw IllegalArgumentException("Invalid EQ preampDb.") }
        return validate(ParsedEq(preamp, bands("bands"), bands("left"), bands("right")))
    }

    // its low, high and band pass add a gained band to the sound, which is close to a shelf or a bell
    private fun readPoweramp(presets: List<JsonElement>): EqImport {
        val preset = presets.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        require(preset?.get("bands")?.isJsonArray == true) { "This file has no list of filters." }
        val profile = Profile()
        presets.drop(1).forEach { other ->
            val name = runCatching { other.asJsonObject.get("name").asString }.getOrNull()
            profile.skip(0, name ?: other.toString(), EqSkipReason.PRESET)
        }
        if (preset!!.has("preamp")) attempt(profile, 0, preset.get("preamp")) { profile.preamp(Side.BOTH, within(jsonNumber(preset, "preamp"), -60f, 24f)) }
        val parametric = preset.get("parametric")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: true
        val sliders = ArrayList<Pair<Double, Double>>()
        preset.getAsJsonArray("bands").forEachIndexed { index, element -> attempt(profile, index + 1, element) {
            if (!element.isJsonObject) refuse(EqSkipReason.VALUES)
            val band = element.asJsonObject
            if (band.has("channels") && jsonNumber(band, "channels") != 0f) refuse(EqSkipReason.CHANNEL)
            val code = if (band.has("type")) jsonNumber(band, "type") else 3f
            val frequency = jsonNumber(band, "frequency"); val gain = jsonNumber(band, "gain")
            if (!parametric && code > 1f) { if (frequency <= 0f) refuse(EqSkipReason.RANGE); sliders += frequency.toDouble() to gain.toDouble(); return@attempt }
            val type = when (code) {
                0f, 4f -> FilterType.LOW_SHELF
                1f, 5f -> FilterType.HIGH_SHELF
                2f, 3f -> FilterType.PEAK
                else -> refuse(EqSkipReason.FILTER_TYPE)
            }
            if (code < 3f && gain == 0f) return@attempt
            profile.add(Side.BOTH, jsonBand(frequency, gain, jsonNumber(band, "q"), type))
            if (code < 3f) profile.approximated++
        } }
        if (sliders.any { it.second != 0.0 }) profile.curve(Side.BOTH, sliders.sortedBy { it.first }, 0, "bands")
        return profile.finish()
    }

    private inline fun attempt(profile: Profile, line: Int, element: JsonElement, read: () -> Unit) {
        try { read() } catch (e: Skip) { profile.skip(line, element.toString(), e.reason) }
    }

    private fun jsonBand(frequency: Float, gain: Float, q: Float, type: FilterType) =
        ParamBand(within(frequency, 10f, 24_000f), within(gain, -30f, 30f), within(q, .1f, 100f), type.code)

    private fun jsonNumber(o: JsonObject, key: String): Float {
        val v = o.get(key)
        if (v == null || !v.isJsonPrimitive || !v.asJsonPrimitive.isNumber) refuse(EqSkipReason.VALUES)
        val value = v.asFloat
        if (!value.isFinite() || value == 0f && v.asBigDecimal.signum() != 0) refuse(EqSkipReason.RANGE)
        return value
    }

    /** Build one complete graph snapshot; the caller persists it once, after preview/confirmation. */
    fun appendToRack(rack: ProcessingRack, profile: ParsedEq, name: String): Result<ProcessingRack> = runCatching {
        val existing = ProcessingRackCodec.validate(rack)
        val valid = validate(profile)
        val title = ProcessingPresetCodec.name(name)
        val stages = listOf(Triple(RackEqChannel.BOTH, "", valid.bands), Triple(RackEqChannel.LEFT, " · L", valid.left), Triple(RackEqChannel.RIGHT, " · R", valid.right))
            .filter { (channel, _, bands) -> bands.isNotEmpty() || channel == RackEqChannel.BOTH && valid.left.isEmpty() && valid.right.isEmpty() }
        val extraNodes = stages.size + if (valid.preampDb != 0f) 1 else 0
        require(existing.nodes.size + extraNodes <= ProcessingRackCodec.MAX_NODES) {
            "This import needs $extraNodes free rack node(s); a rack supports ${ProcessingRackCodec.MAX_NODES}."
        }
        val existingBands = existing.nodes.filter { it.kind == RackNodeKind.EQ || it.kind == RackNodeKind.LEGACY_DSP }
            .sumOf { it.audio.dspParametric.size }
        require(existingBands + valid.filterCount <= ProcessingRackCodec.MAX_TOTAL_PARAMETRIC_BANDS) {
            "This import exceeds the rack's ${ProcessingRackCodec.MAX_TOTAL_PARAMETRIC_BANDS}-band parametric limit."
        }
        val added = ArrayList<ProcessingRackNode>(extraNodes)
        if (valid.preampDb != 0f) added += ProcessingRackNode(UUID.randomUUID().toString(),
            title.take(73) + " · Gain", RackNodeKind.GAIN, audio = AudioPrefs(dspPreampDb = valid.preampDb))
        stages.forEach { (channel, suffix, bands) ->
            added += ProcessingRackNode(UUID.randomUUID().toString(), if (suffix.isEmpty()) title else title.take(76) + suffix, RackNodeKind.EQ,
                audio = AudioPrefs(dspGraphicBands = emptyList(), dspParametric = bands), eqChannel = channel)
        }
        ProcessingRackCodec.validate(RackStages.append(existing, added))
    }

    internal fun validate(profile: ParsedEq): ParsedEq {
        require(profile.filterCount <= ProcessingRackCodec.MAX_PARAMETRIC_BANDS) {
            "A profile supports up to ${ProcessingRackCodec.MAX_PARAMETRIC_BANDS} active filters."
        }
        fun checked(bands: List<ParamBand>): List<ParamBand> {
            val audio = ProcessingPresetCodec.validateAudio(AudioPrefs(dspPreampDb = profile.preampDb, dspParametric = bands))
            require(bands.all { it.q >= 0.1f }) {
                "Q below 0.1 would be clamped during playback; use Q values from 0.1 to 100."
            }
            return audio.dspParametric.toList()
        }
        return ParsedEq(profile.preampDb, checked(profile.bands), checked(profile.left), checked(profile.right))
    }

    private fun fail(line: Int, message: String): Nothing = throw IllegalArgumentException("Line $line: $message")
}
