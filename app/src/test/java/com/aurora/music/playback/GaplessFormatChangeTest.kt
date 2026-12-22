package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class GaplessFormatChangeTest {
    private var position = 0L
    private var ringing = false
    private var full = false
    private var frames = 0
    private val inner = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
        when (method.name) {
            // like the real one: what is left of the old format plays first, and nothing new is taken until then
            "configure" -> { full = ringing; null }
            "handleBuffer" -> { val buffer = args[0] as ByteBuffer; if (!full) { frames += buffer.remaining() / 2; buffer.position(buffer.limit()) }; !full }
            "getCurrentPositionUs" -> position
            "isEnded", "hasPendingData", "getSkipSilenceEnabled" -> false
            else -> null
        }
    } as AudioSink

    @Test fun aReverbTailIsNotCountedAsTheNextTrack() {
        val sink = GaplessAudioSink(inner, { 0 })
        sink.configure(format(1_000), 0, null)
        assertTrue(sink.handleBuffer(silence(4_000), 0, 1))
        position = 3_900_000
        assertEquals(3_900_000L, sink.getCurrentPositionUs(false))
        // the next track has another rate and has to wait until the room of this one is quiet
        ringing = true
        sink.handleDiscontinuity()
        sink.configure(format(2_000), 0, null)
        val next = silence(1_000)
        assertFalse(sink.handleBuffer(next, 4_040_000, 1))
        for (tail in 0..3) {
            position = 4_000_000L + tail * 1_000_000L
            val shown = sink.getCurrentPositionUs(false)
            assertTrue("$shown", shown in 4_040_000L..4_540_000L)
        }
        full = false
        assertTrue(sink.handleBuffer(next, 4_040_000, 1))
        position = 4_300_000
        assertEquals(4_340_000L, sink.getCurrentPositionUs(false))
    }

    @Test fun aTrackWithAnotherSampleRateHasItsOwnClockAndLength() {
        val sink = GaplessAudioSink(inner, { 0 })
        fun next(rate: Int, count: Int, startUs: Long) {
            sink.handleDiscontinuity()
            sink.configure(format(rate), 0, null)
            assertTrue(sink.handleBuffer(silence(count), startUs, 1))
        }
        next(1_000, 4_000, 0)
        // the timeline says 40 ms more than the first track played
        next(2_000, 1_000, 4_040_000)
        position = 4_300_000
        assertEquals(4_340_000L, sink.getCurrentPositionUs(false))
        // and 20 frames less than the second one has, which are padding
        next(2_000, 1_000, 4_530_000)
        position = 4_600_000
        assertEquals(4_640_000L, sink.getCurrentPositionUs(false))
        sink.playToEndOfStream()
        assertEquals(4_000 + 980 + 1_000, frames)
    }

    private fun format(rate: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(rate)
        .setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_16BIT).build()

    private fun silence(frames: Int): ByteBuffer = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
}
