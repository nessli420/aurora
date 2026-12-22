package com.aurora.music.playback.dsd

import androidx.media3.extractor.ExtractorsFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class DsdExtractorsFactoryTest {
    // the dac may be plugged in or refuse it between two songs
    @Test fun everyFileAsksAgainWhetherItGoesOutRaw() {
        var asked = 0
        val factory = DsdExtractorsFactory(ExtractorsFactory { emptyArray() }, rawOutput = { ++asked % 2 == 0 })
        repeat(3) { assertEquals(1, factory.createExtractors().size) }
        assertEquals(3, asked)
    }
}
