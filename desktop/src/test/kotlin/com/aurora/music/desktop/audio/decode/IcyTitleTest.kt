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
            exchange.responseHeaders.add("icy-metaint", ICY_METAINT.toString())
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.write(icyStream(loopedMp3(8)) { "StreamTitle='Señor Band - Don't Stop';StreamUrl='';" })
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
        val audio = loopedMp3(8)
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
}

internal const val ICY_METAINT = 4096

internal fun loopedMp3(times: Int): ByteArray {
    val mp3 = TestAssets.file("gapless.mp3").readBytes()
    return ByteArrayOutputStream().also { out -> repeat(times) { out.write(mp3) } }.toByteArray()
}

// a metadata block after every ICY_METAINT bytes of audio, as shoutcast and icecast send it; metadata(n) is the nth block
internal fun icyStream(audio: ByteArray, metadata: (Int) -> String): ByteArray {
    val out = ByteArrayOutputStream()
    var offset = 0
    var index = 0
    while (offset < audio.size) {
        val n = minOf(ICY_METAINT, audio.size - offset)
        out.write(audio, offset, n)
        offset += n
        if (n < ICY_METAINT) break
        val text = metadata(index++).toByteArray(Charsets.UTF_8)
        val blocks = (text.size + 15) / 16
        out.write(blocks)
        out.write(text)
        out.write(ByteArray(blocks * 16 - text.size))
    }
    return out.toByteArray()
}
