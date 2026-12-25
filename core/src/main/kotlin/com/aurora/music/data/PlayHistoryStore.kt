package com.aurora.music.data

import com.aurora.music.data.copying.HistoryAdditions
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

data class PlayEvent(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val artistId: String,
    val artworkUrl: String,
    val durationSec: Int,
    val timestamp: Long,
    val listenedMs: Long? = null,
    // set only on plays brought in from another service's export
    val origin: String? = null,
    val shuffle: Boolean? = null,
    val ending: PlayEnding? = null,
)

data class RankedItem(val id: String, val name: String, val subtitle: String, val artworkUrl: String, val count: Int)

class PlayHistoryStore(filesDir: File, private val persist: (File, (OutputStream) -> Unit) -> Unit = ::writeFileAtomically) {

    private val file = File(filesDir, "play_history.json")
    // the plays since the last full write and the one that file starts with, so a song never rewrites a long history
    private val recentFile = File(filesDir, "play_history_recent.json")
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    // writes go one after the other and may take seconds; taken before lock, which a tick on the ui thread needs
    private val writeLock = Any()
    private var revision = 0L
    private var savedRevision = 0L
    // the last change that did more than add a play in front, and the newest one the full file has
    private var bulkRevision = 0L
    private var fullRevision = 0L
    // the first rows of the full file, two because a tick replaces the first one
    private var fileHead: List<PlayEvent> = emptyList()
    // whether reading put rows of an older version right, which the file learns with the next save
    private var corrected = false
    private var listeningKey = ""
    private var listeningStamp = 0L
    private var lastSave = System.nanoTime()
    private var quietSave: Job? = null

    fun endListeningSession() {
        val changed = synchronized(lock) {
            val active = listeningKey.isNotEmpty()
            listeningKey = ""
            if (active) { quietSave?.cancel(); quietSave = null; lastSave = System.nanoTime() }
            active
        }
        if (changed) scope.launch { save() }
    }

    fun recordListening(song: Song, elapsedMs: Long, timestamp: Long = System.currentTimeMillis()) {
        if (song.id.isBlank() || elapsedMs <= 0) return
        awaitLoaded()
        val safety = synchronized(lock) {
            val day = java.time.Instant.ofEpochMilli(timestamp).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val key = "${song.id}:$day"
            val events = _history.value
            val old = events.firstOrNull()
            if (listeningKey != key || old?.timestamp != listeningStamp || old.songId != song.id) {
                listeningKey = key
                listeningStamp = timestamp
                val e = PlayEvent(song.id, song.title, song.artist, song.album, song.albumId, song.artistId, song.artworkUrl, song.durationSec, timestamp, elapsedMs)
                _history.value = prepend(events, e)
            } else {
                _history.value = withHead(events, old.copy(listenedMs = (old.listenedMs ?: 0) + elapsedMs))
            }
            revision++
            quietSave?.cancel()
            quietSave = null
            val now = System.nanoTime()
            if (now - lastSave >= SAFETY_SAVE_NS) { lastSave = now; true }
            else { quietSave = scope.launch { delay(QUIET_SAVE_MS); save() }; false }
        }
        if (safety) scope.launch { save() }
    }

    class BackupRollback internal constructor(internal val previous: List<PlayEvent>, internal val revision: Long)

    private val loaded = CountDownLatch(1)
    private val _history = MutableStateFlow<List<PlayEvent>>(emptyList())
    val history: StateFlow<List<PlayEvent>> = _history.asStateFlow()

    init {
        thread(name = "play-history-load", isDaemon = true) {
            val earlier = setAside()
            try {
                val events = load()
                synchronized(lock) { _history.value = events }
            } finally {
                loaded.countDown()
            }
            earlier.forEach(::takeBack)
        }
    }

    private fun setAside() = unreadableCopies(file) + unreadableCopies(recentFile)

    private fun awaitLoaded() {
        if (loaded.count > 0L) loaded.await()
    }

    fun record(song: Song, timestamp: Long) {
        if (song.id.isEmpty()) return
        val event = PlayEvent(song.id, song.title, song.artist, song.album, song.albumId, song.artistId, song.artworkUrl, song.durationSec, timestamp)
        awaitLoaded()
        synchronized(lock) {
            // drop immediate duplicate re-fire within 10s
            val last = _history.value.firstOrNull()
            if (last != null && last.songId == song.id && timestamp - last.timestamp < 10_000) return
            revision++
            _history.value = prepend(_history.value, event)
        }
        scope.launch { save() }
    }

    fun clear() {
        awaitLoaded()
        synchronized(lock) { replace(emptyList()) }
        // Persist the current state when this work runs: a queued delete must never erase a later restore.
        scope.launch {
            save()
            setAside().forEach { it.delete() }
        }
    }

    // caller holds lock
    private fun replace(events: List<PlayEvent>) {
        bulkRevision = ++revision
        _history.value = events
    }

    fun snapshot(): List<PlayEvent> {
        awaitLoaded()
        return _history.value
    }

    fun restore(events: List<PlayEvent>) {
        awaitLoaded()
        synchronized(lock) { replace(events.take(MAX)) }
        scope.launch { save() }
    }

    suspend fun restoreBackup(events: List<PlayEvent>) {
        replaceBackup(events)
    }

    suspend fun replaceBackup(events: List<PlayEvent>): BackupRollback = withContext(Dispatchers.IO) {
        awaitLoaded()
        val restored = events.take(MAX)
        synchronized(writeLock) {
            write(file, restored)
            val rollback = synchronized(lock) {
                val previous = _history.value
                replace(restored)
                savedRevision = revision
                BackupRollback(previous, revision)
            }
            wroteAll(restored, rollback.revision)
            rollback
        }
    }

    suspend fun rollbackBackup(token: BackupRollback): Boolean = withContext(Dispatchers.IO) {
        awaitLoaded()
        synchronized(writeLock) {
            synchronized(lock) {
                val unchanged = revision == token.revision
                val events = if (unchanged) token.previous else _history.value
                write(file, events)
                if (unchanged) replace(events)
                savedRevision = revision
                wroteAll(events, revision)
                unchanged
            }
        }
    }

    // imported plays slot in by time; aurora's own rows keep their order
    fun addImported(events: List<PlayEvent>): List<PlayEvent> {
        awaitLoaded()
        val added = synchronized(lock) {
            val current = _history.value
            val incoming = events.sortedByDescending { it.timestamp }.take((MAX - current.size).coerceAtLeast(0))
            if (incoming.isEmpty()) return emptyList()
            replace(slotIn(current, incoming))
            incoming
        }
        scope.launch { save() }
        return added
    }

    private fun slotIn(current: List<PlayEvent>, incoming: List<PlayEvent>): List<PlayEvent> {
        val out = ArrayList<PlayEvent>(current.size + incoming.size)
        var i = 0
        var j = 0
        while (i < current.size || j < incoming.size) {
            if (j < incoming.size && (i >= current.size || incoming[j].timestamp > current[i].timestamp)) out += incoming[j++] else out += current[i++]
        }
        return out
    }

    /**
     * Adds the plays of another device, or fails and leaves the history alone. [find] says which of them are new to it.
     * What it added is handed to [undoMerge] to take it back.
     */
    internal suspend fun merge(find: (List<PlayEvent>) -> HistoryAdditions): HistoryAdditions = withContext(Dispatchers.IO) {
        awaitLoaded()
        synchronized(writeLock) {
            val before = _history.value
            val more = find(before)
            if (more.add.isNotEmpty() || more.longer.isNotEmpty()) {
                val longer = java.util.IdentityHashMap<PlayEvent, PlayEvent>().apply { more.longer.forEach { (old, new) -> put(old, new) } }
                rewrite(before, strict = true) { now -> slotIn(if (longer.isEmpty()) now else now.map { longer[it] ?: it }, more.add) }
            }
            more
        }
    }

    /** Plays that were recorded since the merge stay. */
    internal suspend fun undoMerge(more: HistoryAdditions) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            val added = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<PlayEvent, Boolean>()).apply { addAll(more.add) }
            val longer = java.util.IdentityHashMap<PlayEvent, PlayEvent>().apply { more.longer.forEach { (old, new) -> put(new, old) } }
            rewrite(_history.value, strict = false) { now -> now.mapNotNull { if (it in added) null else longer[it] ?: it } }
        }
    }

    // caller holds writeLock. a tick of the playing song never waits for the file, so what it changed goes through [change] again
    private fun rewrite(before: List<PlayEvent>, strict: Boolean, change: (List<PlayEvent>) -> List<PlayEvent>) {
        val next = change(before)
        val written = runCatching { write(file, next) }
        if (strict) written.getOrThrow()
        val current = synchronized(lock) {
            val unchanged = _history.value === before
            replace(if (unchanged) next else change(_history.value))
            if (written.isSuccess) {
                fileHead = next.take(2)
                if (unchanged) { savedRevision = revision; wroteAll(next, revision) }
            }
            unchanged && written.isSuccess
        }
        if (!current) scope.launch { save() }
    }

    fun removeImport(origin: String): List<PlayEvent> {
        awaitLoaded()
        val removed = synchronized(lock) {
            val (gone, kept) = _history.value.partition { it.origin == origin }
            if (gone.isEmpty()) return emptyList()
            replace(kept)
            gone
        }
        scope.launch { save() }
        return removed
    }

    fun totalPlays(): Int = snapshot().count { it.qualifiesAsPlay }
    fun totalMinutes(): Long = snapshot().sumOf { it.listeningMillis } / 60_000

    fun since(millis: Long): List<PlayEvent> = snapshot().filter { it.timestamp >= millis }

    fun topArtists(events: List<PlayEvent>, limit: Int = 20): List<RankedItem> =
        events.filter { it.artistId.isNotBlank() || it.artist.isNotBlank() }
            .groupBy { it.artistId.ifBlank { it.artist } }
            .map { (key, list) -> RankedItem(list.first().artistId, list.first().artist, "${list.size} plays", list.first().artworkUrl, list.size) }
            .sortedByDescending { it.count }.take(limit)

    fun topSongs(events: List<PlayEvent>, limit: Int = 30): List<RankedItem> =
        events.groupBy { it.songId }
            .map { (_, list) -> RankedItem(list.first().songId, list.first().title, "${list.first().artist} · ${list.size} plays", list.first().artworkUrl, list.size) }
            .sortedByDescending { it.count }.take(limit)

    fun topAlbums(events: List<PlayEvent>, limit: Int = 20): List<RankedItem> =
        events.filter { it.albumId.isNotBlank() || it.album.isNotBlank() }
            .groupBy { it.albumId.ifBlank { it.album } }
            .map { (_, list) -> RankedItem(list.first().albumId, list.first().album, "${list.first().artist} · ${list.size} plays", list.first().artworkUrl, list.size) }
            .sortedByDescending { it.count }.take(limit)

    fun playsByHour(events: List<PlayEvent>): IntArray {
        val out = IntArray(24)
        val cal = java.util.Calendar.getInstance()
        for (e in events) { cal.timeInMillis = e.timestamp; out[cal.get(java.util.Calendar.HOUR_OF_DAY)]++ }
        return out
    }

    fun streak(): Pair<Int, Int> {
        val days = snapshot().map { localDay(it.timestamp) }.toSortedSet().toList()
        if (days.isEmpty()) return 0 to 0
        var longest = 1; var run = 1
        for (i in 1 until days.size) {
            if (days[i] == days[i - 1] + 1) { run++; if (run > longest) longest = run } else run = 1
        }
        val today = localDay(System.currentTimeMillis())
        val daySet = days.toHashSet()
        var current = 0
        var d = when { daySet.contains(today) -> today; daySet.contains(today - 1) -> today - 1; else -> Long.MIN_VALUE }
        while (d != Long.MIN_VALUE && daySet.contains(d)) { current++; d-- }
        return current to longest
    }

    private fun localDay(ts: Long): Long {
        val offset = java.util.TimeZone.getDefault().getOffset(ts)
        return (ts + offset) / 86_400_000L
    }

    private fun load(): List<PlayEvent> {
        val saved = readStoreFile(file, ::read)
        fileHead = if (corrected) emptyList() else saved.orEmpty().take(2)
        val recent = readStoreFile(recentFile, ::read).orEmpty()
        // one that doesn't end where the full file starts is left over from before a clear, a restore or another full write
        if (recent.isEmpty() || saved != null && recent.last() != saved.firstOrNull()) return saved.orEmpty()
        // a play still running at the full write is in here twice, its newest state first
        return Events(recent.distinctBy { it.songId to it.timestamp }.toTypedArray(), saved.orEmpty(), if (saved == null) 0 else 1)
    }

    // an earlier start could not read this one, because something held the file or memory ran out, and now it can be read again
    private fun takeBack(old: File) {
        runCatching {
            val before = synchronized(lock) { bulkRevision }
            // the plays since the last full write can hold one of them twice, see load
            val plays = read(old).distinctBy { it.songId to it.timestamp }
            val known = snapshot().mapTo(HashSet()) { it.songId to it.timestamp }
            synchronized(lock) {
                // cleared or replaced in the meantime
                if (bulkRevision != before) return
                addImported(plays.filterNot { (it.songId to it.timestamp) in known })
            }
            save()
            if (synchronized(lock) { revision == savedRevision }) old.delete()
        }
    }

    private fun read(from: File): List<PlayEvent> {
        // pooled while parsing because copy() throws on a gson null.
        // covers saved by older versions lose their server login here, once for all plays of an album
        val strings = gson.getAdapter(String::class.java)
        val pool = HashMap<String, String>()
        val pooling = GsonBuilder().registerTypeAdapter(String::class.java, object : TypeAdapter<String>() {
            override fun read(reader: JsonReader): String? = strings.read(reader)?.let { value ->
                pool.getOrPut(value) { ServerLinks.withoutLogin(value).also { if (it != value) corrected = true } }
            }
            override fun write(out: JsonWriter, value: String?) = strings.write(out, value)
        }).create()
        return from.bufferedReader().use { pooling.fromJson<List<PlayEvent>>(it, EVENTS_TYPE) }?.map(::withoutBrowsePrefix) ?: emptyList()
    }

    // row by row, since a long history as one text doesn't fit in the memory of a phone
    private fun write(target: File, events: List<PlayEvent>) = persist(target) { output ->
        output.bufferedWriter().also { gson.toJson(events, EVENTS_TYPE, it) }.flush()
    }

    // android auto and the library browser used to record their "song_" media ids instead of the song id
    // every string is passed in because copy() throws on a gson null
    private fun withoutBrowsePrefix(event: PlayEvent): PlayEvent =
        if ((event.songId as String?)?.startsWith(BROWSE_PREFIX) == true) event.copy(songId = event.songId.removePrefix(BROWSE_PREFIX),
            title = (event.title as String?).orEmpty(), artist = (event.artist as String?).orEmpty(), album = (event.album as String?).orEmpty(),
            albumId = (event.albumId as String?).orEmpty(), artistId = (event.artistId as String?).orEmpty(),
            artworkUrl = (event.artworkUrl as String?).orEmpty()).also { corrected = true }
        else event

    fun flushNow() = save()

    // each write takes the newest state, so a queued one can't undo a later clear or backup restore
    private fun save() {
        synchronized(writeLock) {
            val (version, events, recent) = synchronized(lock) {
                if (revision == savedRevision) return
                Triple(revision, _history.value, if (bulkRevision > fullRevision) null else recentPlays(_history.value))
            }
            runCatching { write(if (recent == null) file else recentFile, recent ?: events) }
                .onSuccess {
                    if (recent == null) wroteAll(events, version)
                    synchronized(lock) { savedRevision = version }
                }
                .onFailure { AppLog.w("PlayHistory", "The play history could not be saved (${it.javaClass.simpleName})") }
        }
    }

    // what the full file doesn't have yet plus its first row, null when everything is due
    private fun recentPlays(events: List<PlayEvent>): List<PlayEvent>? {
        if (events.size < LARGE || fileHead.isEmpty()) return null
        val count = (0..minOf(MAX_RECENT, events.lastIndex)).firstOrNull { i -> fileHead.any { it === events[i] } } ?: return null
        return events.subList(0, count) + fileHead.first()
    }

    // caller holds writeLock
    private fun wroteAll(events: List<PlayEvent>, version: Long) {
        fullRevision = version
        fileHead = events.take(2)
        recentFile.delete()
    }

    // newest events sit in a short array over a shared base so ticks never copy the whole history
    private class Events(val head: Array<PlayEvent>, val base: List<PlayEvent>, val from: Int) : AbstractList<PlayEvent>(), RandomAccess {
        override val size: Int = head.size + base.size - from
        override fun get(index: Int): PlayEvent {
            if (index < 0 || index >= size) throw IndexOutOfBoundsException("Index $index out of bounds for size $size")
            return if (index < head.size) head[index] else base[from + index - head.size]
        }
    }

    private fun prepend(events: List<PlayEvent>, event: PlayEvent): List<PlayEvent> = when {
        events.size >= MAX || (events is Events && events.head.size >= HEAD_LIMIT) ->
            ArrayList<PlayEvent>(minOf(events.size + 1, MAX)).apply {
                add(event)
                for (i in 0 until minOf(events.size, MAX - 1)) add(events[i])
            }
        events is Events -> Events(Array(events.head.size + 1) { if (it == 0) event else events.head[it - 1] }, events.base, events.from)
        else -> Events(arrayOf(event), randomAccess(events), 0)
    }

    private fun withHead(events: List<PlayEvent>, event: PlayEvent): List<PlayEvent> =
        if (events is Events) Events(events.head.copyOf().also { it[0] = event }, events.base, events.from)
        else Events(arrayOf(event), randomAccess(events), 1)

    private fun randomAccess(events: List<PlayEvent>): List<PlayEvent> = if (events is RandomAccess) events else ArrayList(events)

    companion object {
        const val MAX = 250_000
        private const val BROWSE_PREFIX = "song_"
        private const val HEAD_LIMIT = 64
        private const val LARGE = 2_000
        private const val MAX_RECENT = 256
        private const val QUIET_SAVE_MS = 15_000L
        private const val SAFETY_SAVE_NS = 300_000_000_000L
        private val EVENTS_TYPE = object : TypeToken<List<PlayEvent>>() {}.type
    }
}
