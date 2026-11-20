package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeVideoTrackTest {
    private val base = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT

    @Test fun videoStaysOffWithoutASurface() {
        val hidden = base.withVideoShown(0, 0)
        assertTrue(C.TRACK_TYPE_VIDEO in hidden.disabledTrackTypes)
        assertFalse(C.TRACK_TYPE_AUDIO in hidden.disabledTrackTypes)
    }

    @Test fun anAttachedSurfaceTurnsVideoBackOn() {
        val hidden = base.withVideoShown(0, 0)
        assertFalse(C.TRACK_TYPE_VIDEO in hidden.withVideoShown(C.LENGTH_UNSET, C.LENGTH_UNSET).disabledTrackTypes)
        assertFalse(C.TRACK_TYPE_VIDEO in hidden.withVideoShown(1080, 608).disabledTrackTypes)
        assertTrue(C.TRACK_TYPE_VIDEO in hidden.withVideoShown(1080, 608).withVideoShown(0, 0).disabledTrackTypes)
    }
}
