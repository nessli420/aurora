package com.aurora.music.mix

import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MixFocusTest {
    @Test fun aMixComesBackAfterTwoInterruptionsInARow() {
        var waiting = resumesAfterLoss(playing = true, waiting = false, change = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(waiting)
        waiting = resumesAfterLoss(playing = false, waiting = waiting, change = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(waiting)
        // another player took over for good
        assertFalse(resumesAfterLoss(playing = false, waiting = waiting, change = AudioManager.AUDIOFOCUS_LOSS))
    }

    @Test fun aPausedMixStaysPaused() =
        assertFalse(resumesAfterLoss(playing = false, waiting = false, change = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
}
