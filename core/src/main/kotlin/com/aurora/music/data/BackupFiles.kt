package com.aurora.music.data

import com.aurora.music.util.AppLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Same-directory atomic replacement keeps a failed backup write from damaging the previous file. */
fun persistBackupFileAtomically(file: File, bytes: ByteArray) = writeFileAtomically(file) { it.write(bytes) }

// the same for content too big to be built in memory first
fun writeFileAtomically(file: File, content: (OutputStream) -> Unit) {
    if (file.absoluteFile in unread) {
        if (!setAside(file)) throw IOException("${file.name} could not be read and is still in use")
        unread -= file.absoluteFile
    }
    clearUnfinishedSaves(file.absoluteFile.parentFile)
    val temporary = File(file.parentFile, ".${file.name}-${UUID.randomUUID()}.tmp")
    try {
        FileOutputStream(temporary).use { output ->
            content(output)
            output.fd.sync()
        }
        // Internal app storage supports atomic renames. A filesystem that does not support this
        // fails explicitly; silently falling back to a destructive replacement would break rollback.
        retryWhileInUse { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
    } finally {
        temporary.delete()
    }
}

// files that could neither be read nor moved yet, so nothing may replace them
private val unread = ConcurrentHashMap.newKeySet<File>()

/**
 * What a store saved, null when it has nothing. A file that can't be read on a second try either is moved to
 * "<name>.unreadable" first, because the next save would replace it with the little the store holds by then.
 */
fun <T> readStoreFile(file: File, read: (File) -> T): T? {
    // what another program holds for a moment gets as long as a save would wait for it
    runCatching { retryWhileInUse { Files.newInputStream(file.toPath()).close() } }
    for (attempt in 1..2) {
        if (!file.exists()) return null
        try {
            return read(file)
        } catch (problem: Throwable) {
            AppLog.w("StoreFile", "${file.name} could not be read (${problem.javaClass.simpleName})")
            if (attempt == 1) try { Thread.sleep(RETRY_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
    }
    if (!setAside(file)) unread += file.absoluteFile
    return null
}

fun unreadableCopies(file: File): List<File> =
    file.parentFile?.listFiles { other -> other.name.startsWith(file.name + UNREADABLE) }?.toList().orEmpty()

private fun setAside(file: File): Boolean = runCatching {
    if (!file.exists()) return true
    val kept = generateSequence(1) { it + 1 }.map { File(file.parentFile, file.name + UNREADABLE + if (it == 1) "" else "-$it") }.first { !it.exists() }
    Files.move(file.toPath(), kept.toPath())
}.isSuccess

private const val UNREADABLE = ".unreadable"
private const val RETRY_MS = 200L
