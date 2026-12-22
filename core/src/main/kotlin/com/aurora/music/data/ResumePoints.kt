package com.aurora.music.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// podcasts and anything as long as an audiobook chapter are listened to in sittings
object LongForm {
    const val MIN_SEC = 20 * 60
    const val SKIP_SEC = 10

    fun applies(id: String, durationSec: Int): Boolean =
        id.startsWith("podcast:") || (durationSec >= MIN_SEC && !id.startsWith("radio:") && !id.startsWith("aurora-mix:"))

    // chapters split into short files still need scrubbing so spoken word tags count at any length
    fun skips(id: String, durationSec: Int, genre: String): Boolean =
        applies(id, durationSec) || (spoken(genre) && !id.startsWith("radio:") && !id.startsWith("aurora-mix:"))

    fun spoken(genre: String): Boolean = GenreText.split(genre).any { g ->
        val norm = g.lowercase().replace(Regex("[^\\p{L}]+"), " ").trim()
        SPOKEN.any { norm == it || norm.startsWith("$it ") || norm.endsWith(" $it") }
    }

    private val SPOKEN = listOf(
        "audiobook", "audiobooks", "audio book", "audio books", "spoken word", "podcast", "podcasts",
        "speech", "books spoken", "hörbuch", "hörbücher", "hörspiel", "livre audio", "livres audio", "audiolibro",
        "audiolibros", "audiolivro", "audiolibri", "luisterboek", "ljudbok", "lydbog", "lydbok", "äänikirja",
        "аудиокнига", "аудиокниги", "sesli kitap", "kitab audio", "audiobuku",
    )

    fun resumes(id: String, durationSec: Int, prefs: PlaybackPrefs): Boolean = when {
        id.startsWith("podcast:") -> prefs.resumePodcasts
        else -> prefs.resumeLongTracks && applies(id, durationSec)
    }
}

data class ResumePoint(val positionSec: Int = 0, val savedAtMs: Long = 0, val positionMs: Long? = null)

// where each episode or long track was left; finished ones and barely started ones are forgotten
class ResumePoints(dir: File, private val persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) : BackupPart {
    private val file = File(dir, "resume_points.json")
    private val gson = Gson()
    private val lock = Any()
    // a snapshot is taken in write order, so an older one can't land on top of a newer one
    private val writeLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val points: MutableMap<String, ResumePoint> = load()
    private var pendingFlush: Job? = null
    @Volatile private var dirty = false

    private fun load(): MutableMap<String, ResumePoint> =
        readStoreFile(file) { gson.fromJson<MutableMap<String, ResumePoint>>(it.readText(), object : TypeToken<MutableMap<String, ResumePoint>>() {}.type) } ?: HashMap()

    fun positionSec(id: String): Int? = synchronized(lock) { points[id]?.positionSec }

    fun savedAtMs(id: String): Long = synchronized(lock) { points[id]?.savedAtMs ?: 0 }

    fun spokenPositionMs(part: SpokenPart): Long? = synchronized(lock) {
        val local = points["spoken:" + part.itemId]
        if (local != null && local.savedAtMs >= part.resumeUpdatedAtMs) local.positionMs else part.resumeMs
    }

    /** When a book or episode last played on this device. */
    fun spokenSavedAtMs(part: SpokenPart): Long = synchronized(lock) { points["spoken:" + part.itemId]?.savedAtMs ?: 0 }

    fun recordSpoken(part: SpokenPart, filePositionMs: Long, now: Long = System.currentTimeMillis(), finished: Boolean = false) {
        if (part.itemId.isBlank() || filePositionMs < 0) return
        val absolute = part.startMs + if (part.durationMs > 0) minOf(part.durationMs, filePositionMs) else filePositionMs
        val total = part.totalDurationMs
        val finalFile = part.startMs + part.durationMs >= total - 1
        val done = total > 0 && (absolute >= total || finished && finalFile && total - absolute <= minOf(1_000L, total / 100))
        val resume = if (done) 0 else absolute
        // a saved queue comes back to the second, and closing it again without playing isn't listening
        val left = synchronized(lock) { points["spoken:" + part.itemId]?.positionMs }
        if (!done && left != null && left > 0 && kotlin.math.abs(left - resume) < 1_000) return
        store("spoken:" + part.itemId, ResumePoint(savedAtMs = now, positionMs = resume))
    }

    // a book or episode marked listened to starts over, and one unmarked goes back to where the server has it
    fun markSpokenFinished(itemId: String, finished: Boolean, now: Long = System.currentTimeMillis()) {
        if (itemId.isBlank()) return
        store("spoken:$itemId", if (finished) ResumePoint(savedAtMs = now, positionMs = 0) else null)
    }

    fun record(id: String, positionSec: Int, durationSec: Int, now: Long = System.currentTimeMillis()) {
        if (id.isBlank()) return
        val done = positionSec < START_SEC || (durationSec > 0 && durationSec - positionSec < END_SEC)
        store(id, if (done) null else ResumePoint(positionSec, now))
    }

    private fun store(id: String, point: ResumePoint?) {
        synchronized(lock) {
            val old = points[id]
            if (old?.positionSec == point?.positionSec && old?.positionMs == point?.positionMs) return
            if (point == null) points.remove(id) else points[id] = point
            if (points.size > MAX_POINTS) points.entries.sortedBy { it.value.savedAtMs }.take(points.size - MAX_POINTS).forEach { points.remove(it.key) }
            dirty = true
            if (pendingFlush?.isActive != true) pendingFlush = scope.launch { delay(2000); flushNow() }
        }
    }

    fun flushNow() {
        synchronized(writeLock) {
            val snapshot = synchronized(lock) {
                if (!dirty) return
                dirty = false
                HashMap(points)
            }
            runCatching { persist(file, gson.toJson(snapshot).toByteArray(Charsets.UTF_8)) }.onFailure { dirty = true }
        }
    }

    override val backupName = "resume_points"

    // files on a phone have plain numbers, and so do the songs of some servers
    override val asksDevice: Boolean get() = synchronized(lock) { points.keys.any { stripMergeNamespace(it).substringBefore('-').toLongOrNull() != null } }

    // a long recording of this device stays out: on another one its id can be that of another recording
    override fun exportBackup(device: LocalCatalog?): String? = synchronized(lock) { HashMap(points) }
        .filterKeys { id -> !onDevice(id, device) { LongForm.applies(id, it.durationSec) } }
        .takeIf { it.isNotEmpty() }?.let(gson::toJson)

    // the listener may have gone on here since the backup was made, so the newer place counts
    override fun restoreBackup(json: String): () -> Boolean = synchronized(writeLock) {
        synchronized(lock) {
            val saved = gson.fromJson<Map<String, ResumePoint>>(json, object : TypeToken<Map<String, ResumePoint>>() {}.type)
            val old = HashMap(points)
            val restored = old + saved.filter { (id, point) -> point.savedAtMs > (old[id]?.savedAtMs ?: -1) }
            replace(restored)
            return { synchronized(writeLock) { synchronized(lock) { (points == restored).also { if (it) replace(old) } } } }
        }
    }

    private fun replace(next: Map<String, ResumePoint>) {
        persist(file, gson.toJson(next).toByteArray(Charsets.UTF_8))
        points.clear()
        points.putAll(next)
        dirty = false
    }

    private companion object {
        const val START_SEC = 15
        const val END_SEC = 30
        const val MAX_POINTS = 500
    }
}
