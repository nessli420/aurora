package com.aurora.music.playback

import android.os.Bundle
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.aurora.music.data.RadioNowPlaying

/**
 * Shows the song a station announces in its stream (ICY titles, or ID3 tags in HLS) as the playing item's title and artist,
 * so the notification, lock screen, car and the app's player all name it. The station's own name stays in the extras,
 * which is what the queue, likes and history keep. The stream itself is left alone: the item is replaced with the same uri,
 * which media3 updates in place.
 */
@UnstableApi
internal class RadioTitles(private val player: ExoPlayer) : Player.Listener {
    override fun onMetadata(metadata: Metadata) {
        val item = player.currentMediaItem ?: return
        if (!item.mediaId.startsWith("radio:")) return
        var title: String? = null
        var artist: String? = null
        var announced = false
        for (i in 0 until metadata.length()) when (val entry = metadata[i]) {
            is IcyInfo -> { title = entry.title; announced = true }
            is TextInformationFrame -> when (entry.id) {
                "TIT2" -> { title = entry.values.firstOrNull(); announced = true }
                "TPE1" -> artist = entry.values.firstOrNull()
            }
        }
        if (!announced) return
        val md = item.mediaMetadata
        val station = md.queuedTitle()
        val tags = md.queuedArtist()
        val now = RadioNowPlaying.parse(title, artist, station)
        if (md.extras.radioNowPlaying() == now && md.extras?.containsKey(RADIO_STATION) == true) return
        val extras = Bundle(md.extras ?: Bundle()).apply {
            putString(RADIO_STATION, station)
            putString(RADIO_TAGS, tags)
            putRadioNowPlaying(now)
        }
        val shown = md.buildUpon()
            .setTitle(now?.title ?: station)
            .setArtist(now?.artist?.ifBlank { null } ?: if (now != null) station else tags)
            .setStation(station)
            .setExtras(extras)
            .build()
        val index = player.currentMediaItemIndex
        if (index < 0 || player.getMediaItemAt(index).mediaId != item.mediaId) return
        player.replaceMediaItem(index, item.buildUpon().setMediaMetadata(shown).build())
    }
}
