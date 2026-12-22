package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/** A small store with files of its own that goes into a backup. */
interface BackupPart {
    val backupName: String

    /** Whether it has ids that files of this device can have too, so that the device has to be asked. */
    val asksDevice: Boolean get() = false

    /** Null when there is nothing to save. What only means something on this [device] stays out. */
    fun exportBackup(device: LocalCatalog?): String?

    /**
     * What the backup has takes the place of its counterpart here, the rest stays. It fails without having changed anything.
     * The result takes it back, or does nothing and answers false when something newer came in.
     */
    fun restoreBackup(json: String): () -> Boolean
}

// servers use plain numbers as ids too, so [fits] tells whether the file with this id can be the one that is meant
internal fun onDevice(id: String, device: LocalCatalog?, fits: (Song) -> Boolean = { true }): Boolean {
    val own = stripMergeNamespace(id)
    return own.startsWith("local-") || device?.song(own)?.let(fits) == true
}

/** The mixes, one file per account. */
class SavedMixes(private val folder: File) : BackupPart {
    override val backupName = "mixes"

    override fun exportBackup(device: LocalCatalog?): String? {
        val accounts = JsonObject()
        // one that can't be read stays out instead of ending the export
        for (file in folder.listFiles().orEmpty().sortedBy { it.name }) if (NAME.matches(file.nameWithoutExtension) && file.extension == "json")
            runCatching { JsonParser.parseString(file.readText()).asJsonObject }.onSuccess { accounts.add(file.nameWithoutExtension, it) }
        // leaves out nulls, which toString keeps
        return if (accounts.size() == 0) null else Gson().toJson(accounts)
    }

    override fun restoreBackup(json: String): () -> Boolean {
        val files = JsonParser.parseString(json).asJsonObject.entrySet().associate { (name, mixes) ->
            require(NAME.matches(name) && mixes.asJsonObject.get("projects")?.isJsonArray == true) { "Invalid saved mix." }
            File(folder, "$name.json") to mixes.toString().toByteArray(Charsets.UTF_8)
        }
        folder.mkdirs()
        val old = files.keys.associateWith { file -> file.takeIf { it.isFile }?.readBytes() }
        val undo = {
            files.entries.map { (file, bytes) ->
                val before = old[file]
                val now = file.takeIf { it.isFile }?.readBytes()
                when {
                    now.contentEquals(before) -> true
                    !now.contentEquals(bytes) -> false
                    before == null -> file.delete()
                    else -> { persistBackupFileAtomically(file, before); true }
                }
            }.all { it }
        }
        try {
            files.forEach { (file, bytes) -> persistBackupFileAtomically(file, bytes) }
        } catch (e: Exception) {
            runCatching { undo() }.onFailure(e::addSuppressed)
            throw e
        }
        return undo
    }

    private companion object {
        val NAME = Regex("[0-9a-f]{64}")
    }
}
