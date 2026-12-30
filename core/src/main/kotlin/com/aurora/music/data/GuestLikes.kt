package com.aurora.music.data

import com.aurora.music.data.copying.Merged
import com.aurora.music.data.copying.PlaylistMerge
import com.aurora.music.data.copying.Written
import com.aurora.music.data.copying.union
import com.aurora.music.model.Song
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class DevicePlaylist(val id: String = "", val name: String? = "", val description: String? = "", val songs: List<Song>? = emptyList(),
    // see SongEdits
    val edited: Map<String, Long>? = null,
    // when the listener last changed the name
    val named: Long? = null,
    // and the description
    val described: Long? = null) {
    val songIds: List<String> get() = songs.orEmpty().map { it.id }
}

// album, artist and playlist likes as kind:id, newest first
private data class DeviceShelf(val liked: List<String>? = emptyList(), val playlists: List<DevicePlaylist>? = emptyList())

// songs liked while signed out of a catalogue, plus what an account its service keeps no library for saves; they stay on this device until an account that can hold them takes them
class GuestLikes(filesDir: File? = null, private val persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) : BackupPart {
    private data class Saved(val songs: Map<String, List<Song>>? = null, val library: Map<String, DeviceShelf>? = null)

    private val file = filesDir?.let { File(it, "guest_likes.json") }
    private val shelfFile = filesDir?.let { File(it, "guest_library.json") }
    private val gson = songGson
    private val lock = Any()
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    // newest first, keyed by the catalogue's ServerType name
    @Volatile private var map: Map<String, List<Song>> = file?.let { saved ->
        readStoreFile(saved) { gson.fromJson<Map<String, List<Song>>>(it.readText(), object : TypeToken<Map<String, List<Song>>>() {}.type)?.named() }
    }.orEmpty()

    @Volatile private var shelves: Map<String, DeviceShelf> = shelfFile?.let { saved ->
        readStoreFile(saved) { gson.fromJson<Map<String, DeviceShelf>>(it.readText(), object : TypeToken<Map<String, DeviceShelf>>() {}.type) }
    }.orEmpty()

    private fun Map<String, List<Song>>.named() = mapValues { (_, songs) -> songs.filter { it.id.isNotBlank() } }

    fun of(type: ServerType): List<Song> = map[type.name].orEmpty()
    fun count(type: ServerType): Int = of(type).size
    fun ids(type: ServerType): Set<String> = of(type).mapTo(LinkedHashSet()) { it.id }
    fun likedCollections(type: ServerType): List<String> = shelves[type.name]?.liked.orEmpty()
    fun playlists(type: ServerType): List<DevicePlaylist> = shelves[type.name]?.playlists.orEmpty()
    fun playlist(type: ServerType, id: String): DevicePlaylist? = playlists(type).firstOrNull { it.id == id }
    // everything an account could take: liked songs, other likes and playlists
    fun pending(type: ServerType): Int = count(type) + likedCollections(type).size + playlists(type).size

    fun add(type: ServerType, song: Song) = edit(type) { list ->
        // the source fills playback in again when it serves the song, so only what describes it is kept
        listOf(song.copy(liked = true, playbackSource = null, playbackCollection = null)) + list.filterNot { it.id == song.id }
    }

    fun remove(type: ServerType, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val gone = ids.toSet()
        edit(type) { list -> list.filterNot { it.id in gone } }
    }

    // a guest source's own like: songs only, since albums, artists and playlists need the account
    suspend fun setStarred(type: ServerType, id: String, starred: Boolean, kind: String, lookup: suspend (String) -> Song?): Boolean {
        if (kind != "song") return false
        if (!starred) { saving { remove(type, listOf(id)) }; return true }
        val song = attempt(null) { lookup(id) } ?: return false
        saving { add(type, song.copy(id = id)) }
        return true
    }

    /** For changes made by a tap: they are on disk when this returns, and the screen doesn't wait for it. */
    suspend fun <T> saving(change: () -> T): T = withContext(Dispatchers.IO) { change() }

    fun setCollectionLiked(type: ServerType, kind: String, id: String, liked: Boolean) = shelf(type) { s ->
        val key = "$kind:$id"
        s.copy(liked = (if (liked) listOf(key) else emptyList()) + s.liked.orEmpty().filterNot { it == key })
    }

    fun createPlaylist(type: ServerType, name: String, songs: List<Song> = emptyList()): String {
        val id = DEVICE_PLAYLIST + UUID.randomUUID().toString().take(8)
        shelf(type) { it.copy(playlists = it.playlists.orEmpty() + DevicePlaylist(id, name.trim(), "", songs.map(::kept).distinctBy { s -> s.id })) }
        return id
    }

    // null deletes the playlist; false when there was none by that id
    fun changePlaylist(type: ServerType, id: String, change: (DevicePlaylist) -> DevicePlaylist?): Boolean {
        if (playlist(type, id) == null) return false
        shelf(type) { s -> s.copy(playlists = s.playlists.orEmpty().mapNotNull { if (it.id == id) change(it)?.notedFrom(it) else it }) }
        return true
    }

    private fun DevicePlaylist.notedFrom(before: DevicePlaylist) = copy(edited = SongEdits.noted(before.edited, before.songIds, songIds),
        named = SongEdits.written(before.named, before.name, name), described = SongEdits.written(before.described, before.description, description))

    fun addToPlaylist(type: ServerType, id: String, songs: List<Song>) =
        changePlaylist(type, id) { p -> p.copy(songs = (p.songs.orEmpty() + songs.map(::kept)).distinctBy { it.id }) }

    // the signed-in account a type's device likes and playlists are waiting for, with how many there are
    suspend fun waitingFor(sessions: List<Session>, canTake: suspend (Session) -> Boolean = { true }): Pair<Session, Int>? = sessions
        .filter { !it.isGuest && it.type.supportsGuest && pending(it.type) > 0 }
        .firstOrNull { canTake(it) }
        ?.let { it to pending(it.type) }

    // oldest first, so the account's likes keep the order they were made in; each one that lands leaves the device
    suspend fun moveTo(target: MediaBackend, pauseMs: Long = MOVE_PAUSE_MS, onPlaylist: suspend (old: String, new: String) -> Unit = { _, _ -> }): Int {
        if (!attempt(false) { target.acceptsLikes() }) return 0
        val type = target.session.type
        var moved = 0
        suspend fun step(landed: Boolean, done: () -> Unit) {
            if (landed) { saving(done); moved++ }
            if (pauseMs > 0) delay(pauseMs)
        }
        for (song in of(type).reversed()) step(attempt(false) { target.setStarred(song.id, true, "song") }) { remove(type, listOf(song.id)) }
        for (key in likedCollections(type).reversed()) {
            val (kind, id) = key.split(':', limit = 2).takeIf { it.size == 2 } ?: continue
            step(attempt(false) { target.setStarred(id, true, kind) }) { setCollectionLiked(type, kind, id, false) }
        }
        for (p in playlists(type)) step(attempt(false) { target.copyOf(p, onPlaylist) }) { changePlaylist(type, p.id) { null } }
        return moved
    }

    // shortcut: a playlist that fails halfway stays here and is made again in full next time, upgrade if partial copies show up
    private suspend fun MediaBackend.copyOf(p: DevicePlaylist, onPlaylist: suspend (String, String) -> Unit): Boolean {
        val id = createPlaylistWithId(p.name.orEmpty().ifBlank { "Playlist" }) ?: return false
        if (!p.description.isNullOrBlank()) updatePlaylist(id, null, p.description)
        if (!p.songs.orEmpty().map { it.id }.chunked(100).all { addToPlaylist(id, it) }) return false
        // a cover that doesn't go through must not bring the whole playlist over a second time
        attempt(Unit) { onPlaylist(p.id, id) }
        return true
    }

    fun discard(type: ServerType) = edit(type) { emptyList() }

    private fun kept(song: Song) = song.copy(playbackSource = null, playbackCollection = null)

    private fun shelf(type: ServerType, change: (DeviceShelf) -> DeviceShelf) {
        synchronized(lock) {
            val next = change(shelves[type.name] ?: DeviceShelf())
            shelves = if (next.liked.isNullOrEmpty() && next.playlists.isNullOrEmpty()) shelves - type.name else shelves + (type.name to next)
            runCatching { save(shelfFile, shelves) }
        }
        _revision.update { it + 1 }
    }

    private fun edit(type: ServerType, change: (List<Song>) -> List<Song>) {
        synchronized(lock) {
            val next = change(of(type))
            map = if (next.isEmpty()) map - type.name else map + (type.name to next)
            runCatching { save(file, map) }
        }
        _revision.update { it + 1 }
    }

    private fun save(to: File?, value: Any) { if (to != null) persist(to, gson.toJson(value).toByteArray(Charsets.UTF_8)) }

    override val backupName = "guest_likes"

    override fun exportBackup(device: LocalCatalog?): String? =
        if (map.isEmpty() && shelves.isEmpty()) null else gson.toJson(Saved(map, shelves))

    override fun restoreBackup(json: String): () -> Boolean = synchronized(lock) {
        val saved = requireNotNull(gson.fromJson(json, Saved::class.java))
        val oldSongs = map
        val oldLibrary = shelves
        val songs = oldSongs + saved.songs.orEmpty().named()
        val library = oldLibrary + saved.library.orEmpty()
        replace(songs, library)
        return { synchronized(lock) { (map === songs && shelves === library).also { if (it) replace(oldSongs, oldLibrary) } } }
    }

    internal class Addition(val likes: Merged<*>, val playlists: Merged<*>, val undo: () -> Boolean)

    /** Adds what another device kept for the same services, and brings the playlists both have up to date. [dry] only counts. Fails without having changed anything. */
    internal fun merge(songs: Map<ServerType, List<Song>>, liked: Map<ServerType, List<String>>, playlists: Map<ServerType, List<DevicePlaylist>>, dry: Boolean): Addition = synchronized(lock) {
        val oldSongs = map
        val oldLibrary = shelves
        val nextSongs = oldSongs.toMutableMap()
        val nextLibrary = oldLibrary.toMutableMap()
        val likes = ArrayList<Merged<*>>()
        val lists = ArrayList<Merged<*>>()
        // newest first, and what this device liked itself stays the newest
        for ((type, more) in songs) union(of(type), more) { it.id }.let { likes += it; if (it.added > 0) nextSongs[type.name] = it.list }
        for (type in liked.keys + playlists.keys) {
            val hearts = union(likedCollections(type), liked[type].orEmpty()) { it }
            val shelf = merging.merge(playlists(type), playlists[type].orEmpty())
            likes += hearts
            lists += shelf
            if (hearts.added > 0 || shelf.changed) nextLibrary[type.name] = DeviceShelf(hearts.list, shelf.list)
        }
        fun sum(all: List<Merged<*>>) = Merged<Any>(emptyList(), all.sumOf { it.added }, all.sumOf { it.same }, all.sumOf { it.grown }, all.sumOf { it.grownSongs }, all.sumOf { it.cutSongs }, all.sumOf { it.renamed }, all.sumOf { it.described })
        if (dry || nextSongs == oldSongs && nextLibrary == oldLibrary) return Addition(sum(likes), sum(lists)) { true }
        replace(nextSongs, nextLibrary)
        Addition(sum(likes), sum(lists)) { synchronized(lock) { (map === nextSongs && shelves === nextLibrary).also { if (it) replace(oldSongs, oldLibrary) } } }
    }

    private val merging = PlaylistMerge<DevicePlaylist>({ it.id }, { it.songIds }, { it.edited },
        Written({ it.name.orEmpty() }, { it.named }) { p, name, at -> p.copy(name = name, named = at) },
        Written({ it.description.orEmpty() }, { it.described }) { p, text, at -> p.copy(description = text, described = at) }) { mine, theirs, ids, edited ->
        val songs = (theirs.songs.orEmpty() + mine.songs.orEmpty()).associateBy { it.id }
        mine.copy(songs = ids.mapNotNull(songs::get), edited = edited)
    }

    // both files or neither
    private fun replace(songs: Map<String, List<Song>>, library: Map<String, DeviceShelf>) {
        save(file, songs)
        try { save(shelfFile, library) } catch (e: Exception) {
            runCatching { save(file, map) }.onFailure(e::addSuppressed)
            throw e
        }
        map = songs
        shelves = library
        _revision.update { it + 1 }
    }

    companion object {
        // spaces account writes out so a long list doesn't trip the service's request limit
        const val MOVE_PAUSE_MS = 300L
        const val DEVICE_PLAYLIST = "device-pl-"
    }
}
