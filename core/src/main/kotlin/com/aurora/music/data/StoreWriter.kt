package com.aurora.music.data

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Saves a store in the background and tries again when that fails. [bytes] is asked at the moment of writing, so a save
 * that waited can't undo a restore.
 */
class StoreWriter(private val file: File, private val persist: (File, ByteArray) -> Unit, private val bytes: () -> ByteArray) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queued = AtomicBoolean(false)
    @Volatile private var unsaved = false

    fun changed() {
        unsaved = true
        if (!queued.compareAndSet(false, true)) return
        scope.launch {
            queued.set(false)
            repeat(ATTEMPTS) { if (flushNow()) return@launch; delay(RETRY_MS) }
        }
    }

    /** False when the newest state is still not on disk; the next change tries again. */
    @Synchronized fun flushNow(): Boolean {
        if (!unsaved) return true
        unsaved = false
        return runCatching { persist(file, bytes()) }.onFailure { unsaved = true }.isSuccess
    }

    /** Writes [next] in place of whatever still waits, or fails and leaves the file as it was. */
    @Synchronized fun replace(next: ByteArray) {
        persist(file, next)
        unsaved = false
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_MS = 5_000L
    }
}
