package com.aurora.music.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackListeningHistoryTest {
    @Test fun aPrivateSessionShowsNothingOnDiscord() {
        assertTrue(showsPresence(playing = true, allowed = true, id = "a"))
        assertFalse(showsPresence(playing = true, allowed = false, id = "a"))
        assertFalse(showsPresence(playing = false, allowed = true, id = "a"))
        assertFalse(showsPresence(playing = true, allowed = true, id = ""))
    }
}
