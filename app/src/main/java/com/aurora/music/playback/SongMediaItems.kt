package com.aurora.music.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.google.gson.Gson
import kotlinx.coroutines.yield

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
// enough for most queues at once, and short enough not to hold up the screen
private const val REFRESH_BATCH = 120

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
    .setUri(repository.refreshed(song).streamUrl)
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

/** The item at the address its song streams from today, or the very same item. */
fun MediaItem.refreshed(repository: MusicRepository): MediaItem {
    val address = localConfiguration?.uri?.toString() ?: return this
    val extras = mediaMetadata.extras ?: return this
    // one that found a better copy looks for it again each time it opens
    if (PreferredPlayback.found(extras)) return this
    val song = Song(extras.getString("aurora.songId") ?: mediaId, "", "", "", "", extras.getInt("aurora.durationSec"), streamUrl = address,
        bitrateKbps = extras.getInt("aurora.bitrate"), genre = extras.getStringArrayList("aurora.rules.genres")?.firstOrNull().orEmpty(),
        playbackSource = extras.getString("aurora.rules.provider")?.let { PlaybackSourceIdentity(it) })
    val today = repository.refreshed(song).streamUrl
    return if (today == address) this else buildUpon().setUri(today).build()
}

/** Gives the songs around the playing one the address they stream from today; that one keeps playing as it is. */
suspend fun refreshQueue(repository: MusicRepository, player: () -> Player) {
    var from = 0
    while (from < player().mediaItemCount) {
        val queue = player()
        val current = queue.currentMediaItemIndex
        if (from == current) { from++; continue }
        val end = minOf(from + REFRESH_BATCH, if (from < current) current else queue.mediaItemCount)
        val items = (from until end).map(queue::getMediaItemAt)
        val today = items.map { it.refreshed(repository) }
        val changed = items.indices.filter { today[it] !== items[it] }
        if (changed.isNotEmpty()) {
            queue.replaceMediaItems(from + changed.first(), from + changed.last() + 1, today.subList(changed.first(), changed.last() + 1))
            yield()
        }
        from = end
    }
}
