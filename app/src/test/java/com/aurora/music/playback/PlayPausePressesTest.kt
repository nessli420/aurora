package com.aurora.music.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayPausePressesTest {
    private val presses = PlayPausePresses()
    private fun played(failed: Boolean = false) = presses.pressed(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST, failed)
    private fun paused(reason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST, failed: Boolean = false) = presses.pressed(false, reason, failed)

    @Test fun playAndPauseAreFound() {
        assertTrue(played())
        assertTrue(paused())
        assertTrue(played())
    }

    @Test fun aSongThatStoppedInTheEveningIsNotPausedAgainByTheAlarm() {
        for (reason in listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)) {
            played()
            assertFalse(paused(reason))
            // what media3 reports when the alarm takes the sound
            assertFalse(paused())
        }
        assertTrue("starting it is a press", played())
    }

    @Test fun aDacThatFailsIsNobodysPress() {
        played()
        assertFalse(paused(failed = true))
        assertTrue("whoever tries it again is awake", played(failed = true))
    }
}
