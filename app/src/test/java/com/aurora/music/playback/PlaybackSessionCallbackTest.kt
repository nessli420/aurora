package com.aurora.music.playback

import android.view.KeyEvent
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            .forEach { assertEquals("$it", true, PlaybackSessionCallback.endsAlarm(it)) }
    }

    @Test fun headphonesThatConnectNeitherEndTheAlarmNorStartMusicInItsPlace() =
        assertEquals(false, PlaybackSessionCallback.endsAlarm(KeyEvent.KEYCODE_MEDIA_PLAY))

    @Test fun theOtherKeysStayWithThePlayer() {
        listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            .forEach { assertNull("$it", PlaybackSessionCallback.endsAlarm(it)) }
    }
}
