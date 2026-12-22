package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.data.ReverbPrefs
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class PrecisionRackAudioProcessorTest {
    private val stereo = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test fun theReverbOnlyRingsOutWhereTheMusicStops() {
        assertEquals("a new speed in the middle of a song", 0, framesAfterTheEnd {})
        assertTrue("the end of the queue", framesAfterTheEnd { ending = true } > 48_000)
        assertTrue("a track with another format follows", framesAfterTheEnd { configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)) } > 48_000)
        assertEquals("the end before a seek is forgotten", 0, framesAfterTheEnd(seek = true) { ending = true })
    }

    @Test fun theChainHearsOfTheEndBeforeItDrains() {
        val calls = mutableListOf<String>()
        val inner = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ -> calls += method.name; null } as AudioSink
        val sink = TappingAudioSink(inner, VisualizerController(CoroutineScope(Dispatchers.Unconfined)), onEnding = { calls += "ending" })
        sink.playToEndOfStream()
        assertEquals(listOf("ending", "playToEndOfStream"), calls)
    }

    private fun framesAfterTheEnd(seek: Boolean = false, before: PrecisionRackAudioProcessor.() -> Unit): Int {
        val processor = PrecisionRackAudioProcessor().apply {
            engine.reverbSettings = ReverbPrefs(enabled = true, mix = .5f, decaySec = 4f)
            configure(stereo); flush()
        }
        fun play() = repeat(100) {
            val input = ByteBuffer.allocateDirect(256 * 4).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(512) { putShort((it % 64 * 200).toShort()) }; flip() }
            while (input.hasRemaining()) { processor.queueInput(input); drain(processor) }
        }
        play()
        processor.before()
        if (seek) { processor.flush(); play() }
        var frames = drain(processor)
        processor.queueEndOfStream()
        repeat(2_000) {
            // media3 repeats this for every processor behind the first one
            if (!processor.isEnded) { frames += drain(processor); processor.queueEndOfStream() }
        }
        assertTrue(processor.isEnded)
        processor.queueEndOfStream()
        assertTrue(processor.isEnded)
        processor.reset()
        return frames
    }

    private fun drain(processor: PrecisionRackAudioProcessor): Int {
        var frames = 0
        while (true) {
            val output = processor.output
            if (!output.hasRemaining()) return frames
            frames += output.remaining() / 4
            output.position(output.limit())
        }
    }
}
