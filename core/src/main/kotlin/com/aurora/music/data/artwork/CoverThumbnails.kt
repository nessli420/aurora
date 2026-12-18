package com.aurora.music.data.artwork

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Small re-encoded copies of covers for rows and grids, so a list decodes a few kilobytes per cover
 * instead of the full art. The players ask for more than [MAX_BUCKET] pixels and never come here.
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

    /** Changes whenever the picture behind [data] does; null when there is nothing stable to copy. */
    suspend fun stamp(data: String): String? = withContext(Dispatchers.IO) {
        when {
            data.startsWith("file:") -> runCatching { File(URI(data)) }.getOrNull()
                ?.takeIf { it.isFile }?.let { "${it.lastModified()}:${it.length()}" }
            data.startsWith("https://") || data.startsWith("http://") -> ""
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
        /** Thumbnail edges in pixels; each request rounds up so a copy is never smaller than where it's drawn. */
        val BUCKETS = intArrayOf(64, 96, 128, 192, 256, 384, 512)
        val MAX_BUCKET = BUCKETS.last()
        const val LIMIT_BYTES = 64L * 1024 * 1024
        const val LIMIT_FILES = 8000
        private const val WRITES_PER_TRIM = 64
        private const val VERSION = "1"

        /** The edge to decode and save for a box of [width] by [height] pixels, or null when the box is too big or unknown. */
        fun bucket(width: Int, height: Int): Int? {
            if (width <= 0 || height <= 0) return null
            val side = maxOf(width, height)
            return BUCKETS.firstOrNull { it >= side }
        }

        /** Data that a thumbnail can be made of: local files, web images and looked-up covers. */
        fun eligible(data: String): Boolean =
            data.startsWith("file:") || data.startsWith("https://") || data.startsWith("http://") || ArtworkUrls.isArtwork(data)

        fun key(data: String, bucket: Int, stamp: String): String =
            MessageDigest.getInstance("SHA-256").digest(listOf(VERSION, data, bucket.toString(), stamp).joinToString("\u0000").toByteArray())
                .joinToString("") { "%02x".format(it) }

        /** Memory cache key for a thumbnail request, apart from the full-size picture of the same data. */
        fun memoryKey(data: String, bucket: Int): String = "aurora-thumb:$bucket:$data"
    }
}
