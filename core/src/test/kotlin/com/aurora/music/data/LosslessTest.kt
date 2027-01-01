package com.aurora.music.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessTest {
    @Test fun anM4aIsOnlyLosslessWhenItsCodecIs() {
        for (codec in listOf(null, "", "MP4A-LATM", "aac", "audio/mp4a-latm")) for (suffix in listOf("m4a", "M4A", "mp4"))
            assertFalse("$suffix $codec", isLossless(suffix, codec))
        assertTrue(isLossless("m4a", "ALAC") && isLossless("mp4", "alac") && isLossless("M4A", "audio/alac"))
    }

    @Test fun otherFilesTellByTheirType() {
        for (suffix in listOf("flac", "FLAC", "alac", "wav", "aiff", "aifc", "ape", "wv", "tta", "dsf")) assertTrue(suffix, isLossless(suffix, null))
        for (suffix in listOf("mp3", "opus", "ogg", "aac", "")) assertFalse(suffix, isLossless(suffix, null))
        assertTrue(isLossless("wv", "WAVPACK"))
        assertFalse(isLossless("wv", "WAVPACK LOSSY"))
        assertTrue(suffixHidesCodec("M4A"))
        assertFalse(suffixHidesCodec("flac"))
    }
}
