package com.aurora.music.data.copying

import com.aurora.music.data.LocalCatalogIndex
import com.aurora.music.data.LocalFile
import com.aurora.music.data.LocalFiles
import com.aurora.music.data.sha256Hex
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import java.util.Locale
import kotlin.math.abs

/**
 * Finds the file on this device that a song on another one stands for. Ids and full paths differ between devices, so it
 * goes by title, artist and length, and by the file name where the tags say too little. [waiting] are songs of an earlier
 * copy whose file is still missing here, by the id they wait under.
 */
internal class CopyMatcher(songs: List<Song>, waiting: Map<String, LocalFile> = emptyMap()) {
    private val all = songs + waiting.map { (id, f) -> Song(id, f.title.orEmpty(), f.artist.orEmpty(), "", "", f.durationSec, path = f.path.orEmpty()) }
    private val byTitle by lazy { all.groupBy { TrackMatch.identity(it.title) } }
    private val byName by lazy { all.filter { it.path.isNotBlank() }.groupBy { name(it.path) } }
    private val found = HashMap<List<Any>, Song?>()

    fun find(wanted: CopiedSong): Song? = found.getOrPut(listOf(wanted.title, wanted.artist, wanted.album, wanted.durationSec, wanted.path)) { search(wanted) }

    private fun search(wanted: CopiedSong): Song? {
        val known = known(wanted.artist)
        val artist = TrackMatch.identity(wanted.artist)
        val file = name(wanted.path)
        val titled = if (wanted.title.isBlank()) emptyList() else byTitle[TrackMatch.identity(wanted.title)].orEmpty().filter {
            // "Track 01" of an unknown artist is in every other folder, so there the file has to be the same too
            if (known) TrackMatch.identity(it.artist) == artist && sameLength(it, wanted, TrackMatch.DURATION_TOLERANCE_SEC, file)
            else !known(it.artist) && file.isNotEmpty() && name(it.path) == file && sameLength(it, wanted, 1, file)
        }
        // the same file with other tags: its name, its folder and its length to the second
        return best(titled, wanted) ?: best(if (file.isEmpty()) emptyList() else byName[file].orEmpty().filter {
            it.durationSec > 0 && wanted.durationSec > 0 && abs(it.durationSec - wanted.durationSec) <= 1 && LocalCatalogIndex.sharedTail(it.path, wanted.path) >= 2
        }, wanted)
    }

    private fun best(songs: List<Song>, wanted: CopiedSong): Song? {
        if (songs.size < 2) return songs.firstOrNull()
        val album = TrackMatch.identity(wanted.album)
        return songs.maxWithOrNull(compareBy<Song>({ album.isNotEmpty() && TrackMatch.identity(it.album) == album },
            { LocalCatalogIndex.sharedTail(it.path, wanted.path) }, { -abs(it.durationSec - wanted.durationSec) }, { it.id }))
    }

    private fun sameLength(song: Song, wanted: CopiedSong, tolerance: Int, file: String) =
        if (song.durationSec > 0 && wanted.durationSec > 0) abs(song.durationSec - wanted.durationSec) <= tolerance
        else file.isNotEmpty() && name(song.path) == file

    companion object {
        private fun known(artist: String) = artist.isNotBlank() && artist != "Unknown Artist" && artist != "<unknown>"
        private fun name(path: String) = path.replace('\\', '/').substringAfterLast('/').lowercase(Locale.ROOT)

        /** The last folders of [path], enough to tell two files of one name apart. */
        fun tail(path: String): String = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }.takeLast(3).joinToString("/")

        /** The id a song waits under for its file, the same one every time it is copied. */
        fun missingId(song: CopiedSong): String = LocalFiles.MISSING +
            sha256Hex(listOf(TrackMatch.identity(song.title), TrackMatch.identity(song.artist), song.durationSec.toString(), name(song.path)).joinToString("\u0000")).take(24)
    }
}
