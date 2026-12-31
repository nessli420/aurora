package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class ReadAheadTest {
    private val rate = 48_000
    private val frames = 288_000
    private val block = DoubleArray(DECODE_FRAMES * 2)

    private fun valueAt(frame: Long) = (frame % 30_000) / 32_768.0

    private fun reading(test: (File, FfmpegDecoder, AtomicBoolean) -> Unit) = Tracks().use { tracks ->
        val file = tracks.wav("numbers", rate, 16, frames) { frame, _ -> frame % 30_000 }
        val interrupt = AtomicBoolean()
        test(file, FfmpegDecoder.open(file.path, interrupt = interrupt), interrupt)
    }

    // reads up to [end] and checks that nothing is missing or heard twice
    private fun ReadAhead.takeTo(end: Long) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (positionFrames < end) {
            val at = positionFrames
            val count = read(block, minOf(DECODE_FRAMES.toLong(), end - at).toInt())
            assertTrue("ended at $at", count >= 0)
            check(System.nanoTime() < deadline) { "stuck at $at" }
            for (i in 0 until count) assertEquals(valueAt(at + i), block[i * 2], 0.0)
            if (count == 0) Thread.sleep(1)
        }
    }

    @Test fun aReaderThatIsLateNeverHoldsUpWhoAsks() = reading { _, decoder, interrupt ->
        val waiting = mutableListOf<Runnable>()
        val ahead = ReadAhead(decoder, rate, interrupt) { waiting += it }
        ahead.start()
        ahead.start()
        assertEquals("one reader at a time", 1, waiting.size)
        assertEquals("nothing there yet, which is not the end", 0, ahead.read(block, DECODE_FRAMES))
        assertEquals(0L, ahead.positionFrames)
        Thread(waiting.single()).start()
        ahead.takeTo(frames.toLong())
        assertEquals(-1, ahead.read(block, DECODE_FRAMES))
        ahead.close()
    }

    @Test fun aShortWayBackStaysInTheBufferAndALongOneMovesTheDecoder() = reading { file, decoder, interrupt ->
        val ahead = ReadAhead(decoder, rate, interrupt) { Thread(it).start() }
        ahead.start()
        ahead.takeTo(200_000)
        assertTrue(ahead.skipTo(170_000))
        ahead.takeTo(210_000)
        assertFalse("played too long ago", ahead.skipTo(10_000))
        assertEquals(210_000L, ahead.positionFrames)
        ahead.moved { decoder.seekToFrame(10_000) }
        assertEquals(10_000L, ahead.positionFrames)
        ahead.start()
        ahead.takeTo(60_000)
        ahead.close()
        // the reader lets go of the file on its own thread
        eventually { file.delete() }
    }
}
