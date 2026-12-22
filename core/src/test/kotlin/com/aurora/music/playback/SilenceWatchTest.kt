package com.aurora.music.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceWatchTest {
    @Test fun tellsARestInTheMusicFromTheEndOfIt() {
        val watch = SilenceWatch()
        assertTrue("nothing has played yet", watch.silent(0f, 5_000))
        assertFalse(watch.silent(0.4f, 5_250))
        assertFalse("a rest of half a second", watch.silent(0f, 5_750))
        assertFalse(watch.silent(0.2f, 6_000))
        assertFalse(watch.silent(0f, 6_900))
        assertTrue("silent for a second", watch.silent(0f, 7_000))
        assertFalse("music is back", watch.silent(0.3f, 7_250))
    }
}
