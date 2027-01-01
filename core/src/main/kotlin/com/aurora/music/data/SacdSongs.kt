package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.playback.sacd.SacdDisc

// one track of a sacd image, named in the address of the image
data class SacdLink(val source: String, val track: Int) {
    val url: String get() = "$source#sacd=$track"

    companion object {
        private val FRAGMENT = Regex("#sacd=(\\d{1,3})$")

        fun of(url: String): SacdLink? {
            if ('#' !in url) return null
            val match = FRAGMENT.find(url) ?: return null
            return SacdLink(url.substring(0, match.range.first), match.groupValues[1].toInt())
        }
    }
}

/** The file that [url] plays from, also when it is only a part of it. */
fun wholeFile(url: String): String = SacdLink.of(url)?.source ?: CueClip.source(url)

/** Whether a song shares its file with others, so that the file's own tags belong to none of them. */
fun isPartOfFile(url: String): Boolean = CueClip.of(url) != null || SacdLink.of(url) != null

/** The tracks of an image as both apps list them; [name] is its file name, for a disc that doesn't say what it is called. */
fun SacdDisc.songs(id: String, name: String, url: (Int) -> String): List<Song> {
    val title = album.ifBlank { name.substringBeforeLast('.') }
    return tracks.map { track ->
        Song(id = "$id-${track.number}", title = track.title, artist = track.artist.ifBlank { "Unknown Artist" }, album = title, albumId = id,
            artworkUrl = "", durationSec = (track.frames + 74) / 75, streamUrl = url(track.number), suffix = "iso",
            sampleRateHz = 2_822_400, bitDepth = 1, bitrateKbps = 5_644)
    }
}
