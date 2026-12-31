package com.aurora.music.data

import com.aurora.music.data.ir.ImpulseLibraryCodec
import com.aurora.music.data.ir.ImpulseLibraryFiles
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.rules.PresetRuleCodec
import com.aurora.music.data.rules.PresetRuleSessionCodec
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object BackupArchive {
    const val MAX_METADATA_BYTES = 16L * 1024 * 1024
    const val MAX_HISTORY = 100_000
    private const val MAX_HISTORY_BYTES = 256L * 1024 * 1024
    private const val HISTORY_ENTRY = "history.json"
    private const val MAX_LIBRARY_BYTES = 48L * 1024 * 1024
    private const val LIBRARY_ENTRY = "library.json"
    const val MAX_ASSET_BYTES = 64L * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private const val MAX_ASSETS = 1024
    // reserve space for compression overhead and zip records.
    private const val ZIP_OVERHEAD_BYTES = 1024L * 1024
    const val PRESETS_KEY = "processing_presets_v1"
    const val IR_PATH_KEY = "dsp_conv_path"
    const val ACTIVE_RACK_IR_KEY = "processing_active_rack_impulses_v1"
    private const val PREFIX = "aurora-ir:"
    private val gson = ServerLinks.gson
    private val hashPattern = Regex("[0-9a-f]{64}")

    class Imported internal constructor(val backup: AuroraBackup, val assets: Map<String, File>,
        private val directory: File) : AutoCloseable {
        override fun close() {
            assets.values.forEach { it.delete() }
            File(directory, "backup.zip").delete()
            directory.delete()
        }
    }

    fun write(backup: AuroraBackup, output: OutputStream) {
        validateLibraryAssets(backup)
        val assets = linkedMapOf<String, File>()
        val portable = remap(backup.copy(version = 2, listeningProfiles = portableListeningProfiles(backup.listeningProfiles))) { path, expected ->
            val file = File(path)
            require(file.isFile && file.canRead()) { "An impulse response is missing. Select it again before exporting." }
            ProcessingPresetBundle.validateImpulseResponse(file)
            val hash = sha256(file)
            require(expected.isEmpty() || expected == hash) { "A saved impulse response has changed." }
            assets[hash] = file
            "$PREFIX$hash" to hash
        }
        require(assets.size <= MAX_ASSETS && assets.values.sumOf { it.length() } <= MAX_ARCHIVE_BYTES - MAX_METADATA_BYTES - ZIP_OVERHEAD_BYTES) {
            "Impulse responses exceed the 495 MiB backup asset limit."
        }
        // what is too big for the manifest goes whole into entries of its own: the history first, then playlists and likes
        var manifest = portable
        var bytes = if (portable.playHistory.size > MAX_HISTORY) null else encode(portable)
        val spill = bytes == null || bytes.size > MAX_METADATA_BYTES
        if (spill) { manifest = portable.copy(playHistory = emptyList()); bytes = encode(manifest) }
        var library: ByteArray? = null
        if (bytes.size > MAX_METADATA_BYTES) {
            library = encode(Library(portable.localStore, portable.parts))
            bytes = encode(manifest.copy(localStore = "", parts = null))
        }
        require(bytes.size <= MAX_METADATA_BYTES) { "Backup metadata exceeds 16 MiB." }
        require(library == null || library.size <= MAX_LIBRARY_BYTES) { "Playlists and likes exceed 48 MiB." }
        val borrowed = object : FilterOutputStream(output) {
            private var written = 0L
            override fun close() = flush()
            override fun write(b: Int) {
                require(written < MAX_ARCHIVE_BYTES) { "Backup archive exceeds 512 MiB." }
                out.write(b); written++
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                require(len >= 0 && written + len <= MAX_ARCHIVE_BYTES) { "Backup archive exceeds 512 MiB." }
                out.write(b, off, len); written += len
            }
        }
        ZipOutputStream(borrowed).use { zip ->
            zip.putNextEntry(ZipEntry("backup.json")); zip.write(bytes); zip.closeEntry()
            library?.let { zip.putNextEntry(ZipEntry(LIBRARY_ENTRY)); zip.write(it); zip.closeEntry() }
            if (spill) {
                zip.putNextEntry(ZipEntry(HISTORY_ENTRY))
                val writer = JsonWriter(OutputStreamWriter(object : FilterOutputStream(zip) { override fun close() = flush() }, Charsets.UTF_8))
                writer.beginArray()
                portable.playHistory.take(PlayHistoryStore.MAX).forEach { gson.toJson(it, PlayEvent::class.java, writer) }
                writer.endArray()
                writer.close()
                zip.closeEntry()
            }
            assets.forEach { (hash, file) ->
                zip.putNextEntry(ZipEntry("assets/$hash.wav"))
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { copyBounded(it, zip, MAX_ASSET_BYTES, digest) }
                require(hex(digest.digest()) == hash) { "An impulse response changed during export. Try again." }
                zip.closeEntry()
            }
        }
    }

    fun read(input: InputStream, temporaryRoot: File): Imported {
        val directory = File(temporaryRoot, "backup-import-${UUID.randomUUID()}")
        check(directory.mkdirs()) { "Cannot create backup staging storage." }
        val archive = File(directory, "backup.zip")
        val assets = linkedMapOf<String, File>()
        try {
            archive.outputStream().use { copyBounded(input, it, MAX_ARCHIVE_BYTES) }
            val backup = ZipFile(archive).use { zip ->
                val entries = linkedMapOf<String, ZipEntry>()
                var expanded = 0L
                val iterator = zip.entries()
                while (iterator.hasMoreElements()) {
                    val entry = iterator.nextElement()
                    val validName = entry.name in listOf("backup.json", HISTORY_ENTRY, LIBRARY_ENTRY) || entry.name.matches(Regex("assets/[0-9a-f]{64}\\.wav"))
                    require(validName && !entry.isDirectory && entries.size < MAX_ASSETS + 3 && entries.put(entry.name, entry) == null) {
                        "Backup contains duplicate or unsupported files or paths."
                    }
                    val cap = when (entry.name) { "backup.json" -> MAX_METADATA_BYTES; HISTORY_ENTRY -> MAX_HISTORY_BYTES; LIBRARY_ENTRY -> MAX_LIBRARY_BYTES; else -> MAX_ASSET_BYTES }
                    require(entry.size in 1..cap && entry.compressedSize in 1..MAX_ARCHIVE_BYTES &&
                        entry.method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) { "Unsupported or oversized backup entry." }
                    expanded += entry.size
                    require(expanded <= MAX_ARCHIVE_BYTES) { "Expanded backup exceeds 512 MiB." }
                }
                val manifest = entries["backup.json"] ?: error("Backup has no manifest.")
                val bytes = ByteArrayOutputStream()
                readEntry(zip, manifest, bytes, MAX_METADATA_BYTES)
                var parsed = decodeJson(utf8(bytes.toByteArray()))
                require(parsed.version == 2) { "Unsupported portable backup version." }
                entries[LIBRARY_ENTRY]?.let { entry ->
                    require(parsed.localStore.isEmpty() && parsed.parts == null) { "Backup lists its playlists twice." }
                    val json = ByteArrayOutputStream().also { readEntry(zip, entry, it, MAX_LIBRARY_BYTES) }
                    val (local, parts) = decodeLibrary(parseStrictJson(utf8(json.toByteArray())))
                    parsed = parsed.copy(localStore = local, parts = parts)
                }
                val needed = linkedSetOf<String>()
                remap(parsed) { path, expected ->
                    val hash = path.removePrefix(PREFIX)
                    require(path.startsWith(PREFIX) && hashPattern.matches(hash) && (expected.isEmpty() || expected == hash)) {
                        "Portable backup has an invalid impulse-response reference."
                    }
                    needed += hash
                    path to hash
                }
                require(entries.keys - HISTORY_ENTRY - LIBRARY_ENTRY == setOf("backup.json") + needed.map { "assets/$it.wav" }) {
                    "Backup impulse-response dependencies are missing or unreferenced."
                }
                needed.forEach { hash ->
                    val file = File(directory, "$hash.wav")
                    assets[hash] = file
                    val digest = MessageDigest.getInstance("SHA-256")
                    file.outputStream().use { readEntry(zip, entries.getValue("assets/$hash.wav"), it, MAX_ASSET_BYTES, digest) }
                    require(hex(digest.digest()) == hash) { "Backup impulse-response checksum does not match." }
                }
                val staged = remap(parsed) { reference, hash ->
                    val key = assetHash(reference)
                    require(hash.isEmpty() || hash == key) { "Invalid impulse-response checksum." }
                    assets.getValue(key).absolutePath to key
                }
                validateLibraryAssets(staged)
                assets.values.forEach(ProcessingPresetBundle::validateImpulseResponse)
                entries[HISTORY_ENTRY]?.let { entry ->
                    require(parsed.playHistory.isEmpty()) { "Backup lists its history twice." }
                    parsed.copy(playHistory = readHistory(zip, entry))
                } ?: parsed
            }
            return Imported(backup, assets, directory)
        } catch (failure: Throwable) {
            assets.values.forEach { it.delete() }; archive.delete(); directory.delete()
            throw failure
        }
    }

    private class Library(val localStore: String, val parts: Map<String, String>?)

    private fun encode(value: Any): ByteArray = gson.toJson(value).toByteArray(Charsets.UTF_8)

    fun decodeJson(json: String): AuroraBackup {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_METADATA_BYTES) { "Backup metadata exceeds 16 MiB." }
        val root = parseStrictJson(json)
        require(root.isJsonObject) { "Backup is not an object." }
        val o = root.asJsonObject
        require(o.keySet().all { it in setOf("version", "createdAt", "prefs", "localStore", "playHistory", "listeningProfiles", "parts") }) { "Unsupported backup fields." }
        val version = number(o, "version").toInt()
        require(number(o, "version") == version.toDouble() && version in 1..2) { "Unsupported backup version." }
        val created = o.get("createdAt")?.let { number(o, "createdAt") } ?: 0.0
        require(created >= 0 && created == created.toLong().toDouble()) { "Invalid backup date." }
        val prefs = o.get("prefs")
        require(prefs != null && prefs.isJsonObject) { "Backup settings are missing." }
        val shape = gson.toJsonTree(PrefsBackup()).asJsonObject
        require(prefs.asJsonObject.keySet().all { it in shape.keySet() }) { "Unsupported settings group." }
        val allKeys = mutableSetOf<String>()
        shape.keySet().forEach { kind ->
            val map = prefs.asJsonObject.get(kind) ?: JsonObject().also { prefs.asJsonObject.add(kind, it) }
            require(map.isJsonObject && map.asJsonObject.size() <= 10_000) { "Invalid settings map." }
            map.asJsonObject.entrySet().forEach { (key, value) ->
                require(key.isNotEmpty() && key.length <= 200 && allKeys.add(key)) { "Duplicate or invalid setting key." }
                when (kind) {
                    "strings" -> require(value.isJsonPrimitive && value.asJsonPrimitive.isString)
                    "booleans" -> require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean)
                    "stringSets" -> require(value.isJsonArray && value.asJsonArray.size() <= 100_000 &&
                        value.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString })
                    else -> {
                        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber && value.asDouble.isFinite())
                        if (kind == "ints") require(value.asDouble == value.asInt.toDouble())
                        if (kind == "longs") require(value.asDouble == value.asLong.toDouble())
                        if (kind == "floats") require(value.asFloat.isFinite())
                    }
                }
            }
        }
        val (local, _) = decodeLibrary(o)
        o.get("listeningProfiles")?.takeUnless { it.isJsonNull }?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "Invalid listening calibrations." }
            o.addProperty("listeningProfiles", portableListeningProfiles(it.asString))
        }
        val events = o.get("playHistory") ?: com.google.gson.JsonArray().also { o.add("playHistory", it) }
        require(events.isJsonArray && events.asJsonArray.size() <= MAX_HISTORY) { "Invalid listening history." }
        events.asJsonArray.forEach(::validateEvent)
        o.addProperty("createdAt", created.toLong()); o.addProperty("localStore", local)
        val result = gson.fromJson(o, AuroraBackup::class.java)
        require(listOf(UsbOutputPolicy.MODE_KEY, UsbOutputPolicy.FALLBACK_KEY, LocalProfileCodec.KEY,
            ArtistSeparatorsCodec.KEY).all { it !in allKeys || it in result.prefs.strings }) {
            "Backup contains an invalid setting type."
        }
        UsbOutputPolicy.decodeMode(result.prefs.strings[UsbOutputPolicy.MODE_KEY]).getOrThrow()
        UsbOutputPolicy.decodeFallback(result.prefs.strings[UsbOutputPolicy.FALLBACK_KEY]).getOrThrow()
        LocalProfileCodec.decode(result.prefs.strings[LocalProfileCodec.KEY])
        ArtistSeparatorsCodec.decode(result.prefs.strings[ArtistSeparatorsCodec.KEY])
        val library = ProcessingPresetCodec.decode(result.prefs.strings[PRESETS_KEY])
        require(library.error == null) { library.error.orEmpty() }
        result.prefs.strings[ProcessingRackCodec.PREFERENCE_KEY]?.let { ProcessingRackCodec.decode(it).getOrThrow() }
        com.aurora.music.data.tuning.TuningProjectCodec.decodeLibrary(
            result.prefs.strings[com.aurora.music.data.tuning.TuningProjectCodec.PREFERENCE_KEY]).getOrThrow()
        com.aurora.music.data.tuning.TuningTargetCatalog.decodeLibrary(
            result.prefs.strings[com.aurora.music.data.tuning.TuningTargetCatalog.PREFERENCE_KEY]).getOrThrow()
        ImpulseLibraryCodec.decodeLibrary(result.prefs.strings[ImpulseLibraryCodec.PREFERENCE_KEY]).getOrThrow()
        ImpulseLibraryCodec.decodeLibrary(result.prefs.strings[ACTIVE_RACK_IR_KEY]).getOrThrow()
        com.aurora.music.data.routes.ProcessingRouteCodec.decode(
            result.prefs.strings[com.aurora.music.data.routes.ProcessingRouteCodec.PREFERENCE_KEY]).getOrThrow()
        HeadphoneCorrectionCodec.decode(result.prefs.strings[HeadphoneCorrectionCodec.PREFERENCE_KEY]).getOrThrow()
        OutputRatePolicyCodec.decode(result.prefs.strings[OutputRatePolicyCodec.PREFERENCE_KEY]).getOrThrow()
        RackSubchainCodec.decode(result.prefs.strings[RackSubchainCodec.PREFERENCE_KEY]).getOrThrow()
        PresetRuleCodec.decode(result.prefs.strings[PresetRuleCodec.PREFERENCE_KEY]).getOrThrow()
        PresetRuleSessionCodec.decode(result.prefs.strings[PresetRuleSessionCodec.PREFERENCE_KEY]).getOrThrow()
        return result
    }

    fun remap(backup: AuroraBackup, asset: (String, String) -> Pair<String, String>): AuroraBackup {
        val strings = backup.prefs.strings.toMutableMap()
        val rack = strings[ProcessingRackCodec.PREFERENCE_KEY]?.let { ProcessingRackCodec.decode(it).getOrThrow() }
        val needsGlobalImpulse = if (rack?.enabled == true) rack.nodes.any {
            it.kind == RackNodeKind.CONVOLUTION && !it.bypass && it.wet > 0 && it.impulseId == null
        }
            else backup.prefs.booleans["dsp_conv_enabled"] == true
        require(!needsGlobalImpulse || strings[IR_PATH_KEY].orEmpty().isNotBlank()) {
            "Enabled convolution has no shared impulse-response reference."
        }
        strings[IR_PATH_KEY]?.takeIf { it.isNotEmpty() }?.let { strings[IR_PATH_KEY] = asset(it, "").first }
        val library = ProcessingPresetCodec.decode(strings[PRESETS_KEY])
        require(library.error == null) { library.error.orEmpty() }
        fun remapPreset(preset: ProcessingPreset): ProcessingPreset {
            require(!(preset.requiresImpulseResponse() || preset.irSha256.isNotEmpty()) || preset.audio.dspConvIrPath.isNotBlank()) {
                "A saved preset has an incomplete impulse-response reference."
            }
            require(!preset.requiresImpulseResponse() || preset.irSha256.isNotEmpty()) {
                "A saved preset's required impulse response has no checksum."
            }
            val mapped = preset.copy(rackImpulseAssets = ProcessingPresetAssets.remapEntries(preset.rackImpulseAssets, asset))
            return if (preset.audio.dspConvIrPath.isEmpty()) mapped else {
                val (path, hash) = asset(preset.audio.dspConvIrPath, preset.irSha256)
                mapped.copy(audio = preset.audio.copy(dspConvIrPath = path), irSha256 = hash)
            }
        }
        if (strings.containsKey(PRESETS_KEY)) strings[PRESETS_KEY] = ProcessingPresetCodec.encode(library.presets.map(::remapPreset))
        PresetRuleSessionCodec.decode(strings[PresetRuleSessionCodec.PREFERENCE_KEY]).getOrThrow()?.let { session ->
            strings[PresetRuleSessionCodec.PREFERENCE_KEY] = PresetRuleSessionCodec.encode(session.copy(
                baseline = remapPreset(session.baseline), applied = remapPreset(session.applied)))
        }
        strings[RackSubchainCodec.PREFERENCE_KEY]?.let { json ->
            strings[RackSubchainCodec.PREFERENCE_KEY] = RackSubchainCodec.encode(RackSubchainCodec.decode(json).getOrThrow().map {
                it.copy(impulseAssets = ProcessingPresetAssets.remapEntries(it.impulseAssets, asset))
            })
        }
        for (key in listOf(ImpulseLibraryCodec.PREFERENCE_KEY, ACTIVE_RACK_IR_KEY)) strings[key]?.let { json ->
            val impulses = ProcessingPresetAssets.remapEntries(ImpulseLibraryCodec.decodeLibrary(json).getOrThrow(), asset)
            strings[key] = ImpulseLibraryCodec.encodeLibrary(impulses)
        }
        return backup.copy(prefs = backup.prefs.copy(strings = strings))
    }

    private fun validateLibraryAssets(backup: AuroraBackup) {
        val impulses = ImpulseLibraryCodec.decodeLibrary(backup.prefs.strings[ImpulseLibraryCodec.PREFERENCE_KEY]).getOrThrow() +
            ImpulseLibraryCodec.decodeLibrary(backup.prefs.strings[ACTIVE_RACK_IR_KEY]).getOrThrow()
        ProcessingPresetAssets.validateFiles(impulses)
        val presets = ProcessingPresetCodec.decode(backup.prefs.strings[PRESETS_KEY])
        require(presets.error == null) { presets.error.orEmpty() }
        presets.presets.forEach { ProcessingPresetAssets.validateFiles(it.rackImpulseAssets) }
        PresetRuleSessionCodec.decode(backup.prefs.strings[PresetRuleSessionCodec.PREFERENCE_KEY]).getOrThrow()?.let {
            ProcessingPresetAssets.validateFiles(it.baseline.rackImpulseAssets)
            ProcessingPresetAssets.validateFiles(it.applied.rackImpulseAssets)
        }
        RackSubchainCodec.decode(backup.prefs.strings[RackSubchainCodec.PREFERENCE_KEY]).getOrThrow().forEach {
            ProcessingPresetAssets.validateFiles(it.impulseAssets)
        }
        val ids = impulses.map { it.id }.toSet()
        val racks = listOfNotNull(backup.prefs.strings[ProcessingRackCodec.PREFERENCE_KEY]?.let { ProcessingRackCodec.decode(it).getOrThrow() })
        require(racks.flatMap { it.nodes }.mapNotNull { it.impulseId }.all { it in ids }) { "A rack impulse is missing from the library." }
    }

    fun assetHash(reference: String): String = reference.removePrefix(PREFIX).also {
        require(reference.startsWith(PREFIX) && hashPattern.matches(it)) { "Invalid backup asset reference." }
    }

    fun readJsonStream(input: InputStream): AuroraBackup {
        val bytes = ByteArrayOutputStream(); copyBounded(input, bytes, MAX_METADATA_BYTES)
        return decodeJson(utf8(bytes.toByteArray()))
    }

    // playlists, likes and the small stores, from the manifest or from an entry of their own
    private fun decodeLibrary(root: JsonElement): Pair<String, Map<String, String>?> {
        require(root.isJsonObject) { "Invalid local library." }
        val local = root.asJsonObject.get("localStore")?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString); it.asString } ?: ""
        validateLocal(local)
        val parts = root.asJsonObject.get("parts")?.takeUnless { it.isJsonNull }?.let { parts ->
            require(parts.isJsonObject && parts.asJsonObject.size() <= 100) { "Invalid backup parts." }
            parts.asJsonObject.entrySet().associate { (name, json) ->
                require(json.isJsonPrimitive && json.asJsonPrimitive.isString && validPart(json.asString)) { "Invalid backup part." }
                name to json.asString
            }
        }
        return local to parts
    }

    // the small stores never write a null, and gson would hand one on to code that doesn't expect it
    internal fun validPart(json: String): Boolean {
        fun complete(value: JsonElement): Boolean = when {
            value.isJsonObject -> value.asJsonObject.entrySet().all { complete(it.value) }
            value.isJsonArray -> value.asJsonArray.all { complete(it) }
            else -> !value.isJsonNull
        }
        return runCatching { parseStrictJson(json).let { it.isJsonObject && complete(it) } }.getOrDefault(false)
    }

    // a field this version doesn't know is left out; refusing it would cost the listener everything else in the backup
    private fun validateLocal(json: String) {
        if (json.isEmpty()) return
        val value = parseStrictJson(json)
        require(value.isJsonObject) { "Invalid local library." }
        val o = value.asJsonObject
        fun JsonObject.given(key: String) = get(key)?.takeUnless { it.isJsonNull }
        fun JsonObject.text(vararg keys: String) = keys.all { key -> given(key)?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString } != false }
        fun JsonObject.texts(key: String) = given(key)?.let { list -> list.isJsonArray && list.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString } } != false
        require(o.texts("likedIds")) { "Invalid local library." }
        o.given("files")?.let { files ->
            require(files.isJsonObject && files.asJsonObject.entrySet().all { (_, file) -> file.isJsonObject && file.asJsonObject.text("path", "title", "artist", "insteadOf") }) { "Invalid local library." }
        }
        o.given("playlists")?.let { list ->
            require(list.isJsonArray && list.asJsonArray.size() <= 10_000) { "Invalid local library." }
            val identifiers = mutableSetOf<String>()
            list.asJsonArray.forEach { p ->
                require(p.isJsonObject && p.asJsonObject.text("id", "title", "subtitle", "origin") && p.asJsonObject.texts("trackIds")) { "Invalid local playlist." }
                val id = p.asJsonObject.given("id")?.asString.orEmpty()
                require(id.isNotBlank() && identifiers.add(id)) { "Duplicate local playlist identifier." }
                // songs from other sources that a merged library put in this playlist
                p.asJsonObject.given("foreign")?.let { tracks -> require(tracks.isJsonArray && tracks.asJsonArray.all { it.isJsonObject }) { "Invalid local playlist." } }
            }
        }
    }

    private fun parseStrictJson(json: String): JsonElement = JsonReader(StringReader(json)).use { reader ->
        reader.isLenient = false
        strictValue(reader, 0, intArrayOf(0)).also {
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected data after backup JSON." }
        }
    }

    private fun strictValue(reader: JsonReader, depth: Int, count: IntArray): JsonElement {
        require(depth <= 20 && ++count[0] <= 2_000_000) { "Backup is too complex." }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    // some fields are ids, and a podcast episode's can be a whole address
                    require(key.length <= 4_000 && !has(key)) { "Duplicate or oversized backup field." }
                    add(key, strictValue(reader, depth + 1, count))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> com.google.gson.JsonArray().apply {
                reader.beginArray(); while (reader.hasNext()) add(strictValue(reader, depth + 1, count)); reader.endArray()
            }
            JsonToken.STRING -> com.google.gson.JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> com.google.gson.JsonPrimitive(java.math.BigDecimal(reader.nextString().also {
                require(it.length <= 100) { "Backup number is too long." }
            }))
            JsonToken.BOOLEAN -> com.google.gson.JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); com.google.gson.JsonNull.INSTANCE }
            else -> error("Invalid backup JSON.")
        }
    }

    private fun number(o: JsonObject, key: String): Double {
        val value = o.get(key)
        require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber && value.asDouble.isFinite()) { "Invalid $key." }
        return value.asDouble
    }
    private fun portableListeningProfiles(json: String?): String? = json?.let {
        val decoded = com.aurora.music.data.listening.ListeningLevelCodec.decode(it, portable = true)
        com.aurora.music.data.listening.ListeningLevelCodec.encode(decoded, portable = true)
    }
    private fun utf8(bytes: ByteArray) = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { copyBounded(it, object : OutputStream() { override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit }, MAX_ASSET_BYTES, digest) }
        return hex(digest.digest())
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private val historyStrings = setOf("songId", "title", "artist", "album", "albumId", "artistId", "artworkUrl")
    private val historyRequired = historyStrings + setOf("durationSec", "timestamp")
    private val historyOptional = setOf("listenedMs", "origin", "shuffle", "ending")

    private fun validateEvent(event: JsonElement) {
        require(event.isJsonObject)
        val e = event.asJsonObject
        require(e.keySet().containsAll(historyRequired) && e.keySet().all { it in historyRequired || it in historyOptional }) { "Incomplete history entry." }
        historyStrings.forEach { key -> require(e[key].isJsonPrimitive && e[key].asJsonPrimitive.isString) }
        val duration = number(e, "durationSec"); val timestamp = number(e, "timestamp")
        require(duration >= 0 && duration == duration.toInt().toDouble() && timestamp >= 0 && timestamp == timestamp.toLong().toDouble())
        e.get("listenedMs")?.takeUnless { it.isJsonNull }?.let {
            val listened = number(e, "listenedMs")
            require(listened >= 0 && listened == listened.toLong().toDouble()) { "Invalid listening time." }
        }
        e.get("origin")?.takeUnless { it.isJsonNull }?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.length <= 64) { "Invalid history origin." } }
        e.get("shuffle")?.takeUnless { it.isJsonNull }?.let { require(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean) { "Invalid history entry." } }
        e.get("ending")?.takeUnless { it.isJsonNull }?.let { v ->
            require(v.isJsonPrimitive && v.asJsonPrimitive.isString && PlayEnding.entries.any { it.name == v.asString }) { "Invalid history entry." }
        }
    }

    private fun readHistory(zip: ZipFile, entry: ZipEntry): List<PlayEvent> {
        val crc = CRC32()
        val counted = object : FilterInputStream(zip.getInputStream(entry)) {
            var total = 0L
            override fun read(): Int = super.read().also { if (it >= 0) { crc.update(it); count(1) } }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { crc.update(b, off, it); count(it) } }
            private fun count(n: Int) { total += n; require(total <= MAX_HISTORY_BYTES) { "Backup entry exceeds the supported size." } }
        }
        val out = ArrayList<PlayEvent>()
        JsonReader(InputStreamReader(counted, Charsets.UTF_8)).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                require(out.size < PlayHistoryStore.MAX) { "Invalid listening history." }
                val element = com.google.gson.JsonParser.parseReader(reader)
                validateEvent(element)
                out += gson.fromJson(element, PlayEvent::class.java)
            }
            reader.endArray()
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Invalid listening history." }
            require(counted.total == entry.size && crc.value == entry.crc) { "Backup archive entry is damaged." }
        }
        return out
    }

    private fun readEntry(zip: ZipFile, entry: ZipEntry, output: OutputStream, limit: Long, digest: MessageDigest? = null) {
        val crc = CRC32()
        val size = zip.getInputStream(entry).use { copyBounded(it, output, minOf(limit, entry.size), digest, crc) }
        require(size == entry.size && crc.value == entry.crc) { "Backup archive entry is damaged." }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null, crc: CRC32? = null): Long {
        val buffer = ByteArray(64 * 1024); var total = 0L
        while (true) {
            val count = input.read(buffer); if (count < 0) break
            total += count; require(total <= limit) { "Backup entry exceeds the supported size." }
            output.write(buffer, 0, count); digest?.update(buffer, 0, count); crc?.update(buffer, 0, count)
        }
        return total
    }
}
