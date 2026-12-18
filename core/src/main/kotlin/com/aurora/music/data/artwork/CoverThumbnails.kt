package com.aurora.music.data.artwork

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Copies of covers at the exact size a row or grid draws them, saved as png, so a list decodes a few
 * kilobytes per cover instead of the full art and shows the very same pixels. Anything drawn bigger than
 * [MAX_SIDE] pixels uses the original.
 */
class CoverThumbnails(
    private val root: File,
    private val artwork: ArtworkRepository? = null,
    private val limitBytes: Long = LIMIT_BYTES,
    private val limitFiles: Int = LIMIT_FILES,
) {
    private val storage = Any()
    // touching on every hit would write to disk for each row shown, once a run keeps the trim order close enough
    private val touched = ConcurrentHashMap.newKeySet<String>()
    private var writesSinceTrim = 0
    @Volatile private var trimmed = false
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val queued = AtomicLong()
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // two at a time, the rest of the cpu stays with the covers still decoding
    private val writes = Semaphore(2)

    /** Changes whenever the picture behind [data] does; null when there is nothing stable to copy. */
    suspend fun stamp(data: String): String? = withContext(Dispatchers.IO) {
        when {
            data.startsWith("file:") -> runCatching { File(URI(data)) }.getOrNull()
                ?.takeIf { it.isFile }?.let { "${it.lastModified()}:${it.length()}" }
            // a server may change the picture behind the same address, so web copies are made again each day
            data.startsWith("https://") || data.startsWith("http://") -> "day:" + System.currentTimeMillis() / DAY_MS
            // follows the bytes the repository would give, so a newly embedded or found cover makes a new copy
            ArtworkUrls.isArtwork(data) -> {
                val request = ArtworkUrls.decode(data) ?: return@withContext null
                val repository = artwork ?: return@withContext null
                repository.stamp(request)
            }
            else -> null
        }
    }

    fun file(key: String): File = File(root, "$key.thumb")

    /** The saved copy for [key], or null. Runs on a background thread. */
    fun cached(key: String): File? {
        trimOnce()
        val file = file(key)
        if (!file.isFile) return null
        if (touched.add(key)) file.setLastModified(System.currentTimeMillis())
        return file
    }

    /**
     * Encodes and saves off the request, so a cover shows as soon as it is decoded the first time.
     * [encode] runs later on a background thread and must not touch anything the caller frees.
     */
    fun saveLater(key: String, heldBytes: Long, encode: () -> ByteArray?) {
        // waiting copies hold their pixels; past the budget a copy is skipped and saved the next time it shows
        if (queued.get() + heldBytes > MAX_QUEUED_BYTES && pending.isNotEmpty()) return
        if (!pending.add(key)) return
        queued.addAndGet(heldBytes)
        writer.launch {
            try { writes.withPermit { encode()?.let { save(key, it) } } }
            catch (_: Exception) { }
            finally { queued.addAndGet(-heldBytes); pending.remove(key) }
        }
    }

    /** Waits for the copies [saveLater] still has to write. */
    suspend fun flush() {
        while (pending.isNotEmpty()) delay(5)
    }

    fun save(key: String, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(storage) {
            root.mkdirs()
            val target = file(key)
            val temporary = File(root, "$key.tmp")
            try {
                temporary.writeBytes(bytes)
                try { Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                catch (_: AtomicMoveNotSupportedException) { Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            } catch (_: IOException) {
                return
            } finally { temporary.delete() }
            touched.add(key)
            if (++writesSinceTrim >= WRITES_PER_TRIM) {
                writesSinceTrim = 0
                trim(keep = target)
            }
        }
    }

    fun bytes(): Long = root.listFiles()?.sumOf { it.length() } ?: 0L

    fun clear() = synchronized(storage) {
        root.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        touched.clear()
    }

    private fun trimOnce() {
        if (trimmed) return
        synchronized(storage) {
            if (trimmed) return
            trimmed = true
            trim()
        }
    }

    internal fun trim(keep: File? = null): Unit = synchronized(storage) {
        val files = root.listFiles()?.filter { it.isFile }?.map { it to it.lastModified() }?.sortedBy { it.second }?.map { it.first }.orEmpty()
        var bytes = files.sumOf { it.length() }
        var count = files.size
        if (bytes <= limitBytes && count <= limitFiles) return@synchronized
        // well below the limit, so a full folder doesn't trim again on the next few saves
        val targetBytes = limitBytes / 4 * 3
        val targetFiles = limitFiles / 4 * 3
        for (file in files) {
            if (bytes <= targetBytes && count <= targetFiles) break
            if (file == keep) continue
            val size = file.length()
            if (file.delete()) { bytes -= size; count--; touched.remove(file.nameWithoutExtension) }
        }
    }

    companion object {
        /** The biggest edge, in pixels, that gets a copy; the players draw bigger and keep the original. */
        const val MAX_SIDE = 512
        const val LIMIT_BYTES = 128L * 1024 * 1024
        const val LIMIT_FILES = 8000
        private const val WRITES_PER_TRIM = 64
        private const val MAX_QUEUED_BYTES = 32L * 1024 * 1024
        private const val VERSION = "2"
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** Whether a box of [width] by [height] pixels gets a saved copy: known and no bigger than [MAX_SIDE]. */
        fun fits(width: Int, height: Int): Boolean = width > 0 && height > 0 && maxOf(width, height) <= MAX_SIDE

        /** Data that a thumbnail can be made of: local files, web images and looked-up covers. */
        fun eligible(data: String): Boolean =
            data.startsWith("file:") || data.startsWith("https://") || data.startsWith("http://") || ArtworkUrls.isArtwork(data)

        /** Names the copy of [data] decoded into [width] by [height] the way [fit] says (scale and precision). */
        fun key(data: String, width: Int, height: Int, fit: String, stamp: String): String =
            MessageDigest.getInstance("SHA-256").digest(listOf(VERSION, data, "${width}x$height", fit, stamp).joinToString("\u0000").toByteArray())
                .joinToString("") { "%02x".format(it) }

        /** Memory cache key for the small copies of [data], apart from the full-size picture. */
        fun memoryKey(data: String): String = "aurora-thumb:$data"
    }
}
