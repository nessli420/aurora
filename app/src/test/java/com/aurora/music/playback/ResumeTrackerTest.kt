package com.aurora.music.playback

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class ResumeTrackerTest {
    @Test fun anEpisodeKeepsItsPlaceWhicheverWayTheQueueGetsToIt() {
        val moves = listOf(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SKIP)
        val others = listOf(Player.DISCONTINUITY_REASON_REMOVE, Player.DISCONTINUITY_REASON_INTERNAL, Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
        assertEquals(moves, (moves + others).filter(::entersWith))
    }
}
