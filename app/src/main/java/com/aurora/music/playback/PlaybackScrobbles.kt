package com.aurora.music.playback

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.aurora.music.data.ScrobbleTracker
import com.aurora.music.model.Song

/** Follows what plays for the scrobblers, whether the app is open or music started in the car, from the widget or a headset. */
internal class PlaybackScrobbles(
    nowPlaying: (Song) -> Unit,
    scrobble: (Song, Long) -> Unit,
    private val allowed: () -> Boolean,
    private val nativePlaying: (Player) -> Boolean,
) {
    private val tracker = ScrobbleTracker(nowPlaying, scrobble)
    private var player: Player? = null
    private var item: MediaItem? = null
    private var song: Song? = null
    private var newPlay = false

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) newPlay = true
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) sample()
        }
    }

    /**
     * [songStarts] when a crossfade begins the next song on this player, which no transition tells. Playback that only moves
     * to another output may not have its queue there yet, so nothing is counted before that player has something to say.
     */
    fun observe(active: Player?, songStarts: Boolean = false) {
        if (songStarts) newPlay = true
        if (active === player) return
        player?.removeListener(listener)
        player = active
        active?.addListener(listener)
    }

    fun sample() {
        val active = player ?: return
        // a song that ended counts again when it's started over
        val current = active.currentMediaItem?.takeIf { active.playbackState != Player.STATE_ENDED }
        if (current !== item) {
            item = current
            song = current?.let(::songOf)
        }
        tracker.track(song, active.isPlaying || nativePlaying(active), allowed(), SystemClock.elapsedRealtime(), System.currentTimeMillis(), newPlay)
        newPlay = false
    }

    fun close() {
        sample()
        observe(null)
    }
}
