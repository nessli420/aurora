package com.aurora.music.data

import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.model.Song
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// fields nullable-safe for gson forward compat
data class LocalPlaylist(
    val id: String = "",
    val title: String? = "",
    val subtitle: String? = "",
    val trackIds: List<String>? = emptyList(),
    val foreign: List<SavedTrack>? = null,
    // what made it, for the ones the listener didn't build by hand
    val origin: String? = null,
    // the library it was made in, whose list shows it with songs of any source
    val home: String? = null,
    // see SongEdits
    val edited: Map<String, Long>? = null,
    // when the listener last changed the title
    val named: Long? = null,
    // and the description
    val described: Long? = null,
)

const val LOCAL_PLAYLIST_PREFIX = "local-pl-"
const val ORIGIN_MIX = "mix"

private data class LocalState(
    val playlists: List<LocalPlaylist>? = emptyList(),
    val likedIds: List<String>? = emptyList(),
    // what the on-device ids above stand for
    val files: Map<String, LocalFile>? = null,
)

class LocalStore(filesDir: File, persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) {
    private val file = File(filesDir, "local_store.json")
    private val writer = StoreWriter(file, persist) { json(state) }
    private val gson = ServerLinks.gson
    private val lock = Any()
    private var revision = 0L
    // the list of on-device songs the ids were last looked up in, and whether more ids came since
    @Volatile private var followed: List<Song>? = null
    @Volatile private var unfollowed = true

    class BackupRollback internal constructor(internal val previous: String, internal val revision: Long)

    @Volatile private var state: LocalState = load()

    private fun load(): LocalState =
        readStoreFile(file) { gson.fromJson<LocalState>(it.readText(), object : TypeToken<LocalState>() {}.type) } ?: LocalState()

    private fun json(state: LocalState) = gson.toJson(state).toByteArray(Charsets.UTF_8)

    private fun persist() {
        revision++
        unfollowed = true
        writer.changed()
    }

    fun flushNow(): Boolean = writer.flushNow()

    // songs that other sources lent to a playlist carry their account in the id
    private fun LocalState.deviceIds(): Set<String> = (likedIds.orEmpty().asSequence() + playlists.orEmpty().asSequence().flatMap { it.trackIds.orEmpty() })
        .filterTo(LinkedHashSet()) { MERGE_NAMESPACE_SEP !in it }

    // a song that was taken out is still known by its file, or another device couldn't tell which one it was
    private fun LocalState.knownIds(): Set<String> = playlists.orEmpty().flatMapTo(LinkedHashSet(deviceIds())) { p -> p.edited.orEmpty().keys.filter { MERGE_NAMESPACE_SEP !in it } }

    val holdsDeviceSongs: Boolean get() = state.deviceIds().isNotEmpty()

    fun follows(library: LocalCatalog): Boolean = library.songs.let { it.isEmpty() || it === followed && !unfollowed }

    /**
     * Likes and playlists stay with their files when those get other ids: after the phone rebuilt its media index, in a
     * folder that moved, or when a backup lands on another device.
     */
    fun follow(library: LocalCatalog) {
        if (follows(library)) return
        val songs = library.songs
        while (true) {
            val before = state
            val next = before.following(songs, songs === followed)
            // worked out without the lock, so a tap on a heart never waits for a big library
            synchronized(lock) {
                if (state === before) {
                    followed = songs
                    unfollowed = false
                    // not a change of the listener's, so a restore that fails can still be taken back
                    if (next != before) { state = next; writer.changed() }
                    return
                }
            }
        }
    }

    private fun LocalState.following(songs: List<Song>, known: Boolean): LocalState {
        val used = knownIds()
        val saved = files.orEmpty().filterKeys { it in used }
        val moved = if (known) emptyMap() else LocalFiles.moved(saved, songs)
        fun now(id: String) = moved[id] ?: id
        val ids = used.mapTo(HashSet(), ::now)
        val here = songs.filter { it.id in ids }.associateBy { it.id }
        val current = LinkedHashMap<String, LocalFile>()
        for (id in used) (here[now(id)]?.let { LocalFiles.of(it, saved[id]) } ?: saved[id])?.let { current[now(id)] = it }
        val next = copy(files = current.ifEmpty { null })
        return if (moved.isEmpty()) next else next.copy(likedIds = likedIds?.map(::now)?.distinct(),
            playlists = playlists?.map { it.copy(trackIds = it.trackIds?.map(::now)?.distinct(), edited = SongEdits.renamed(it.edited, ::now)) })
    }

    fun playlists(): List<LocalPlaylist> = state.playlists.orEmpty()
    fun playlist(id: String): LocalPlaylist? = state.playlists.orEmpty().firstOrNull { it.id == id }

    fun createPlaylist(name: String): String = synchronized(lock) {
        val id = LOCAL_PLAYLIST_PREFIX + UUID.randomUUID().toString().take(8)
        state = state.copy(playlists = state.playlists.orEmpty() + LocalPlaylist(id, name, "", emptyList()))
        persist()
        id
    }

    fun updatePlaylist(id: String, name: String?, subtitle: String?) = synchronized(lock) {
        state = state.copy(playlists = state.playlists.orEmpty().map {
            if (it.id == id) it.copy(title = name ?: it.title, subtitle = subtitle ?: it.subtitle,
                named = SongEdits.written(it.named, it.title, name ?: it.title), described = SongEdits.written(it.described, it.subtitle, subtitle ?: it.subtitle)) else it
        })
        persist()
    }

    fun setOrigin(id: String, origin: String, home: String? = null) = synchronized(lock) {
        state = state.copy(playlists = state.playlists.orEmpty().map { if (it.id == id) it.copy(origin = origin, home = home) else it })
        persist()
    }

    fun deletePlaylist(id: String) = synchronized(lock) {
        state = state.copy(playlists = state.playlists.orEmpty().filterNot { it.id == id })
        persist()
    }

    fun addTracks(id: String, trackIds: List<String>, foreign: List<SavedTrack> = emptyList()) = synchronized(lock) {
        val added = foreign.map { it.id }.toSet()
        state = state.copy(playlists = state.playlists.orEmpty().map {
            if (it.id == id) it.withSongs((it.trackIds.orEmpty() + trackIds).distinct()).copy(
                foreign = it.foreign.orEmpty().filterNot { t -> t.id in added } + foreign) else it
        })
        persist()
    }

    fun removeTracks(id: String, trackIds: List<String>) = synchronized(lock) {
        val drop = trackIds.toSet()
        state = state.copy(playlists = state.playlists.orEmpty().map {
            if (it.id == id) it.withSongs(it.trackIds.orEmpty().filterNot { t -> t in drop }).copy(
                foreign = it.foreign?.filterNot { t -> t.id in drop }) else it
        })
        persist()
    }

    private fun LocalPlaylist.withSongs(ids: List<String>) = copy(trackIds = ids, edited = SongEdits.noted(edited, trackIds.orEmpty(), ids))

    /**
     * A new Plex token makes another account, and songs the old one lent to a playlist would drop out along with it. They
     * move to the account that is on the same server now. [accounts] are all of them, the last used one last.
     */
    fun adoptSongs(accounts: List<Session>) {
        val plex = accounts.filter { it.type == ServerType.PLEX }.ifEmpty { return }
        val known = accounts.map(::mergeNamespace).toSet()
        synchronized(lock) {
            val playlists = state.playlists.orEmpty().map { playlist ->
                val moved = HashMap<String, SavedTrack>()
                for (track in playlist.foreign.orEmpty()) {
                    val id = track.id ?: continue
                    val gone = id.substringBefore(MERGE_NAMESPACE_SEP, "").takeIf { it.isNotEmpty() && it !in known } ?: continue
                    val heir = ServerLinks.accountsFor(track.streamUrl.orEmpty(), plex).lastOrNull() ?: continue
                    fun own(id: String?) = id.orEmpty().removePrefix("$gone$MERGE_NAMESPACE_SEP")
                    fun renamed(id: String?) = own(id).let { if (it.isEmpty()) it else "${mergeNamespace(heir)}$MERGE_NAMESPACE_SEP$it" }
                    moved[id] = track.copy(id = renamed(id), albumId = renamed(track.albumId), artistId = renamed(track.artistId),
                        playbackSource = PlaybackSourceIdentity.fromSession(heir, own(track.albumId)))
                }
                if (moved.isEmpty()) playlist else playlist.copy(trackIds = playlist.trackIds.orEmpty().map { moved[it]?.id ?: it }.distinct(),
                    foreign = playlist.foreign.orEmpty().map { moved[it.id] ?: it }.distinctBy { it.id },
                    edited = SongEdits.renamed(playlist.edited) { moved[it]?.id ?: it })
            }
            if (playlists == state.playlists.orEmpty()) return
            state = state.copy(playlists = playlists)
            persist()
        }
    }

    fun exportJson(): String = gson.toJson(state)
    fun importJson(json: String) = synchronized(lock) {
        runCatching { gson.fromJson(json, LocalState::class.java) }.getOrNull()?.let {
            state = it; persist()
        }
    }

    suspend fun restoreBackupJson(json: String) {
        replaceBackupJson(json)
    }

    suspend fun replaceBackupJson(json: String): BackupRollback = withContext(Dispatchers.IO) {
        val restored = requireNotNull(gson.fromJson(json, LocalState::class.java)) { "Local library is missing." }
        synchronized(lock) {
            val previous = gson.toJson(state)
            replace(restored)
            BackupRollback(previous, revision)
        }
    }

    internal class Addition(val playlists: List<LocalPlaylist>, val likedIds: List<String>, val files: Map<String, LocalFile>)

    /** Changes the likes and playlists in one step, or fails and leaves them alone. Null when there was nothing to change. */
    internal suspend fun merge(change: (List<LocalPlaylist>, List<String>) -> Addition?): BackupRollback? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val more = change(state.playlists.orEmpty(), state.likedIds.orEmpty()) ?: return@withContext null
            val previous = gson.toJson(state)
            replace(state.copy(playlists = more.playlists, likedIds = more.likedIds, files = (more.files + state.files.orEmpty()).ifEmpty { null }))
            BackupRollback(previous, revision)
        }
    }

    /** What the on-device ids in here stand for, as it was last looked up. */
    internal fun savedFiles(): Map<String, LocalFile> = state.files.orEmpty()

    suspend fun rollbackBackup(token: BackupRollback): Boolean = withContext(Dispatchers.IO) {
        val previous = requireNotNull(gson.fromJson(token.previous, LocalState::class.java))
        synchronized(lock) {
            if (revision != token.revision) {
                writer.replace(json(state))
                false
            } else {
                replace(previous)
                true
            }
        }
    }

    private fun replace(next: LocalState) {
        writer.replace(json(next))
        followed = null
        unfollowed = true
        state = next
        revision++
    }

    fun likedIds(): Set<String> = state.likedIds.orEmpty().toSet()

    fun setLiked(id: String, liked: Boolean): Boolean = synchronized(lock) {
        val cur = state.likedIds.orEmpty()
        val next = if (liked) (cur + id).distinct() else cur.filterNot { it == id }
        state = state.copy(likedIds = next)
        persist()
        true
    }
}
