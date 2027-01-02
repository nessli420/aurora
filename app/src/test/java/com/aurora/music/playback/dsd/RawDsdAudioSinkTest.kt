package com.aurora.music.playback.dsd

import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.exoplayer.audio.AudioSink
import com.aurora.music.playback.usb.UsbPcmCapabilities
import com.aurora.music.playback.usb.UsbPcmStatus
import com.aurora.music.playback.usb.UsbPcmTransport
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.nio.ByteBuffer

class RawDsdAudioSinkTest {
    // the player comes by every 10 ms and brings at most 8192 bytes at a time
    @Test fun oneVisitQueuesMoreThanPlaysUntilTheNext() {
        for (bitRate in listOf(2_822_400, 5_644_800, 11_289_600)) for (wire in DsdWireFormat.entries) {
            val dac = Dac(bitRate / (wire.sourceBytes * 8))
            val sink = RawDsdAudioSink(android(), wire, { dac })
            try {
                sink.configure(format(bitRate), 0, null)
                val song = ByteArray(8192 * 40) { (it * 37 + it / 251).toByte() }
                val buffers = song.toList().chunked(8192).map { ByteBuffer.wrap(it.toByteArray()) }
                // nothing plays, so nothing leaves the queue
                assertTrue(buffers.any { !sink.handleBuffer(it, 0, 1) })
                val ms = buffers.sumOf { it.position() } / 2 * 8 * 1_000.0 / bitRate
                assertTrue("$bitRate $wire: $ms ms", ms >= 15)
                sink.play()
                for (buffer in buffers.filter { it.hasRemaining() || it.position() == 0 }) await { sink.handleBuffer(buffer, 0, 1) }
                await { sink.playToEndOfStream(); sink.isEnded }
                val packer = DsdUsbPacker(2, wire, 4)
                val wanted = ByteArrayOutputStream()
                song.toList().chunked(8192).forEach { wanted.write(packer.pack(it.toByteArray())) }
                wanted.write(packer.finish())
                assertArrayEquals(wanted.toByteArray(), dac.bytes())
            } finally { sink.reset() }
        }
    }

    private fun format(bitRate: Int) = Format.Builder().setSampleMimeType(RawDsdAudioRenderer.MIME).setSampleRate(bitRate).setChannelCount(2)
        .setMetadata(Metadata(DsdSourceInfo("DSF", bitRate, 2, bitRate.toLong()))).build()

    private fun await(check: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (!check()) { assertTrue("the sink must go on", System.nanoTime() < until); Thread.sleep(1) }
    }

    private fun android() = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, _ ->
        check(method.name != "configure" && method.name != "handleBuffer") { "raw dsd reached android's output" }
        when (method.returnType) { java.lang.Boolean.TYPE -> false; java.lang.Integer.TYPE -> 0; java.lang.Long.TYPE -> 0L; else -> null }
    } as AudioSink

    private class Dac(private val rate: Int) : UsbPcmTransport {
        private val written = ByteArrayOutputStream()
        fun bytes(): ByteArray = synchronized(written) { written.toByteArray() }
        override fun capabilities(source: Format) = UsbPcmCapabilities(intArrayOf(rate), 32, 32)
        override fun start(format: Format) = Unit
        override fun write(bytes: ByteArray, encoding: Int) = synchronized(written) { written.write(bytes) }
        override fun finish() = Unit
        override fun status() = UsbPcmStatus(bytes().size / 8L)
        override fun interrupt() = Unit
        override fun close() = Unit
    }
}
