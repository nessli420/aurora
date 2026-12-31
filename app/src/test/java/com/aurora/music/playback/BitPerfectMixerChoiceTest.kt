package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitPerfectMixerChoiceTest {
    private val stereo = 12
    private val mono = 4
    private val dac = listOf(
        MixerFormat(44_100, C.ENCODING_PCM_16BIT, stereo),
        MixerFormat(44_100, C.ENCODING_PCM_24BIT, stereo),
        MixerFormat(44_100, C.ENCODING_PCM_32BIT, stereo),
        MixerFormat(96_000, C.ENCODING_PCM_16BIT, stereo),
        MixerFormat(96_000, C.ENCODING_PCM_24BIT, stereo),
        MixerFormat(48_000, C.ENCODING_PCM_24BIT, mono),
    )

    private fun file(rate: Int, encoding: Int, channels: Int = 2, supported: List<MixerFormat> = dac) =
        BitPerfectMixerChoice.forFile(supported, rate, channels, encoding)

    @Test fun aFileGetsItsOwnFormat() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT))
            assertEquals(MixerFormat(44_100, encoding, stereo), file(44_100, encoding).format)
        assertEquals(MixerFormat(48_000, C.ENCODING_PCM_24BIT, mono), file(48_000, C.ENCODING_PCM_24BIT, 1).format)
    }

    @Test fun aWiderIntegerHoldsEverySampleAndANarrowerOneNever() {
        assertEquals(MixerFormat(44_100, C.ENCODING_PCM_32BIT, stereo),
            file(44_100, C.ENCODING_PCM_16BIT, supported = listOf(dac[2], MixerFormat(44_100, C.ENCODING_PCM_FLOAT, stereo))).format)
        val narrow = file(44_100, C.ENCODING_PCM_24BIT, supported = dac.take(1))
        assertNull(narrow.format)
        assertTrue(narrow.reason!!.contains("24-bit"))
    }

    @Test fun aFileWithoutADepthGetsTheWidest() {
        assertEquals(MixerFormat(96_000, C.ENCODING_PCM_24BIT, stereo), file(96_000, Format.NO_VALUE).format)
    }

    @Test fun whatDoesNotFitSaysWhy() {
        for (choice in listOf(file(192_000, C.ENCODING_PCM_16BIT), file(48_000, C.ENCODING_PCM_16BIT), file(44_100, C.ENCODING_PCM_16BIT, 6),
            file(44_100, C.ENCODING_PCM_16BIT, supported = emptyList()))) {
            assertNull(choice.format)
            assertNotNull(choice.reason)
        }
        assertTrue(file(192_000, C.ENCODING_PCM_16BIT).reason!!.contains("192000"))
    }

    @Test fun exclusiveFallbackFollowsTheTrackRateAtTheDevicesBestDepth() {
        val track = MixerFormat(44_100, C.ENCODING_PCM_16BIT, stereo)
        assertEquals(track, BitPerfectMixerChoice.nearest(dac, track))
        assertEquals(MixerFormat(96_000, C.ENCODING_PCM_24BIT, stereo), BitPerfectMixerChoice.nearest(dac, MixerFormat(96_000, C.ENCODING_PCM_FLOAT, stereo)))
        assertEquals(MixerFormat(44_100, C.ENCODING_PCM_32BIT, stereo), BitPerfectMixerChoice.nearest(dac, MixerFormat(44_100, C.ENCODING_PCM_FLOAT, stereo)))
        assertNull(BitPerfectMixerChoice.nearest(dac, MixerFormat(192_000, C.ENCODING_PCM_FLOAT, stereo)))
        assertNull(BitPerfectMixerChoice.nearest(dac, MixerFormat(48_000, C.ENCODING_PCM_FLOAT, stereo)))
        assertNull(BitPerfectMixerChoice.nearest(emptyList(), track))
    }
}
