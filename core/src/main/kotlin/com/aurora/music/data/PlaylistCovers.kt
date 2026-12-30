package com.aurora.music.data

import com.aurora.music.util.AppLog
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** A picture the listener picked, already square and small enough for every service that takes one. */
class CoverImage(val jpeg: ByteArray) {
    init { require(isJpeg(jpeg) && jpeg.size <= MAX_BYTES) { "Not a cover." } }

    companion object {
        const val EDGE = 1000
        // youtube music's own editor turns down anything smaller
        const val MIN_EDGE = 360
        // spotify counts the text form of a picture, which is a third longer, and stops at 256 kb
        const val MAX_BYTES = 185 * 1024

        /** The best square that fits, for a picture whose shorter side is [side]; [encode] draws it at an edge and a jpeg quality. */
        fun fitting(side: Int, encode: (edge: Int, quality: Int) -> ByteArray): CoverImage {
            var edge = side.coerceIn(MIN_EDGE, EDGE)
            while (true) {
                for (quality in intArrayOf(92, 85, 75, 60)) encode(edge, quality).let { if (it.size <= MAX_BYTES) return CoverImage(it) }
                check(edge > MIN_EDGE) { "Cannot shrink this picture." }
                edge = (edge * 3 / 4).coerceAtLeast(MIN_EDGE)
            }
        }

        /** By how much a [width] x [height] picture can be shrunk while it is read, so that it still fills a cover and fits in memory. */
        fun sample(width: Int, height: Int): Int {
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= EDGE || width.toLong() * height / (sample.toLong() * sample) > MAX_PIXELS) sample *= 2
            return sample
        }

        private const val MAX_PIXELS = 12_000_000

        internal fun isJpeg(bytes: ByteArray) = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
    }
}

/** Where the cover of a playlist goes: to [service], or to this device when that is null or takes none ([stays]). */
data class CoverHome(val service: ServerType? = null, val stays: Boolean = false,
    /** The cover it shows now was put there by the listener and can go again. */
    val removable: Boolean = false)

/** Covers of playlists that live on this device: their source can't hold one, or takes none from aurora. */
class PlaylistCovers(filesDir: File, private val fileUri: (String) -> String, private val clock: () -> Long = System::currentTimeMillis) : BackupPart {
    private val folder = File(filesDir, "playlist_covers")
    private val index = File(filesDir, "playlist_covers.json")
    private val gson = songGson
    private val lock = Any()

    // the picture's name by playlist, the one set last at the end
    @Volatile private var names: Map<String, String> =
        readStoreFile(index) { named(gson.fromJson<Map<String?, String?>>(it.readText(), object : TypeToken<Map<String, String>>() {}.type)) }.orEmpty()

    // what a service was just given, by playlist: its own lists show the old cover for a while
    private val sent = ConcurrentHashMap<String, Pair<String, Long>>()

    private fun file(name: String) = File(folder, "$name.jpg")

    fun has(key: String): Boolean = key in names

    fun url(key: String): String? = (names[key] ?: justSent(key))?.let { fileUri(file(it).path) }

    private fun justSent(key: String): String? = sent[key]?.let { (name, until) -> name.takeIf { clock() < until } }

    suspend fun image(key: String): CoverImage? = withContext(Dispatchers.IO) {
        names[key]?.let { name -> runCatching { CoverImage(file(name).readBytes()) }.getOrNull() }
    }

    /** Null takes the cover away. It is on disk when this returns. */
    suspend fun set(key: String, image: CoverImage?) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (image == null && key !in names) return@synchronized
            replace(if (image == null) names - key else names - key + (key to keep(image.jpeg)))
        }
    }

    /** The service has it now, so it no longer has to stay here. */
    suspend fun sent(key: String, image: CoverImage?) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (image == null) sent.remove(key) else sent[key] = keep(image.jpeg) to clock() + SHOWN_MS
            replace(names - key)
        }
    }

    /** The playlist [old] from this device is now [id] on [account], and its cover goes along. */
    suspend fun moved(old: String, id: String, account: MediaBackend) {
        val image = image(key(null, old)) ?: return
        val key = key(namespace(account.session), id)
        val home = attempt(CoverHome()) { account.playlistCoverHome(id, "") }
        val taken = home.service != null && !home.stays && attempt(false) { account.setPlaylistCover(id, image) }
        if (taken) sent(key, image) else set(key, image)
        set(key(null, old), null)
    }

    // named after what is in it, so a new picture has a new address and nothing shows the old one
    private fun keep(jpeg: ByteArray): String {
        val name = MessageDigest.getInstance("SHA-256").digest(jpeg).joinToString("") { "%02x".format(it) }
        folder.mkdirs()
        if (!file(name).isFile) persistBackupFileAtomically(file(name), jpeg)
        return name
    }

    private fun replace(next: Map<String, String>) {
        persistBackupFileAtomically(index, gson.toJson(next).toByteArray(Charsets.UTF_8))
        names = next
        sent.values.removeIf { (_, until) -> clock() >= until }
        val used = next.values.toSet() + sent.values.map { it.first }
        folder.listFiles().orEmpty().forEach { if (it.extension == "jpg" && it.nameWithoutExtension !in used) it.delete() }
    }

    override val backupName = "playlist_covers"

    // the ones set last come first, so a backup that would grow too big leaves out the oldest
    override fun exportBackup(device: LocalCatalog?): String? {
        val saved = LinkedHashMap<String, String>()
        var size = 0L
        for ((key, name) in names.entries.reversed()) {
            val text = runCatching { Base64.getEncoder().encodeToString(file(name).readBytes()) }.getOrNull() ?: continue
            size += text.length
            if (size > MAX_BACKUP) { AppLog.w("PlaylistCovers", "backed up ${saved.size} of ${names.size} covers"); break }
            saved[key] = text
        }
        return if (saved.isEmpty()) null else gson.toJson(saved)
    }

    override fun restoreBackup(json: String): () -> Boolean {
        val saved = requireNotNull(gson.fromJson<Map<String, String>>(json, object : TypeToken<Map<String, String>>() {}.type))
        val images = saved.entries.reversed().associate { (key, text) -> key to CoverImage(Base64.getDecoder().decode(text)) }
        return synchronized(lock) {
            val old = names
            // read first, as the files go once nothing uses them
            val before = old.values.toSet().associateWith { name -> runCatching { file(name).readBytes() }.getOrNull() }
            val next = old - images.keys + images.mapValues { keep(it.value.jpeg) }
            replace(next)
            return@synchronized {
                synchronized(lock) {
                    (names === next).also { same ->
                        if (same) {
                            before.values.forEach { bytes -> bytes?.let(::keep) }
                            replace(old)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val SHOWN_MS = 10 * 60_000L
        private const val MAX_BACKUP = 24L * 1024 * 1024
        private val NAME = Regex("[0-9a-f]{64}")

        private fun named(saved: Map<String?, String?>?) = buildMap {
            saved.orEmpty().forEach { (key, name) -> if (!key.isNullOrBlank() && name != null && NAME.matches(name)) put(key, name) }
        }

        /** The part of [key] for an account. A plex login has a new token each time, which would leave its covers behind. */
        internal fun namespace(session: Session): String = mergeNamespace(if (session.type == ServerType.PLEX) session.copy(token = "") else session)

        /** What a playlist is filed under: the same in a merged library and with its account open alone. */
        internal fun key(namespace: String?, id: String): String {
            val own = stripMergeNamespace(id)
            return when {
                own.startsWith(LOCAL_PLAYLIST_PREFIX) || own.startsWith(GuestLikes.DEVICE_PLAYLIST) -> own
                MERGE_NAMESPACE_SEP in id || namespace == null -> id
                else -> "$namespace$MERGE_NAMESPACE_SEP$id"
            }
        }
    }
}
