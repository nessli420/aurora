package com.aurora.music.data

import com.aurora.music.data.ir.ImpulseLibraryCodec
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.rules.PresetRuleSessionCodec
import com.aurora.music.util.AppLog
import com.google.gson.Gson
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PushbackInputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PrefsBackup(
    val strings: Map<String, String> = emptyMap(),
    val ints: Map<String, Int> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
    val booleans: Map<String, Boolean> = emptyMap(),
    val floats: Map<String, Float> = emptyMap(),
    val stringSets: Map<String, List<String>> = emptyMap(),
)

data class AuroraBackup(
    val version: Int = 1,
    val createdAt: Long = 0L,
    val prefs: PrefsBackup = PrefsBackup(),
    val localStore: String = "",
    val playHistory: List<PlayEvent> = emptyList(),
    val listeningProfiles: String? = null,
    // the small stores by name, each as a json text of its own
    val parts: Map<String, String>? = null,
)

/** What came back from a backup. An older one can name impulse responses it doesn't contain. */
enum class RestoredBackup { WHOLE, WITHOUT_IMPULSES }

class BackupManager(
    private val settingsStore: SettingsStore,
    private val localStore: LocalStore,
    private val playHistory: PlayHistoryStore,
    private val filesDir: File,
    private val cacheDir: File,
    private val listeningLevels: com.aurora.music.data.listening.ListeningLevelStore? = null,
    // asked when a backup runs, since the containers make these after this
    private val deviceSongs: () -> LocalCatalog? = { null },
    private val parts: () -> List<BackupPart> = { emptyList() },
) {
    private val gson = Gson()
    private val restoreMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Runs an export or a restore to its end, also when the page that asked for it is left. One at a time. */
    fun <T> start(work: suspend () -> T, done: (Result<T>) -> Unit) {
        if (!_busy.compareAndSet(false, true)) return
        scope.launch {
            // a long history can use up a phone's memory, and the page has plainer words for that than the system
            val result = runCatching { work() }.recoverCatching { throw if (it is Error) IOException(null, it) else it }
            _busy.value = false
            done(result)
        }
    }

    private suspend fun snapshot(version: Int, nowMs: Long, includeSignIns: Boolean): AuroraBackup {
        val device = deviceSongs()
        val stores = parts()
        // likes and playlists of files on this device are saved with what those files are
        if (device != null && (localStore.holdsDeviceSongs || stores.any { it.asksDevice })) try {
            device.ensureLoaded()
            localStore.follow(device)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AppLog.w("Backup", "On-device songs are saved without their files: ${failure.javaClass.simpleName}")
        }
        val saved = stores.mapNotNull { store ->
            val json = store.exportBackup(device)?.let(ServerLinks::withoutLogins) ?: return@mapNotNull null
            // one that couldn't be read back would make the whole backup useless
            if (BackupArchive.validPart(json)) store.backupName to json else { AppLog.w("Backup", "Left out ${store.backupName}"); null }
        }.toMap()
        return AuroraBackup(version, nowMs, settingsStore.exportPrefs(includeSignIns), localStore.exportJson(), playHistory.snapshot(),
            listeningLevels?.exportProfiles(), saved.ifEmpty { null })
    }

    suspend fun export(nowMs: Long, includeSignIns: Boolean = false): String = gson.toJson(snapshot(1, nowMs, includeSignIns))

    suspend fun import(json: String): Boolean = backupResult {
        restoreValidated(withoutExternalIr(BackupArchive.decodeJson(json)))
    }.isSuccess

    suspend fun exportArchive(nowMs: Long, output: OutputStream, includeSignIns: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        backupResult {
            BackupArchive.write(withoutIdleConvolution(snapshot(2, nowMs, includeSignIns)), output)
        }
    }

    suspend fun importArchive(input: InputStream): Result<RestoredBackup> = withContext(Dispatchers.IO) {
        backupResult {
            val source = PushbackInputStream(input, 2)
            val signature = ByteArray(2)
            var count = 0
            while (count < signature.size) {
                val next = source.read(signature, count, signature.size - count)
                if (next < 0) break
                if (next == 0) continue
                count += next
            }
            require(count > 0) { "Backup is empty." }
            source.unread(signature, 0, count)
            if (count == 2 && signature[0] == 'P'.code.toByte() && signature[1] == 'K'.code.toByte()) {
                BackupArchive.read(source, cacheDir).use { imported ->
                    val directory = File(filesDir, "processing-presets")
                    check(directory.isDirectory || directory.mkdirs()) { "Cannot create impulse-response storage." }
                    val installed = imported.assets.mapValues { (_, file) ->
                        val destination = File(directory, "backup-${UUID.randomUUID()}.wav")
                        file.copyTo(destination, overwrite = false)
                        // retain assets if cancellation follows the preference commit.
                        destination
                    }
                    val resolved = BackupArchive.remap(imported.backup) { reference, hash ->
                        val key = BackupArchive.assetHash(reference)
                        require(hash.isEmpty() || hash == key)
                        requireNotNull(installed[key]).absolutePath to key
                    }
                    restoreValidated(resolved)
                    RestoredBackup.WHOLE
                }
            } else {
                val backup = BackupArchive.readJsonStream(source)
                val hadIr = backup.prefs.strings[BackupArchive.IR_PATH_KEY].orEmpty().isNotEmpty() ||
                    ProcessingPresetCodec.decode(backup.prefs.strings[BackupArchive.PRESETS_KEY]).presets.any { it.audio.dspConvIrPath.isNotEmpty() || it.rackImpulseAssets.isNotEmpty() } ||
                    ImpulseLibraryCodec.decodeLibrary(backup.prefs.strings[BackupArchive.ACTIVE_RACK_IR_KEY]).getOrThrow().isNotEmpty() ||
                    ImpulseLibraryCodec.decodeLibrary(backup.prefs.strings[ImpulseLibraryCodec.PREFERENCE_KEY]).getOrThrow().isNotEmpty()
                restoreValidated(withoutExternalIr(backup))
                if (hadIr) RestoredBackup.WITHOUT_IMPULSES else RestoredBackup.WHOLE
            }
        }
    }

    // cancellation waits for commit or rollback; process loss is not covered.
    private suspend fun restoreValidated(backup: AuroraBackup) = restoreMutex.withLock {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable + Dispatchers.IO) {
            // newest first, the way they are taken back
            val undo = ArrayDeque<suspend () -> Boolean>()
            try {
                if (backup.localStore.isNotBlank()) {
                    val token = localStore.replaceBackupJson(backup.localStore)
                    undo.addFirst { localStore.rollbackBackup(token) }
                }
                val history = playHistory.replaceBackup(backup.playHistory)
                undo.addFirst { playHistory.rollbackBackup(history) }
                if (listeningLevels != null && backup.listeningProfiles != null) {
                    val token = listeningLevels.replaceBackupProfiles(backup.listeningProfiles)
                    undo.addFirst { listeningLevels.rollbackBackup(token) }
                }
                val stores = parts().associateBy { it.backupName }
                backup.parts.orEmpty().forEach { (name, json) -> stores[name]?.restoreBackup(json)?.let { back -> undo.addFirst { back() } } }
                // atomic preference replacement is last and cannot be cancelled
                settingsStore.restoreBackupPrefs(backup.prefs).getOrThrow()
            } catch (failure: Throwable) {
                val rollbackFailures = mutableListOf<Exception>()
                var retainedNewerChanges = false
                for (step in undo) {
                    try { if (!step()) retainedNewerChanges = true }
                    catch (rollback: Exception) { rollbackFailures += rollback }
                }
                if (failure is CancellationException) {
                    rollbackFailures.forEach(failure::addSuppressed)
                    throw failure
                }
                val message = when {
                    rollbackFailures.isNotEmpty() -> "Backup restore failed. Some previous data could not be restored."
                    retainedNewerChanges -> "Backup restore failed. Newer changes were kept; previous data was not fully restored."
                    else -> "Backup restore failed. Previous settings, playlists and history were preserved."
                }
                throw IOException(message, failure).also { problem -> rollbackFailures.forEach(problem::addSuppressed) }
            }
        }
        currentCoroutineContext().ensureActive()
    }

    private inline fun <T> backupResult(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    // the presets a rule switched between are kept to go back to, in whatever state they were
    private fun MutableMap<String, String>.changeRuleSession(change: (ProcessingPreset) -> ProcessingPreset) {
        PresetRuleSessionCodec.decode(this[PresetRuleSessionCodec.PREFERENCE_KEY]).getOrThrow()?.let { session ->
            this[PresetRuleSessionCodec.PREFERENCE_KEY] = PresetRuleSessionCodec.encode(session.copy(
                baseline = change(session.baseline), applied = change(session.applied)))
        }
    }

    // convolution that is on without an impulse response does nothing, and an archive can't hold it
    private fun withoutIdleConvolution(backup: AuroraBackup): AuroraBackup {
        val strings = backup.prefs.strings.toMutableMap()
        fun idle(rack: ProcessingRack) = rack.copy(nodes = rack.nodes.map {
            if (it.kind == RackNodeKind.CONVOLUTION && it.impulseId == null) it.copy(bypass = true) else it
        })
        strings.changeRuleSession { preset ->
            if (preset.audio.dspConvIrPath.isNotBlank()) preset
            else preset.copy(audio = preset.audio.copy(dspConvEnabled = false), irSha256 = "", rack = idle(preset.rack))
        }
        if (strings[BackupArchive.IR_PATH_KEY].orEmpty().isNotBlank()) return backup.copy(prefs = backup.prefs.copy(strings = strings))
        strings[ProcessingRackCodec.PREFERENCE_KEY]?.let {
            strings[ProcessingRackCodec.PREFERENCE_KEY] = ProcessingRackCodec.encode(idle(ProcessingRackCodec.decode(it).getOrThrow()))
        }
        return backup.copy(prefs = backup.prefs.copy(strings = strings, booleans = backup.prefs.booleans.mapValues { (key, on) -> on && key != "dsp_conv_enabled" }))
    }

    private fun withoutExternalIr(backup: AuroraBackup): AuroraBackup {
        val strings = backup.prefs.strings.toMutableMap()
        strings.remove(ImpulseLibraryCodec.PREFERENCE_KEY)
        strings.remove(BackupArchive.ACTIVE_RACK_IR_KEY)
        strings[BackupArchive.IR_PATH_KEY] = ""
        strings["dsp_conv_name"] = ""
        fun dry(rack: ProcessingRack) = rack.copy(nodes = rack.nodes.map {
            if (it.kind == RackNodeKind.CONVOLUTION) it.copy(bypass = true, impulseId = null) else it
        })
        fun dryPreset(preset: ProcessingPreset) = preset.copy(
            audio = preset.audio.copy(dspConvEnabled = false, dspConvIrPath = "", dspConvIrName = ""),
            irSha256 = "", rack = dry(preset.rack), rackImpulseAssets = emptyList())
        strings.changeRuleSession(::dryPreset)
        strings[ProcessingRackCodec.PREFERENCE_KEY]?.let {
            strings[ProcessingRackCodec.PREFERENCE_KEY] = ProcessingRackCodec.encode(dry(ProcessingRackCodec.decode(it).getOrThrow()))
        }
        strings[BackupArchive.PRESETS_KEY]?.let {
            val library = ProcessingPresetCodec.decode(it)
            require(library.error == null) { library.error.orEmpty() }
            strings[BackupArchive.PRESETS_KEY] = ProcessingPresetCodec.encode(library.presets.map(::dryPreset))
        }
        strings[RackSubchainCodec.PREFERENCE_KEY]?.let { json ->
            strings[RackSubchainCodec.PREFERENCE_KEY] = RackSubchainCodec.encode(RackSubchainCodec.decode(json).getOrThrow().map { it.copy(rack = dry(it.rack), impulseAssets = emptyList()) })
        }
        return backup.copy(prefs = backup.prefs.copy(strings = strings,
            booleans = backup.prefs.booleans + ("dsp_conv_enabled" to false)))
    }
}
