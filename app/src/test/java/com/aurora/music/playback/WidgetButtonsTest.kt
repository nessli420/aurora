package com.aurora.music.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetButtonsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val log = mutableListOf<String>()
    private var items = 0
    private var index = 0
    private var position = 0L
    private var state = Player.STATE_IDLE
    private var playWhenReady = false
    private var controlsAnotherDevice = false
    private var saved = CompletableDeferred<MediaItemsWithStartPosition>()

    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, method, args ->
        when (method.name) {
            "getMediaItemCount" -> items
            "getPlayWhenReady" -> playWhenReady
            "getPlaybackState" -> state
            "getCurrentPosition" -> position
            "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
            "isCommandAvailable" -> true
            "setPlayWhenReady" -> { playWhenReady = args[0] as Boolean; null }
            "setMediaItems" -> { items = (args[0] as List<*>).size; index = args[1] as Int; position = args[2] as Long; log += "queue"; null }
            // an empty player ignores both
            "seekToNextMediaItem" -> { if (index < items - 1) { index++; position = 0 }; log += "next"; null }
            "seekToPreviousMediaItem" -> { if (index > 0) { index--; position = 0 }; log += "previous"; null }
            "seekTo" -> { position = args[0] as Long; log += "start over"; null }
            "seekToDefaultPosition" -> { position = 0; if (state == Player.STATE_ENDED) state = Player.STATE_READY; log += "from the start"; null }
            "prepare" -> { state = if (items > 0) Player.STATE_BUFFERING else Player.STATE_ENDED; null }
            "play" -> { playWhenReady = true; log += "play"; null }
            "pause" -> { playWhenReady = false; log += "pause"; null }
            else -> error("unexpected ${method.name}")
        }
    } as Player

    private val buttons = WidgetButtons(scope, holdForeground = { log += "hold" }, releaseForeground = { log += "release" },
        transport = { player }, ownQueue = { !controlsAnotherDevice }, savedQueue = { saved.await() }, nothingToPlay = { log += "nothing" })

    private fun queue(count: Int, start: Int, positionMs: Long) =
        MediaItemsWithStartPosition(List(count) { MediaItem.Builder().setMediaId("$it").build() }, start, positionMs)

    private fun loaded(playing: Boolean) { items = 3; index = 1; state = Player.STATE_READY; playWhenReady = playing }

    @After fun close() = scope.cancel()

    @Test fun playWithAuroraClosedBringsTheSavedQueueBack() {
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        assertEquals("the notification can't wait for the queue", listOf("hold"), log)
        assertTrue(buttons.busy)
        // nothing seems to happen, so it's tapped again
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        saved.complete(queue(4, 2, 61_000))
        assertFalse(buttons.busy)
        assertEquals(listOf("hold", "hold", "queue", "play"), log)
        assertTrue(playWhenReady)
        assertEquals(2, index)
        assertEquals(61_000L, position)
    }

    @Test fun nextWithAuroraClosedMovesTheSavedQueueOn() {
        buttons.press(PlaybackService.ACTION_NEXT)
        saved.complete(queue(4, 2, 61_000))
        assertEquals(listOf("hold", "queue", "next", "release"), log)
        assertEquals(3, index)
        assertFalse(playWhenReady)
    }

    @Test fun whatIsPressedWhileTheQueueLoadsAppliesToIt() {
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        buttons.press(PlaybackService.ACTION_NEXT)
        saved.complete(queue(4, 0, 0))
        assertEquals(1, index)
        assertTrue(playWhenReady)
        // the queue is there now, so the next tap pauses
        state = Player.STATE_READY
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        assertFalse(playWhenReady)
        assertEquals("release", log.last())
    }

    @Test fun withoutASavedQueueTheServiceEnds() {
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        saved.completeExceptionally(NoSuchElementException("No saved queue"))
        assertEquals(listOf("hold", "release", "nothing"), log)
        assertFalse(buttons.busy)
    }

    @Test fun aQueueTheAppBroughtMeanwhileStays() {
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        loaded(playing = true)
        saved.complete(queue(4, 2, 61_000))
        assertFalse("queue" in log)
        assertTrue(playWhenReady)
        assertEquals(1, index)
    }

    @Test fun nextAndPreviousWhilePausedLeaveTheForegroundAgain() {
        loaded(playing = false)
        buttons.press(PlaybackService.ACTION_NEXT)
        buttons.press(PlaybackService.ACTION_PREV)
        position = 10_000
        buttons.press(PlaybackService.ACTION_PREV)
        assertEquals(listOf("hold", "next", "release", "hold", "previous", "release", "hold", "start over", "release"), log)
    }

    @Test fun aQueueThatEndedStartsItsSongAgain() {
        loaded(playing = true)
        state = Player.STATE_ENDED
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        assertEquals(listOf("hold", "from the start", "play"), log)
        assertTrue(playWhenReady)
    }

    @Test fun anotherDeviceKeepsItsOwnQueue() {
        controlsAnotherDevice = true
        buttons.press(PlaybackService.ACTION_PLAY_PAUSE)
        assertFalse(buttons.busy)
        assertEquals(listOf("hold", "play"), log)
    }
}
