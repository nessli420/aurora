package com.aurora.music.data

import com.aurora.music.model.Song

// a song the listener asked for that isn't on the device yet, nullable because gson skips the defaults
internal data class UnfinishedDownload(
    val song: SavedTrack? = null,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val serverId: String? = "",
    // null asks for the song on its own, anything else is the album or playlist it belongs to
    val requestedBy: Set<String?>? = emptySet(),
    val batches: Set<OfflineBatchKey>? = emptySet(),
    // rounds that failed because of the song itself
    val failures: Int = 0,
    // its source didn't answer the last time
    val unreachable: Boolean = false,
) {
    val id: String get() = song?.id.orEmpty()
    val owner: DownloadOwner get() = DownloadOwner(song?.playbackSource?.providerId, serverId.orEmpty())
    val wanted: Boolean get() = !requestedBy.isNullOrEmpty() || !batches.isNullOrEmpty()

    fun toSong(): Song = song!!.toSong().copy(trackNumber = trackNumber, discNumber = discNumber, year = year)

    companion object {
        fun of(song: Song, serverId: String, requestedBy: Set<String?>, batches: Set<OfflineBatchKey>, failures: Int) = UnfinishedDownload(
            // a server's link carries the login and the account gives a fresh one
            song.copy(streamUrl = song.streamUrl.takeUnless { it.startsWith("http") }.orEmpty()).toSavedTrack(),
            song.trackNumber, song.discNumber, song.year, serverId, requestedBy, batches, failures)
    }
}
