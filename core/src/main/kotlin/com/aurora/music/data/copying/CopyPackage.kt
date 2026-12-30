package com.aurora.music.data.copying

import com.aurora.music.data.CopiedCover
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.DevicePlaylist
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.MatchChoice
import com.aurora.music.data.Pin
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ServerType
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.model.Song

/** What one aurora can copy to another, each with its own switch. The key is what both devices call it. */
enum class CopyPart(val key: String) {
    PLAYLISTS("playlists"), LIKES("likes"), HISTORY("history"), DETAILS("details"),
    HIDDEN("hidden"), MATCHES("matches"), PRESETS("presets"), PINS("pins");

    companion object {
        fun of(key: String): CopyPart? = entries.firstOrNull { it.key == key }
    }
}

/** Why a copy did not happen, by a code the page has its own words for. */
class CopyException(val code: String, cause: Throwable? = null) : Exception(code, cause) {
    companion object {
        const val BAD_DATA = "copy_bad_data"
        const val NEWER = "copy_newer"
        const val TOO_LARGE = "copy_too_large"
        const val STORAGE_FULL = "copy_storage_full"
        const val FAILED = "copy_failed"
    }
}

/** A song that is a file on the device it was copied from. Its id there means nothing here, so this is what it is found by. */
data class CopiedSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSec: Int = 0,
    // the last folders and the file name; the rest would only tell how that device is set up
    val path: String = "",
)

/** [own]: the song is a file on the sending device. */
class CopiedPlay(val event: PlayEvent, val own: Boolean)
class CopiedDetail(val play: DetailedPlay, val own: Boolean)
class CopiedHidden(val song: HiddenSong, val own: Boolean)

/** Everything one copy holds, read and checked. */
class CopyPackage(
    val from: String,
    val parts: Set<CopyPart>,
    val songs: Map<String, CopiedSong> = emptyMap(),
    val playlists: List<LocalPlaylist> = emptyList(),
    val smartPlaylists: List<SmartPlaylist> = emptyList(),
    val likedIds: List<String> = emptyList(),
    val guestSongs: Map<ServerType, List<Song>> = emptyMap(),
    val guestLikes: Map<ServerType, List<String>> = emptyMap(),
    val guestPlaylists: Map<ServerType, List<DevicePlaylist>> = emptyMap(),
    // playlists of a service, liked in aurora because the service has no such thing
    val likedPlaylists: List<String> = emptyList(),
    val follows: List<FollowedArtist> = emptyList(),
    val history: List<CopiedPlay> = emptyList(),
    val details: List<CopiedDetail> = emptyList(),
    val hiddenSongs: List<CopiedHidden> = emptyList(),
    val blockedArtists: List<String> = emptyList(),
    // songs left out of single playlists, by collection
    val hiddenIn: Map<String, List<String>> = emptyMap(),
    val matches: Map<String, MatchChoice> = emptyMap(),
    val presets: List<ProcessingPreset> = emptyList(),
    // sound presets that stayed behind because they need an impulse response file
    val presetsLeftOut: Int = 0,
    val pins: List<Pin> = emptyList(),
    // by the id of the playlist
    val covers: Map<String, CopiedCover> = emptyMap(),
) {
    val playlistIds: Set<String> get() = playlists.mapTo(HashSet()) { it.id } + smartPlaylists.mapNotNull { it.id } + guestPlaylists.values.flatten().map { it.id }

    // nothing but that playlist, whatever else came along
    fun only(id: String): CopyPackage = CopyPackage(from, setOf(CopyPart.PLAYLISTS), songs, playlists.filter { it.id == id }, smartPlaylists.filter { it.id == id },
        guestPlaylists = guestPlaylists.mapValues { (_, lists) -> lists.filter { it.id == id } }, covers = covers.filterKeys { it == id })
        .also { if (it.playlistIds != setOf(id)) throw CopyException(CopyException.BAD_DATA) }
}

// a playlist aurora keeps itself, by the id it has on every device it was copied to
data class OnePlaylist(val id: String, val title: String)

data class UnmatchedSong(val title: String = "", val artist: String = "")

/** What a copy changes, or has changed, on the device it goes to. */
data class CopyResult(
    val added: Map<CopyPart, Int> = emptyMap(),
    // was there already, so nothing happened to it
    val same: Map<CopyPart, Int> = emptyMap(),
    // playlists that were there and changed, with how many songs they got and lost
    val grownPlaylists: Int = 0,
    val grownSongs: Int = 0,
    val cutSongs: Int = 0,
    // smart playlists that were there and got newer rules
    val renewedSmart: Int = 0,
    // the history was full
    val playsLeftOut: Int = 0,
    // plays of songs that are not on this device; they count but can't be played
    val playsWithoutFile: Int = 0,
    // detailed statistics are switched off here, so nothing shows them yet
    val detailsHidden: Boolean = false,
    val presetsLeftOut: Int = 0,
    // songs in playlists and likes that are not on this device
    val unmatched: List<UnmatchedSong> = emptyList(),
    val unmatchedCount: Int = 0,
    // playlists that were there and got the name the other device gave them later
    val renamed: Int = 0,
    // and the description
    val described: Int = 0,
    // and the cover
    val covered: Int = 0,
) {
    val changesNothing: Boolean get() = added.values.all { it == 0 } && grownSongs + cutSongs + renewedSmart + renamed + described + covered == 0

    companion object {
        // as many as the list on the page and an answer over the network can take
        const val MAX_UNMATCHED = 500
    }
}
