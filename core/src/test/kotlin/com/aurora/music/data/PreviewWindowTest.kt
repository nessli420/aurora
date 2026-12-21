package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewWindowTest {
    private fun lyrics(vararg lines: Pair<Int, String>, synced: Boolean = true) =
        Lyrics(lines.map { (at, text) -> LyricLine(at, text) }, synced, "test")

    private val song = arrayOf(
        12 to "first verse opens", 18 to "and tells a story", 24 to "with other words", 30 to "until it turns",
        45 to "Here is the chorus", 50 to "everybody knows it", 55 to "sing it back to me",
        75 to "second verse now", 81 to "still a story", 87 to "leading up again",
        105 to "here is the chorus!", 110 to "Everybody knows it", 115 to "sing it back to me",
        140 to "a bridge goes by", 160 to "here is the chorus", 165 to "everybody knows it", 170 to "sing it back to me",
    )

    @Test fun startsJustBeforeTheFirstFullChorus() {
        assertEquals(44_200L, PreviewWindow.startMs(200_000, lyrics(*song)))
    }

    @Test fun withoutAChorusItStartsTwoFifthsIn() {
        assertEquals(80_000L, PreviewWindow.startMs(200_000))
        assertEquals(80_000L, PreviewWindow.startMs(200_000, lyrics(*song, synced = false)))
        assertEquals(80_000L, PreviewWindow.startMs(200_000, lyrics(10 to "only once", 20 to "nothing repeats", 30 to "here either")))
        // one line said twice is not a chorus
        assertEquals(80_000L, PreviewWindow.startMs(200_000, lyrics(10 to "say it again", 20 to "nothing else", 90 to "say it again")))
    }

    @Test fun thirtySecondsAlwaysFit() {
        assertEquals(10_000L, PreviewWindow.startMs(40_000))
        assertEquals(0L, PreviewWindow.startMs(25_000))
        assertEquals(0L, PreviewWindow.startMs(0))
        val late = lyrics(5 to "words at the start", 60 to "the hook is late", 63 to "and it is short", 84 to "the hook is late", 87 to "and it is short")
        assertEquals(59_200L, PreviewWindow.startMs(90_000, late))
    }
}
