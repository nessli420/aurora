package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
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
        assertEquals("the direct usb driver begins a track in the same format", 0, framesAfterTheEnd { configure(stereo) })
        assertEquals("the end before a seek is forgotten", 0, framesAfterTheEnd(seek = true) { ending = true })
    }

    @Test fun theChainHearsOfTheEndAndOfAnotherFormatBeforeItDrains() {
        val calls = mutableListOf<String>()
        val inner = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ -> calls += method.name; null } as AudioSink
        val sink = TappingAudioSink(inner, VisualizerController(CoroutineScope(Dispatchers.Unconfined)), onEnding = { calls += "ending" })
        fun during(action: () -> Unit): List<String> { calls.clear(); action(); return calls.toList() }
        fun configure(rate: Int, encoding: Int = C.ENCODING_PCM_16BIT) = during {
            sink.configure(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(rate).setChannelCount(2).setPcmEncoding(encoding).build(), 0, null)
        }
        assertEquals(listOf("ending", "playToEndOfStream"), during { sink.playToEndOfStream() })
        configure(44_100)
        assertEquals(listOf("configure"), configure(44_100))
        assertEquals(listOf("ending", "configure"), configure(48_000))
        assertEquals(listOf("ending", "configure"), configure(48_000, C.ENCODING_PCM_24BIT))
    }

    @Test fun theLimiterLeavesNoGapBetweenTracks() {
        val processor = PrecisionRackAudioProcessor().apply {
            engine.update(DspParams(limiterEnabled = true, limiterCeilingDb = -1f)); engine.enabled = true
        }
        val heard = ArrayList<Short>()
        val expected = ArrayList<Short>()
        val until = System.nanoTime() + 10_000_000_000L
        fun drain() { val output = processor.output.order(ByteOrder.LITTLE_ENDIAN); while (output.hasRemaining()) heard += output.short }
        repeat(3) { track ->
            processor.configure(stereo); processor.flush()
            val tone = ShortArray(3_001 * 2) { (16_000 * kotlin.math.sin((track * 3_001 + it / 2) * .02)).toInt().toShort() }
            expected += tone.toList()
            val input = ByteBuffer.allocateDirect(tone.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { tone.forEach(::putShort); flip() }
            while (input.hasRemaining()) { processor.queueInput(input); drain(); assertTrue(System.nanoTime() < until) }
            while (!processor.isEnded) { processor.queueEndOfStream(); drain(); assertTrue(System.nanoTime() < until) }
        }
        assertEquals(expected, heard)
        processor.reset()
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
