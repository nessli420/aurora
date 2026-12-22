package com.aurora.music.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.aurora.music.playback.PlaybackService.Companion.ACTION_NEXT
import com.aurora.music.playback.PlaybackService.Companion.ACTION_PLAY_PAUSE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Play, next and previous on the widget and the quick settings tile. With Aurora closed the saved queue comes back first,
 * and what was pressed meanwhile applies to it.
 */
@UnstableApi
internal class WidgetButtons(
    private val scope: CoroutineScope,
    /** Both start the service in the foreground, so Android ends the app unless this follows, whatever the button does. */
    private val holdForeground: () -> Unit,
    private val releaseForeground: () -> Unit,
    private val transport: () -> Player,
    /** False while another device is controlled, which has a queue of its own. */
    private val ownQueue: () -> Boolean,
    private val savedQueue: suspend () -> MediaItemsWithStartPosition,
    private val nothingToPlay: () -> Unit,
) {
    private val waiting = mutableListOf<String>()
    private var loading: Job? = null
    private var handOver: Job? = null

    val busy: Boolean get() = loading?.isActive == true

    fun press(action: String) {
        holdForeground()
        val player = transport()
        if (busy || player.mediaItemCount == 0 && ownQueue()) {
            waiting += action
            if (!busy) loading = scope.launch { load() }
            return
        }
        // also starts a song that failed and a queue that ended
        if (action == ACTION_PLAY_PAUSE) Util.handlePlayPauseButtonAction(player, /* shouldShowPlayIfPlaybackIsSuppressed = */ false)
        else move(player, action)
        settle(player)
    }

    private suspend fun load() {
        val queue = try { withTimeoutOrNull(LOAD_MS) { savedQueue() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        val pressed = waiting.toList()
        waiting.clear()
        val player = transport()
        // the app or a car may have brought a queue meanwhile
        if (queue != null && player.mediaItemCount == 0 && ownQueue()) {
            player.playWhenReady = false
            player.setMediaItems(queue.mediaItems, queue.startIndex, queue.startPositionMs)
            player.prepare()
        }
        if (player.mediaItemCount > 0) {
            pressed.filter { it != ACTION_PLAY_PAUSE }.forEach { move(player, it) }
            // nothing seems to happen while the queue loads, so a second tap still means play
            if (ACTION_PLAY_PAUSE in pressed) Util.handlePlayButtonAction(player)
        }
        settle(player)
        if (player.mediaItemCount == 0) nothingToPlay()
    }

    private fun move(player: Player, action: String) {
        if (action == ACTION_NEXT) player.seekToNextMediaItem()
        else if (player.currentPosition > 4000) player.seekTo(0)
        else player.seekToPreviousMediaItem()
    }

    // media3 takes the foreground over as soon as something plays, and until then it must not be lost
    private fun settle(player: Player) {
        handOver?.cancel()
        if (!player.playWhenReady) { releaseForeground(); return }
        handOver = scope.launch {
            delay(HAND_OVER_MS)
            releaseForeground()
        }
    }

    private companion object {
        const val LOAD_MS = 10_000L
        const val HAND_OVER_MS = 5_000L
    }
}
