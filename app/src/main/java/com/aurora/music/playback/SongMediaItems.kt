package com.aurora.music.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.aurora.music.data.MusicRepository
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.google.gson.Gson

private val spokenJson = Gson()
private const val SPOKEN_PART = "aurora.spokenPart"

internal fun Bundle.putSpokenPart(part: SpokenPart) = putString(SPOKEN_PART, spokenJson.toJson(part))

internal fun Bundle?.spokenPart(): SpokenPart? = this?.getString(SPOKEN_PART)?.let {
    runCatching { spokenJson.fromJson(it, SpokenPart::class.java) }.getOrNull()
}

fun songMediaItem(song: Song, repository: MusicRepository): MediaItem = MediaItem.Builder()
    .setMediaId(song.id)
    .setUri(song.streamUrl)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .apply { if (song.artworkUrl.isNotBlank()) setArtworkUri(Uri.parse(song.artworkUrl)) }
            .setExtras(PresetContextPublisher.extras(song, repository.playbackSourceIdentity(song)))
            .build()
    )
    .build()
