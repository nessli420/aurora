package com.aurora.music.playback.usb

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.GaplessAudioSink
import com.aurora.music.playback.PrecisionBlockProcessor
import com.aurora.music.playback.engine.OutputRatePolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class ProcessedUsbAudioSinkTest {
    @Test fun theDacTakesOverAgainOnceItIsPluggedBackIn() {
        val android = Android(); val dac = Dac(); var opened = 0; var plugged = false
        val sink = sink(android, allowed = true) { opened++; check(plugged) { "The USB DAC is gone." }; dac }
        try {
            sink.configure(format(), 0, null); sink.play()
            feed(sink, pcm(480, 1), 0)
            assertTrue(sink.useAndroidAfterFailure())
            sink.reset(); plugged = true
            // an error alone doesn't lead back to the dac: it may be this very song that fails there
            sink.configure(format(), 0, null)
            feed(sink, pcm(480, 2), 0)
            assertEquals(1, opened)
            sink.retryUsb()
            feed(sink, pcm(480, 3), 10_000)
            feed(sink, pcm(480, 4), 20_000)
            assertEquals(2, opened)
            assertTrue(sink.telemetry.active)
            assertNull(sink.telemetry.fallbackReason)
            end(sink)
            assertArrayEquals(pcm(480, 1).array() + pcm(480, 2).array() + pcm(480, 3).array(), android.samples.toByteArray())
            assertArrayEquals(pcm(480, 4).array(), dac.bytes())
            assertEquals(30_000L, sink.getCurrentPositionUs(true))
        } finally { sink.reset() }
    }

    @Test fun aDacThatStillFailsIsTriedOnceAndTheSongGoesOnWithAndroid() {
        val android = Android(); var opened = 0
        val sink = sink(android, allowed = true) { opened++; error("The USB DAC is gone.") }
        try {
            sink.configure(format(), 0, null); sink.play()
            sink.retryUsb()
            for (i in 0 until 5) feed(sink, pcm(480, i), i * 10_000L)
            assertEquals(2, opened)
            assertArrayEquals((0 until 5).map { pcm(480, it).array() }.reduce(ByteArray::plus), android.samples.toByteArray())
        } finally { sink.reset() }
    }

    @Test fun aSongInAnotherFormatPlaysOnWithAndroidWhileTheDacIsGone() {
        val android = Android()
        val sink = sink(android, allowed = true) { error("The USB DAC is gone.") }
        try {
            sink.configure(format(), 0, null); sink.play()
            feed(sink, pcm(480, 1), 0)
            sink.configure(format(encoding = C.ENCODING_PCM_16BIT), 0, null)
            feed(sink, pcm(480, 2), 10_000)
            end(sink)
            assertArrayEquals(pcm(480, 1).array() + pcm(480, 2).array(), android.samples.toByteArray())
        } finally { sink.reset() }
    }

    @Test fun pausingOnTheDacAlsoPausesTheAndroidOutputThatPlayedBefore() {
        val android = Android(); val dac = Dac(); var plugged = false
        val sink = sink(android, allowed = true) { check(plugged) { "The USB DAC is gone." }; dac }
        try {
            sink.configure(format(), 0, null); sink.play()
            feed(sink, pcm(480, 1), 0)
            assertTrue(android.playing)
            plugged = true; sink.retryUsb()
            feed(sink, pcm(480, 2), 10_000); feed(sink, pcm(480, 3), 20_000)
            assertTrue(sink.telemetry.active)
            sink.pause()
            assertFalse(android.playing)
        } finally { sink.reset() }
    }

    @Test fun aDacThatIsGoneAfterASeekFailsTheSongAndNotTheApp() {
        for (inert in listOf(false, true)) {
            var opened = 0
            val sink = GaplessAudioSink(sink(Android(), allowed = false) { if (opened++ > 0) error("The USB DAC is gone.") else Dac() }, { 0 }, inert)
            try {
                sink.configure(format(), 0, null); sink.play()
                feed(sink, pcm(9_600, 1), 0)
                sink.flush()
                val failure = assertThrows(AudioSink.WriteException::class.java) { feed(sink, pcm(9_600, 2), 0) }
                assertEquals("The USB DAC is gone.", failure.cause?.message)
                sink.reset()
                // renderers know what to do with this one while they configure
                assertThrows(AudioSink.ConfigurationException::class.java) { sink.configure(format(), 0, null) }
            } finally { sink.reset() }
        }
    }

    @Test fun anOutputThatRefusesTheNextFormatFailsTheSongAndNotTheApp() {
        for (atEnd in listOf(false, true)) {
            val sink = GaplessAudioSink(Android(refused = 96_000).delegate, { 0 })
            sink.configure(format(), 0, null); sink.play()
            feed(sink, pcm(9_600, 1), 0)
            sink.configure(format(96_000), 0, null)
            assertThrows(AudioSink.WriteException::class.java) {
                if (atEnd) sink.playToEndOfStream() else feed(sink, pcm(9_600, 2), 200_000)
            }
        }
    }

    @Test fun theLimiterKeepsTheLengthOfEveryTrack() {
        val dacs = ArrayList<Dac>()
        val engine = PrecisionBlockProcessor().apply { update(DspParams(limiterEnabled = true, limiterCeilingDb = -1f)); enabled = true }
        val sink = ProcessedUsbAudioSink(Android().delegate, UsbGraphProcessor(engine, { OutputRatePolicy() }), { Dac().also { dacs += it } }, false)
        try {
            sink.play()
            for (track in 1..2) { sink.configure(format(), 0, null); feed(sink, pcm(4_801, track), (track - 1) * 100_020L) }
            end(sink)
            assertEquals(listOf(4_801 * 6, 4_801 * 6), dacs.map { it.bytes().size })
            for ((i, dac) in dacs.withIndex()) {
                val wanted = pcm(4_801, i + 1).array(); val got = dac.bytes()
                // dither moves the last bit or two
                for (at in got.indices step 3) assertEquals("track $i, byte $at", value(wanted, at).toDouble(), value(got, at).toDouble(), 3.0)
            }
        } finally { sink.reset() }
    }

    @Test fun theHighestRatesReachADacThatHasThemUntouched() {
        for (rate in listOf(705_600, 768_000)) for (highest in listOf(rate, rate / 2)) {
            val dac = Dac(intArrayOf(48_000, rate / 2, highest))
            val sink = sink(Android(), allowed = false) { dac }
            try {
                sink.configure(format(rate), 0, null); sink.play()
                feed(sink, pcm(rate / 100, 1), 0)
                end(sink)
                assertEquals(highest, dac.opened)
                if (highest == rate) assertArrayEquals(pcm(rate / 100, 1).array(), dac.bytes())
                else assertEquals(rate / 200.0, dac.bytes().size / 6.0, 1.0)
            } finally { sink.reset() }
        }
    }

    // the player comes by every 10 ms, and what is queued longer hears of the volume late
    @Test fun oneVisitLeavesEnoughMusicForAHighRateAndNotTooMuch() {
        for ((source, highest) in listOf(44_100 to 352_800, 48_000 to 384_000, 96_000 to 384_000, 192_000 to 384_000, 768_000 to 768_000)) {
            val dac = Dac(intArrayOf(highest))
            val sink = GaplessAudioSink(sink(Android(), allowed = false) { dac }, { 0 })
            try {
                sink.configure(format(source), 0, null)
                // nothing plays, so nothing leaves the queue
                val song = pcm(source / 5, 1)
                assertFalse(sink.handleBuffer(song, 0, 1))
                assertEquals(highest, dac.opened)
                // the volume counts for all that isn't queued yet
                sink.setVolume(0f)
                sink.play()
                feed(sink, song, 0)
                end(sink)
                val out = dac.bytes()
                assertEquals(highest / 5.0, out.size / 6.0, 2.0)
                val ms = (out.indices step 6).count { kotlin.math.abs(value(out, it)) > 50 } * 1_000.0 / highest
                assertTrue("$source to $highest: $ms ms", ms in 15.0..35.0)
            } finally { sink.reset() }
        }
    }

    private fun value(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 255) or (bytes[at + 1].toInt() and 255 shl 8) or (bytes[at + 2].toInt() shl 16)

    private fun sink(android: Android, allowed: Boolean, factory: () -> UsbPcmTransport) =
        ProcessedUsbAudioSink(android.delegate, UsbGraphProcessor(PrecisionBlockProcessor(), { OutputRatePolicy() }), factory, allowed)

    private fun format(rate: Int = 48_000, encoding: Int = C.ENCODING_PCM_24BIT) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(encoding).setChannelCount(2).setSampleRate(rate).build()

    private fun pcm(frames: Int, seed: Int): ByteBuffer = ByteBuffer.allocate(frames * 6).apply {
        repeat(frames * 2) { i -> val value = seed * 100_000 + i; repeat(3) { put((value shr (8 * it)).toByte()) } }
        flip()
    }

    private fun feed(sink: AudioSink, buffer: ByteBuffer, timeUs: Long) = await { sink.handleBuffer(buffer, timeUs, 1) }
    private fun end(sink: AudioSink) = await { sink.playToEndOfStream(); sink.isEnded }
    private fun await(check: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (!check()) { assertTrue("the sink must go on", System.nanoTime() < until); Thread.sleep(1) }
    }

    private class Dac(private val rates: IntArray = intArrayOf(48_000)) : UsbPcmTransport {
        @Volatile var opened = 0
        private val written = ByteArrayOutputStream()
        fun bytes(): ByteArray = synchronized(written) { written.toByteArray() }
        override fun capabilities(source: Format) = UsbPcmCapabilities(rates, 24, 32)
        override fun start(format: Format) { opened = format.sampleRate }
        override fun write(bytes: ByteArray, encoding: Int) = synchronized(written) { written.write(bytes) }
        override fun finish() = Unit
        override fun status() = UsbPcmStatus(bytes().size / 6L)
        override fun interrupt() = Unit
        override fun close() = Unit
    }

    /** android's own output; refuses one sample rate if asked to. as in media3, a finished track only plays again after a flush */
    private class Android(private val refused: Int = 0) {
        val samples = ByteArrayOutputStream()
        var playing = false
        private var ended = false
        val delegate = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, arguments ->
            when (method.name) {
                "configure" -> { val format = arguments[0] as Format
                    if (format.sampleRate == refused) throw AudioSink.ConfigurationException("refused", format) else null }
                "handleBuffer" -> { check(!ended) { "a finished track stands still" }
                    val input = arguments[0] as ByteBuffer; samples.write(ByteArray(input.remaining()).also(input::get)); true }
                "flush", "reset" -> { ended = false; null }
                "play" -> { playing = true; null }
                "pause" -> { playing = false; null }
                "playToEndOfStream" -> { ended = true; null }
                "isEnded" -> ended
                "getCurrentPositionUs" -> AudioSink.CURRENT_POSITION_NOT_SET
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } as AudioSink
    }
}
