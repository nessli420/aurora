package com.aurora.music.data

import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// the file behind an on-device id, which is only a row number or a hash of the path and means another song on another device
data class LocalFile(val path: String? = "", val title: String? = "", val artist: String? = "", val durationSec: Int = 0)

/** A song saved earlier, as its source has it now. One that is no longer on this device can't be played. */
suspend fun MusicRepository.songNow(saved: Song, device: LocalCatalog): Song {
    val id = device.idNow(saved)
    return songFor(id) ?: if (id == saved.id) saved else saved.copy(streamUrl = "")
}

// on another device, or after a rescan, the id of an on-device song can be another song's
internal suspend fun LocalCatalog.idNow(saved: Song): String {
    if (saved.playbackSource?.source != RuleSource.LOCAL_FILE) return saved.id
    ensureLoaded()
    val id = stripMergeNamespace(saved.id)
    val moved = withContext(Dispatchers.Default) { LocalFiles.moved(mapOf(id to LocalFiles.of(saved)), songs) }
    return saved.id.removeSuffix(id) + (moved[id] ?: id)
}

internal object LocalFiles {
    // a file that is gone while its id belongs to another song waits under a name no song has
    private const val MISSING = "local-missing-"
    private const val UNKNOWN_ARTIST = "Unknown Artist"

    fun of(song: Song) = LocalFile(song.path, song.title, song.artist, song.durationSec)

    /** The ids of [files] that changed, old to new. A file that isn't there keeps its id: the card it is on may be out. */
    fun moved(files: Map<String, LocalFile>, songs: List<Song>): Map<String, String> {
        val byId = songs.filter { it.id in files }.associateBy { it.id }
        val lost = files.filter { (id, file) -> byId[id].let { it == null || path(it.path).isEmpty() || path(it.path) != path(file.path) } }
        if (lost.isEmpty()) return emptyMap()
        val paths = lost.values.mapTo(HashSet()) { path(it.path) } - ""
        val byPath = if (paths.isEmpty()) emptyMap() else songs.filter { path(it.path) in paths }.groupBy { path(it.path) }
        val lengths = lost.values.filter { it.durationSec > 0 }
            .flatMapTo(HashSet()) { it.durationSec - TrackMatch.DURATION_TOLERANCE_SEC..it.durationSec + TrackMatch.DURATION_TOLERANCE_SEC }
        // a copy that is in the same lists doesn't stand in for the lost one
        val byTitle = songs.filter { it.durationSec in lengths && (it.id !in files || it.id in lost) }.groupBy { TrackMatch.identity(it.title) }
        return lost.mapNotNull { (id, file) ->
            val here = byId[id]
            val found = atPath(byPath[path(file.path)].orEmpty(), file)
                ?: here?.takeIf { sameTitle(it, file) && sameArtist(it, file) && maybeSameLength(it, file) }
                ?: elsewhere(byTitle[TrackMatch.identity(file.title.orEmpty())].orEmpty(), file)
                // renamed and retagged in one go
                ?: here?.takeIf { it.durationSec > 0 && abs(it.durationSec - file.durationSec) <= 1 }
            val now = found?.id ?: if (here == null) id else MISSING + UUID.randomUUID()
            if (now == id) null else id to now
        }.toMap()
    }

    // the songs a cue sheet cuts out of one file all have its path
    private fun atPath(songs: List<Song>, file: LocalFile): Song? =
        songs.filter { sameTitle(it, file) && maybeSameLength(it, file) }.minByOrNull { abs(it.durationSec - file.durationSec) }
            ?: songs.singleOrNull()?.takeIf { sameTitle(it, file) || maybeSameLength(it, file) }

    // "Track 01" of an unknown artist exists in every other folder, so such a file has to keep its name and exact length
    private fun elsewhere(songs: List<Song>, file: LocalFile): Song? {
        val known = file.artist.orEmpty().let { it.isNotBlank() && it != UNKNOWN_ARTIST }
        return songs.filter {
            sameTitle(it, file) && if (known) sameArtist(it, file) && maybeSameLength(it, file)
            else name(it.path) == name(file.path) && abs(it.durationSec - file.durationSec) <= 1
        }.maxWithOrNull(compareBy<Song>({ LocalCatalogIndex.sharedTail(it.path, file.path.orEmpty()) }, { -abs(it.durationSec - file.durationSec) }))
    }

    private fun maybeSameLength(song: Song, file: LocalFile) =
        song.durationSec <= 0 || file.durationSec <= 0 || abs(song.durationSec - file.durationSec) <= TrackMatch.DURATION_TOLERANCE_SEC
    private fun sameTitle(song: Song, file: LocalFile) = file.title.orEmpty().isNotBlank() && TrackMatch.identity(song.title) == TrackMatch.identity(file.title.orEmpty())

    private fun sameArtist(song: Song, file: LocalFile) = TrackMatch.identity(song.artist) == TrackMatch.identity(file.artist.orEmpty())

    private fun path(path: String?) = path.orEmpty().replace('\\', '/').lowercase(Locale.ROOT)
    private fun name(path: String?) = path(path).substringAfterLast('/')
}
