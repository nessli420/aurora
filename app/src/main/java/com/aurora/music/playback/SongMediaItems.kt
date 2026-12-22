package com.aurora.music.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.google.gson.Gson

private val spokenJson = Gson()

// a station's own name and tags, kept while its title and artist show the song it announces
internal const val RADIO_STATION = "aurora.radio.station"
internal const val RADIO_TAGS = "aurora.radio.tags"
private const val RADIO_NOW_TITLE = "aurora.radio.nowTitle"
private const val RADIO_NOW_ARTIST = "aurora.radio.nowArtist"

fun Bundle?.radioNowPlaying(): com.aurora.music.data.RadioNowPlaying? = this?.getString(RADIO_NOW_TITLE)?.takeIf { it.isNotBlank() }
    ?.let { com.aurora.music.data.RadioNowPlaying(it, getString(RADIO_NOW_ARTIST).orEmpty()) }

internal fun Bundle.putRadioNowPlaying(now: com.aurora.music.data.RadioNowPlaying?) {
    if (now == null) { remove(RADIO_NOW_TITLE); remove(RADIO_NOW_ARTIST) }
    else { putString(RADIO_NOW_TITLE, now.title); putString(RADIO_NOW_ARTIST, now.artist) }
}

/** The title the item was queued with: a station's name even while the song it announces shows. */
fun MediaMetadata.queuedTitle(): String = extras?.getString(RADIO_STATION) ?: title?.toString().orEmpty()
fun MediaMetadata.queuedArtist(): String = extras?.getString(RADIO_TAGS) ?: artist?.toString().orEmpty()
private const val SPOKEN_PART = "aurora.spokenPart"

internal fun Bundle.putSpokenPart(part: SpokenPart) = putString(SPOKEN_PART, spokenJson.toJson(part))

internal fun Bundle?.isSpoken(): Boolean = this?.containsKey(SPOKEN_PART) == true

internal fun Bundle?.spokenPart(): SpokenPart? = this?.getString(SPOKEN_PART)?.let {
    runCatching { spokenJson.fromJson(it, SpokenPart::class.java) }.getOrNull()
}

/** Every app may read an item's cover address, so it carries no login and other apps only get the picture through Aurora. */
fun MediaMetadata.Builder.cover(url: String): MediaMetadata.Builder =
    apply { ArtworkUrls.published(url).takeIf { it.isNotBlank() }?.let { setArtworkUri(Uri.parse(it)) } }

/** The cover as a [Song] keeps it. */
fun MediaMetadata.cover(): String = ArtworkUrls.original(artworkUri?.toString().orEmpty())

fun songMediaItem(song: Song, repository: MusicRepository): MediaItem = MediaItem.Builder()
    .setMediaId(song.id)
    .setUri(song.streamUrl)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .cover(song.artworkUrl)
            .setExtras(PresetContextPublisher.extras(song, repository.playbackSourceIdentity(song)))
            .build()
    )
    .build()
