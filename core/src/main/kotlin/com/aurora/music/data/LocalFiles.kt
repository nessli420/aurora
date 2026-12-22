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
data class LocalFile(
    val path: String? = "",
    val title: String? = "",
    val artist: String? = "",
    val durationSec: Int = 0,
    // where the file was that this one, found elsewhere, stands in for
    val insteadOf: String? = null,
)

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
    // asked for every song of a mix, and the search goes through the whole library
    if (saved.path.isNotEmpty() && song(id)?.path == saved.path) return saved.id
    val moved = withContext(Dispatchers.Default) { LocalFiles.moved(mapOf(id to LocalFiles.of(saved)), songs) }
    return saved.id.removeSuffix(id) + (moved[id] ?: id)
}

internal object LocalFiles {
    // a file that is gone while its id belongs to another song waits under a name no song has
    private const val MISSING = "local-missing-"
    private const val UNKNOWN_ARTIST = "Unknown Artist"

    fun of(song: Song) = LocalFile(song.path, song.title, song.artist, song.durationSec)

    /** What is saved about [song], which is what became of [before]. */
    fun of(song: Song, before: LocalFile?): LocalFile {
        val meant = before?.insteadOf ?: before?.path
        return of(song).copy(insteadOf = meant?.takeIf { it.isNotEmpty() && path(it) != path(song.path) })
    }

    /** The ids of [files] that changed, old to new. A file that isn't there keeps its id: the card it is on may be out. */
    fun moved(files: Map<String, LocalFile>, songs: List<Song>): Map<String, String> {
        val byId = songs.filter { it.id in files }.associateBy { it.id }
        val lost = files.filter { (id, file) -> file.insteadOf != null || byId[id]?.let { inPlace(it, file) } != true }
        if (lost.isEmpty()) return emptyMap()
        val paths = lost.values.flatMapTo(HashSet()) { listOf(path(it.path), path(it.insteadOf)) } - ""
        val byPath = if (paths.isEmpty()) emptyMap() else songs.filter { path(it.path) in paths }.groupBy { path(it.path) }
        val found = HashMap<String, Song>()
        for ((id, file) in lost) {
            val here = byId[id]
            // the file that was meant goes before the copy that stood in for it
            val song = byPath[path(file.insteadOf)]?.firstOrNull { same(it, file) } ?: here?.takeIf { inPlace(it, file) }
                ?: atPath(byPath[path(file.path)].orEmpty(), file) ?: here?.takeIf { same(it, file) }
            if (song != null) found[id] = song
        }
        val rest = lost - found.keys
        if (rest.isNotEmpty()) {
            val lengths = rest.values.filter { it.durationSec > 0 }
                .flatMapTo(HashSet()) { it.durationSec - TrackMatch.DURATION_TOLERANCE_SEC..it.durationSec + TrackMatch.DURATION_TOLERANCE_SEC }
            // a copy stands in for one file, and not when it is in the same lists itself
            val taken = found.values.mapTo(HashSet()) { it.id }.apply { addAll(files.keys - lost.keys) }
            val byTitle = songs.filter { it.durationSec in lengths && it.id !in taken }.groupBy { TrackMatch.identity(it.title) }
            // one id that is another song's now says that all of them were given out anew
            val renumbered = lost.any { (id, file) ->
                byId[id]?.let { !inPlace(it, file) && if (id in found) it !== found[id] else abs(it.durationSec - file.durationSec) > 1 } == true
            }
            for ((id, file) in rest) {
                val song = elsewhere(byTitle[TrackMatch.identity(file.title.orEmpty())].orEmpty().filter { it.id !in taken }, file)
                    // renamed and retagged in one go
                    ?: byId[id]?.takeIf { !renumbered && it.id !in taken && it.durationSec > 0 && abs(it.durationSec - file.durationSec) <= 1 }
                    ?: continue
                found[id] = song
                taken += song.id
            }
        }
        return lost.keys.mapNotNull { id ->
            val now = found[id]?.id ?: if (id in byId) MISSING + UUID.randomUUID() else id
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
            if (known) same(it, file) else abs(it.durationSec - file.durationSec) <= 1 && name(it.path) == name(file.path) && sameTitle(it, file)
        }.maxWithOrNull(compareBy<Song>({ LocalCatalogIndex.sharedTail(it.path, file.path.orEmpty()) }, { -abs(it.durationSec - file.durationSec) }))
    }

    private fun inPlace(song: Song, file: LocalFile) = path(song.path).let { it.isNotEmpty() && it == path(file.path) }

    private fun same(song: Song, file: LocalFile) = maybeSameLength(song, file) && sameTitle(song, file) && sameArtist(song, file)

    private fun maybeSameLength(song: Song, file: LocalFile) =
        song.durationSec <= 0 || file.durationSec <= 0 || abs(song.durationSec - file.durationSec) <= TrackMatch.DURATION_TOLERANCE_SEC
    private fun sameTitle(song: Song, file: LocalFile) = file.title.orEmpty().isNotBlank() && TrackMatch.identity(song.title) == TrackMatch.identity(file.title.orEmpty())

    private fun sameArtist(song: Song, file: LocalFile) = TrackMatch.identity(song.artist) == TrackMatch.identity(file.artist.orEmpty())

    private fun path(path: String?) = path.orEmpty().replace('\\', '/').lowercase(Locale.ROOT)
    private fun name(path: String?) = path(path).substringAfterLast('/')
}
