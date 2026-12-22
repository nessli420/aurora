package com.aurora.music.playback.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedFormTest {
    private val song = 4 * 60_000L
    private val hours = 3 * 60 * 60_000L

    @Test fun aSongTooLongForAWavGoesOutAsItIsInsteadOfNotAtAll() {
        assertEquals(SharedForm.WAV, sharedForm(processed = true, part = false, durationMs = song))
        assertEquals(SharedForm.FILE, sharedForm(processed = true, part = false, durationMs = hours))
        assertEquals(SharedForm.FILE, sharedForm(processed = false, part = false, durationMs = song))
        assertEquals("the length isn't always known", SharedForm.WAV, sharedForm(processed = true, part = false, durationMs = 0))
    }

    @Test fun aCueSheetTrackIsNeverSentAsItsWholeAlbum() {
        assertEquals(SharedForm.WAV, sharedForm(processed = false, part = true, durationMs = song))
        assertEquals(SharedForm.WAV, sharedForm(processed = true, part = true, durationMs = song))
        assertNull(sharedForm(processed = false, part = true, durationMs = hours))
    }
}
