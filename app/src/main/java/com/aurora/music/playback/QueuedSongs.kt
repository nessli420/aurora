package com.aurora.music.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.aurora.music.data.QueueFill
import com.aurora.music.data.SavedQueue
import com.aurora.music.model.Song
import com.aurora.music.util.accentArgbFor

/** Where an item stood in the queue it was delivered with. */
internal const val DELIVERY_INDEX = "aurora_queue_index"
private const val AUTOPLAY_PICK = "aurora.autoplay"
private const val RESTORED = "restored:"

/** Plays here without being the listener's own queue, so it must not be saved over that: a mix, the alarm, songs another device sent. */
internal fun MediaItem?.isBorrowed(): Boolean = isAlarm() ||
    this?.mediaId.orEmpty().let { it.startsWith("aurora-mix:") || it.startsWith("aurora-renderer:") }

internal fun MediaItem.queueToken(): String? = mediaMetadata.extras?.getString(PlaybackService.QUEUE_TOKEN)

/** One token for all items of a queue that comes back from storage, by which it is known again as that. */
internal fun newRestoredToken(): String = RESTORED + java.util.UUID.randomUUID()

internal fun MediaItem.restoredToken(): String? = queueToken()?.takeIf { it.startsWith(RESTORED) }

internal fun MediaItem.isAutoplayPick(): Boolean = mediaMetadata.extras?.getBoolean(AUTOPLAY_PICK) == true

/** Puts in more songs of the list that the [listed] ones are from, as they come: [before] the first or behind the last of those. */
internal fun Player.addToList(items: List<MediaItem>, before: Boolean, listed: (MediaItem) -> Boolean) {
    val isListed = { index: Int -> listed(getMediaItemAt(index)) }
    val at = if (before) QueueFill.preceding(mediaItemCount, currentMediaItemIndex, isListed)
        else QueueFill.following(mediaItemCount, currentMediaItemIndex, isListed)
    if (at != null) addMediaItems(at, items)
}

/** The same for a queue that is shuffled by now: they go in between the songs still to come. */
internal fun Player.mixIntoList(items: List<MediaItem>, listed: (MediaItem) -> Boolean) {
    val ahead = QueueFill.ahead(mediaItemCount, currentMediaItemIndex) { listed(getMediaItemAt(it)) } ?: return
    replaceMediaItems(ahead.first, ahead.last + 1, QueueFill.mix(ahead.map(::getMediaItemAt), items))
}

/** Marked as added by autoplay, which holds wherever the queue goes from here. */
internal fun MediaItem.asAutoplayPick(): MediaItem = withExtras { putBoolean(AUTOPLAY_PICK, true) }

internal fun MediaItem.withExtras(edit: Bundle.() -> Unit): MediaItem = buildUpon()
    .setMediaMetadata(mediaMetadata.buildUpon().setExtras(Bundle(mediaMetadata.extras ?: Bundle.EMPTY).apply(edit)).build()).build()

internal val Player.savedRepeat: Int get() = when (repeatMode) { Player.REPEAT_MODE_ALL -> 1; Player.REPEAT_MODE_ONE -> 2; else -> 0 }
internal val SavedQueue.repeatMode: Int get() = when (repeat) { 1 -> Player.REPEAT_MODE_ALL; 2 -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF }

/** The song as far as its item in the queue tells, for one no list at hand knows. */
internal fun songOf(item: MediaItem): Song {
    val md = item.mediaMetadata
    val extras = md.extras ?: Bundle.EMPTY
    // once a better copy took over its stream, the item describes that one
    val source = extras.takeIf { !it.containsKey("aurora.preferred.original") } ?: Bundle.EMPTY
    return Song(
        id = item.mediaId,
        // a station showing the song it announces is still queued under its own name
        title = md.queuedTitle(),
        artist = md.queuedArtist(),
        album = md.albumTitle?.toString() ?: "",
        artworkUrl = md.cover(),
        durationSec = extras.getInt("aurora.durationSec"),
        explicit = extras.getBoolean("aurora.explicit"),
        accentArgb = accentArgbFor(item.mediaId),
        streamUrl = extras.getString("aurora.preferred.original") ?: item.localConfiguration?.uri?.toString() ?: "",
        albumId = extras.getString("aurora.albumId").orEmpty(),
        artistId = extras.getString("aurora.artistId").orEmpty(),
        suffix = PresetContextPublisher.suffix(source),
        genre = PresetContextPublisher.genre(extras),
        replayGainTrack = extras.getFloat("rgTrack", 0f),
        replayGainAlbum = extras.getFloat("rgAlbum", 0f),
        replayGainTrackPeak = extras.getFloat("rgTrackPeak", 0f),
        replayGainAlbumPeak = extras.getFloat("rgAlbumPeak", 0f),
        playbackSource = PresetContextPublisher.source(source),
        playbackCollection = PresetContextPublisher.collection(extras),
        spokenPart = extras.spokenPart(),
        mbid = extras.getString("aurora.mbid").orEmpty(),
    )
}
