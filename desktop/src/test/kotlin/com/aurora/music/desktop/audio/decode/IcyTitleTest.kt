package com.aurora.music.desktop.audio.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class IcyTitleTest {
    @Test fun aRadioStreamNamesItsSongWhilePlaying() {
        val asked = CopyOnWriteArrayList<String?>()
        TestServer { exchange ->
            asked += exchange.requestHeaders.getFirst("Icy-MetaData")
            exchange.responseHeaders.add("Content-Type", "audio/mpeg")
            exchange.responseHeaders.add("icy-metaint", METAINT.toString())
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(icyStream(radioAudio(), "StreamTitle='Señor Band - Don't Stop';StreamUrl='';"))
        }.use { server ->
            FfmpegDecoder.open("${server.base}/stream.mp3").use { decoder ->
                decoder.read(DoubleArray(2000), 1000)
                assertEquals("Señor Band - Don't Stop", decoder.streamTitle)
                decodeAll(decoder)
            }
        }
        assertEquals("1", asked.first())
    }

    @Test fun aStreamWithoutIcyNamesNothing() {
        val audio = radioAudio()
        TestServer { exchange ->
            exchange.sendResponseHeaders(200, audio.size.toLong())
            exchange.responseBody.write(audio)
        }.use { server ->
            FfmpegDecoder.open("${server.base}/plain.mp3").use { decoder ->
                decodeAll(decoder)
                assertNull(decoder.streamTitle)
            }
        }
    }

    @Test fun theTitleComesOutOfTheMetadataBlock() {
        assertEquals("A - B", icyStreamTitle("StreamTitle='A - B';StreamUrl='http://x';"))
        assertEquals("It's Here", icyStreamTitle("StreamTitle='It's Here';\u0000\u0000\u0000"))
        assertEquals("Last", icyStreamTitle("StreamTitle='Last';"))
        assertNull(icyStreamTitle("StreamTitle='';"))
        assertNull(icyStreamTitle("StreamUrl='x';"))
    }

    @Test fun latinOneTitlesStillRead() {
        assertEquals("Café", decodeIcy("Café".toByteArray(Charsets.UTF_8)))
        assertEquals("Café", decodeIcy("Café".toByteArray(Charsets.ISO_8859_1)))
    }

    private fun radioAudio(): ByteArray {
        val mp3 = TestAssets.file("gapless.mp3").readBytes()
        return ByteArrayOutputStream().also { out -> repeat(8) { out.write(mp3) } }.toByteArray()
    }

    // a metadata block after every METAINT bytes of audio, as shoutcast and icecast send it
    private fun icyStream(audio: ByteArray, metadata: String): ByteArray {
        val text = metadata.toByteArray(Charsets.UTF_8)
        val blocks = (text.size + 15) / 16
        val block = byteArrayOf(blocks.toByte()) + text + ByteArray(blocks * 16 - text.size)
        val out = ByteArrayOutputStream()
        var offset = 0
        while (offset < audio.size) {
            val n = minOf(METAINT, audio.size - offset)
            out.write(audio, offset, n)
            offset += n
            if (n == METAINT) out.write(block)
        }
        return out.toByteArray()
    }

    private companion object {
        const val METAINT = 4096
    }
}
