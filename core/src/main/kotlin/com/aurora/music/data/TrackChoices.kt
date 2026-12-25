package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

// the recording a matched track plays: a youtube video, or a soundcloud track when [soundcloudId] is set
data class MatchChoice(val videoId: String = "", val title: String = "", val artist: String = "", val durationSec: Int = 0, val soundcloudId: String = "") {
    val youtubeId: String? get() = videoId.takeIf { it.isNotBlank() && soundcloudId.isBlank() }
    val soundcloudTrack: String? get() = soundcloudId.takeIf { it.isNotBlank() }
}

// what the listener decided for single tracks: the video a matched track plays, and the songs a playlist leaves out
class TrackChoices(dir: File, persist: (File, ByteArray) -> Unit = ::persistBackupFileAtomically) : BackupPart {
    private data class Saved(val matches: Map<String, MatchChoice>? = emptyMap(), val hidden: Map<String, List<String>>? = emptyMap())

    private val file = File(dir, "track_choices.json")
    private val writer = StoreWriter(file, persist) { json(_matches.value, _hidden.value) }
    private val gson = Gson()
    private val lock = Any()
    private val saved = readStoreFile(file) { gson.fromJson(it.readText(), Saved::class.java) } ?: Saved()
    private val _matches = MutableStateFlow(saved.matches.orEmpty())
    private val _hidden = MutableStateFlow(saved.hidden.orEmpty().mapValues { it.value.toSet() })
    val matches: StateFlow<Map<String, MatchChoice>> = _matches.asStateFlow()
    val hidden: StateFlow<Map<String, Set<String>>> = _hidden.asStateFlow()

    fun matchFor(key: String): MatchChoice? = _matches.value[key]

    fun setMatch(key: String, choice: MatchChoice?) = synchronized(lock) {
        _matches.value = if (choice == null) _matches.value - key else _matches.value + (key to choice)
        writer.changed()
    }

    fun hiddenIn(kind: String, id: String): Set<String> = _hidden.value[collectionKey(kind, id)].orEmpty()

    fun isHidden(kind: String, id: String, songId: String): Boolean = stripMergeNamespace(songId) in hiddenIn(kind, id)

    fun setHidden(kind: String, id: String, songId: String, hide: Boolean) = synchronized(lock) {
        val key = collectionKey(kind, id)
        val songs = hiddenIn(kind, id).let { if (hide) it + stripMergeNamespace(songId) else it - stripMergeNamespace(songId) }
        _hidden.value = if (songs.isEmpty()) _hidden.value - key else _hidden.value + (key to songs)
        writer.changed()
    }

    // the songs a collection plays; the one the listener picked plays even when hidden
    fun visible(kind: String, id: String, songs: List<Song>, picked: Song? = null): List<Song> {
        val hidden = hiddenIn(kind, id).takeIf { it.isNotEmpty() } ?: return songs
        return songs.filter { it === picked || stripMergeNamespace(it.id) !in hidden }
    }

    fun flushNow(): Boolean = writer.flushNow()

    private fun json(matches: Map<String, MatchChoice>, hidden: Map<String, Set<String>>) =
        gson.toJson(Saved(matches, hidden.mapValues { it.value.sorted() })).toByteArray(Charsets.UTF_8)

    override val backupName = "track_choices"

    // hidden files of this device stay out: on another one their ids would hide other songs
    override fun exportBackup(device: LocalCatalog?): String? {
        val hidden = _hidden.value.mapValues { (key, songs) ->
            if (LOCAL_PLAYLIST_PREFIX in key) songs.filterNot { onDevice(it, device) }.toSet() else songs
        }.filterValues { it.isNotEmpty() }
        return if (_matches.value.isEmpty() && hidden.isEmpty()) null else String(json(_matches.value, hidden), Charsets.UTF_8)
    }

    override fun restoreBackup(json: String): () -> Boolean = synchronized(lock) {
        val saved = requireNotNull(gson.fromJson(json, Saved::class.java))
        val oldMatches = _matches.value
        val oldHidden = _hidden.value
        val matches = oldMatches + saved.matches.orEmpty()
        val hidden = oldHidden + saved.hidden.orEmpty().mapValues { (key, songs) -> oldHidden[key].orEmpty() + songs }
        replace(matches, hidden)
        return { synchronized(lock) { (_matches.value == matches && _hidden.value == hidden).also { if (it) replace(oldMatches, oldHidden) } } }
    }

    internal class Addition(val matches: Int, val sameMatches: Int, val hidden: Int, val sameHidden: Int, val undo: () -> Boolean)

    /** Adds the choices of another device; what was chosen here stays. [dry] only counts. */
    internal fun merge(matches: Map<String, MatchChoice>, hidden: Map<String, List<String>>, dry: Boolean): Addition = synchronized(lock) {
        val oldMatches = _matches.value
        val oldHidden = _hidden.value
        val freshMatches = matches - oldMatches.keys
        val freshHidden = hidden.mapValues { (key, songs) -> songs.toSet() - oldHidden[key].orEmpty() }.filterValues { it.isNotEmpty() }
        val count = freshHidden.values.sumOf { it.size }
        val same = hidden.values.sumOf { it.toSet().size } - count
        if (dry || freshMatches.isEmpty() && freshHidden.isEmpty()) return Addition(freshMatches.size, matches.size - freshMatches.size, count, same) { true }
        val nextMatches = oldMatches + freshMatches
        val nextHidden = oldHidden + freshHidden.mapValues { (key, songs) -> oldHidden[key].orEmpty() + songs }
        replace(nextMatches, nextHidden)
        Addition(freshMatches.size, matches.size - freshMatches.size, count, same) {
            synchronized(lock) { (_matches.value == nextMatches && _hidden.value == nextHidden).also { if (it) replace(oldMatches, oldHidden) } }
        }
    }

    private fun replace(matches: Map<String, MatchChoice>, hidden: Map<String, Set<String>>) {
        writer.replace(json(matches, hidden))
        _matches.value = matches
        _hidden.value = hidden
    }

    companion object {
        fun collectionKey(kind: String, id: String) = "$kind:${stripMergeNamespace(id)}"

        // a track without its own audio plays a youtube search: aurora-yt://<key>?q=..; a direct video is aurora-yt://video/<id>
        fun matchKey(streamUrl: String): String? {
            if (!streamUrl.startsWith("aurora-yt://")) return null
            val key = streamUrl.removePrefix("aurora-yt://").substringBefore('?').substringBefore('/')
            return key.takeIf { it.isNotBlank() && it != "video" && "q=" in streamUrl }
        }
    }
}
