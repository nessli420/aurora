package com.aurora.music.playback

import android.view.KeyEvent
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSessionCallbackTest {
    @Test fun repeatCyclesOffAllOneAndResetsUnknownModes() {
        assertEquals(Player.REPEAT_MODE_ALL, PlaybackSessionCallback.nextRepeatMode(Player.REPEAT_MODE_OFF))
        assertEquals(Player.REPEAT_MODE_ONE, PlaybackSessionCallback.nextRepeatMode(Player.REPEAT_MODE_ALL))
        assertEquals(Player.REPEAT_MODE_OFF, PlaybackSessionCallback.nextRepeatMode(Player.REPEAT_MODE_ONE))
        assertEquals(Player.REPEAT_MODE_OFF, PlaybackSessionCallback.nextRepeatMode(42))
    }

    @Test fun everyButtonThatPausesEndsTheAlarm() {
        listOf(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP)
            .forEach { assertEquals("$it", true, PlaybackSessionCallback.endsAlarm(it, justConnected = true)) }
    }

    // they send play while the player is paused, as it is when only the phone's own sound rings
    @Test fun aTapOnEarbudsEndsTheAlarm() =
        assertEquals(true, PlaybackSessionCallback.endsAlarm(KeyEvent.KEYCODE_MEDIA_PLAY, justConnected = false))

    @Test fun headphonesThatConnectNeitherEndTheAlarmNorStartMusicInItsPlace() =
        assertEquals(false, PlaybackSessionCallback.endsAlarm(KeyEvent.KEYCODE_MEDIA_PLAY, justConnected = true))

    @Test fun theOtherKeysStayWithThePlayer() {
        listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            .forEach { assertNull("$it", PlaybackSessionCallback.endsAlarm(it, justConnected = false)) }
    }

    @Test fun aSlowPickDoesNotReplaceALaterOne() {
        val picks = LatestPick()
        val slow = picks.next()
        picks.checkLatest(slow)
        val quick = picks.next()
        picks.checkLatest(quick)
        assertThrows(IllegalStateException::class.java) { picks.checkLatest(slow) }
        // a repeated check of the one that counts still passes
        picks.checkLatest(quick)
    }

    @Test fun repeatLeftOnFromMusicCanBeTurnedOffDuringAPodcast() {
        val repeat = PlaybackService.CMD_REPEAT
        for (mode in listOf(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)) {
            assertTrue(repeat in PlaybackSessionCallback.buttons(skips = true, repeatMode = mode, finishes = true))
        }
        assertFalse(repeat in PlaybackSessionCallback.buttons(skips = true, repeatMode = Player.REPEAT_MODE_OFF, finishes = true))
        assertEquals(listOf(PlaybackService.CMD_SHUFFLE, repeat),
            PlaybackSessionCallback.buttons(skips = false, repeatMode = Player.REPEAT_MODE_OFF, finishes = false))
    }
}
