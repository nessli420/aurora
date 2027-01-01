package com.aurora.music.data

import androidx.media3.extractor.VorbisUtil
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class AudioDecoderTest {
    @Test fun surroundInTheOrderOfVorbisIsPutInPlace() {
        // left, centre, right, back left, back right, bass
        val pcm = shortArrayOf(1, 3, 2, 5, 6, 4, 11, 13, 12, 15, 16, 14, 99)
        AudioDecoder.reorder(pcm, 12, 6, VorbisUtil.getVorbisToAndroidChannelLayoutMapping(6))
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5, 6, 11, 12, 13, 14, 15, 16, 99), pcm)
        AudioDecoder.reorder(pcm, 12, 4, VorbisUtil.getVorbisToAndroidChannelLayoutMapping(4))
        assertArrayEquals("four channels are in place already", shortArrayOf(1, 2, 3, 4, 5, 6, 11, 12, 13, 14, 15, 16, 99), pcm)
    }
}
