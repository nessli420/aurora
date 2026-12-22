package com.aurora.music.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingTest {
    private val saved = NowPlaying("River", "A. Writer", "content://cover", isPlaying = true, hasTrack = true)

    @After fun reset() { NowPlayingBus.state.value = NowPlaying() }

    @Test fun nothingPlaysAnyMoreInANewProcess() {
        NowPlayingBus.state.value = NowPlaying()
        assertEquals(saved.copy(isPlaying = false), NowPlayingBus.seeded { saved }.value)
    }

    @Test fun whatTheServicePublishedStays() {
        val playing = NowPlaying("Lake", "B. Writer", "", isPlaying = true, hasTrack = true)
        NowPlayingBus.state.value = playing
        assertEquals(playing, NowPlayingBus.seeded { error("not needed") }.value)
    }
}
