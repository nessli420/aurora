package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class GaplessAudioSinkTest {
    private data class Call(val timeUs: Long, val bytes: Int)
    private val calls = mutableListOf<Call>()
    private var refuse = 0

    // reads all of a block and still says no while what it made of it finds no room, as PrecisionAudioSink does
    private val inner = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
        when (method.name) {
            "handleBuffer" -> {
                val input = arguments[0] as ByteBuffer
                calls += Call(arguments[1] as Long, input.remaining())
                input.position(input.limit())
                refuse-- <= 0
            }
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        }
    } as AudioSink

    private fun format(rate: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).setSampleRate(rate).build()

    private fun GaplessAudioSink.feed(input: ByteBuffer, timeUs: Long) {
        repeat(1_000) { if (handleBuffer(input, timeUs, 1)) return }
        throw AssertionError("the sink must go on")
    }

    @Test fun aBlockThatWasReadButNotTakenIsOfferedAgainBeforeTheNext() {
        val sink = GaplessAudioSink(inner, { 0 })
        sink.configure(format(48_000), 0, null)
        refuse = 2
        sink.feed(ByteBuffer.allocateDirect(48_000 * 4), 0)
        assertTrue("${calls.take(4)}", calls[0].bytes > 0)
        // empty by now, but only the same block again tells the sink below where the next one starts
        assertEquals(listOf(Call(calls[0].timeUs, 0), Call(calls[0].timeUs, 0)), calls.subList(1, 3))
        var frames = 0L
        for (block in calls.filter { it.bytes > 0 }) { assertEquals(frames * 1_000_000 / 48_000, block.timeUs); frames += block.bytes / 4 }
    }

    @Test fun anotherFormatWaitsForTheBlockThatWasNotTaken() {
        val sink = GaplessAudioSink(inner, { 0 })
        sink.configure(format(48_000), 0, null)
        refuse = 1
        assertTrue(!sink.handleBuffer(ByteBuffer.allocateDirect(48_000 * 4), 0, 1))
        val refused = calls.last()
        sink.configure(format(96_000), 0, null)
        sink.feed(ByteBuffer.allocateDirect(96_000 * 4), 1_000_000)
        assertEquals(Call(refused.timeUs, 0), calls[calls.indexOf(refused) + 1])
    }
}
