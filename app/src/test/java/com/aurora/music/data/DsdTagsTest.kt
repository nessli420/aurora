package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class DsdTagsTest {
    @Test fun tagsRoundTripWithNullsAndBlanks() {
        val entries = mapOf(
            "content://media/external/file/1" to ("1700000000:123456" to
                DsdTags("Sång ü 音", "Artist", "Album", "", null, 3, null, 2024, 180_000_000L, 2_822_400, 2)),
            "content://media/external/file/2" to ("1700000001:654321" to
                DsdTags(null, null, null, null, "Classical", null, 2, null, 0L, 5_644_800, 6)),
            "content://media/external/audio/media/3" to ("1700000002:99" to
                DsdTags("Title", null, null, null, null, 1, 1, 1999, 1L, 96_000, 2, 24, 2_100)),
            "content://media/external/audio/media/4" to ("1700000003:98" to DsdTags.UNPLAYABLE),
        )
        val bytes = ByteArrayOutputStream().also { writeDsdTags(entries, it) }.toByteArray()
        assertEquals(entries, readDsdTags(ByteArrayInputStream(bytes)))
    }

    @Test fun anotherVersionReadsAsEmpty() {
        assertTrue(readDsdTags(ByteArrayInputStream(byteArrayOf(0, 0, 0, 99, 0, 0, 0, 0))).isEmpty())
    }
}
