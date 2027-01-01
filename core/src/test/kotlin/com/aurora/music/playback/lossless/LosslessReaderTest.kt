package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wv and tta files are ffmpeg's work, the ape file one that ffmpeg read back. What went into them is calculated here. */
class LosslessReaderTest {
    private class Bytes(private val bytes: ByteArray) : ByteSource {
        override val length get() = bytes.size.toLong()
        override fun read(position: Long, into: ByteArray, offset: Int, count: Int) {
            if (position < 0 || position + count > length) throw EOFException()
            System.arraycopy(bytes, position.toInt(), into, offset, count)
        }
    }

    private fun fixture(name: String) = checkNotNull(javaClass.getResourceAsStream("/lossless/$name")).use { it.readBytes() }

    // a triangle for each channel with a little noise
    private val source = run {
        var seed = 1
        ShortArray(1400) {
            seed = seed * 1103515245 + 12345
            (abs((it / 2 * (37 + it % 2 * 11)) % 4000 - 2000) - 1000 + (seed ushr 28)).toShort()
        }
    }
    private fun pcm(from: Int = 0) = ByteBuffer.allocate((700 - from) * 4).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in from * 2 until 1400) putShort(source[i]) }.array()

    private fun LosslessReader.rest() = ByteArrayOutputStream().also { out ->
        val buffer = ByteArray(info.frameBytes * 123)
        while (true) { val count = read(buffer); if (count == 0) break; out.write(buffer, 0, count * info.frameBytes) }
    }.toByteArray()

    @Test fun everyFormatGivesTheSamplesThatWentIn() {
        for ((name, codec) in listOf("f.wv" to "WAVPACK", "f.tta" to "TTA", "f.ape" to "APE")) {
            // a tag in front moves every place in the file
            for (tag in listOf(ByteArray(0), "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 33) + ByteArray(33))) {
                val reader = checkNotNull(LosslessReader.open(Bytes(tag + fixture(name))))
                assertEquals(codec, reader.info.codec)
                assertEquals(700L, reader.info.frames)
                assertEquals(16, reader.info.bits)
                assertArrayEquals(name, pcm(), reader.rest())
                for (to in listOf(699, 0, 1, 499, 500, 501, 350)) {
                    reader.seek(to.toLong())
                    assertArrayEquals("$name from $to", pcm(to), reader.rest())
                }
            }
        }
    }

    private fun chunk(id: String, body: ByteArray) = id.toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + body + ByteArray(body.size % 2)
    private fun aiff(kind: String?, bits: Int, sound: ByteArray, frames: Int, vararg more: ByteArray, rate: Long = 44_100): ByteArray {
        val exponent = 63 - java.lang.Long.numberOfLeadingZeros(rate)
        val common = ByteBuffer.allocate(18).putShort(1).putInt(frames).putShort(bits.toShort()).putShort((16383 + exponent).toShort()).putLong(rate shl 63 - exponent).array()
        val body = (if (kind == null) "AIFF" else "AIFC").toByteArray() + chunk("COMM", if (kind == null) common else common + kind.toByteArray() + byteArrayOf(0, 0)) +
            more.fold(ByteArray(0), ByteArray::plus) + chunk("SSND", ByteArray(8) + sound)
        return "FORM".toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + body
    }
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test fun aiffKnowsEveryPlainLayout() {
        fun heard(kind: String?, bits: Int, frames: Int, vararg sound: Int) = checkNotNull(LosslessReader.open(Bytes(aiff(kind, bits, bytes(*sound), frames)))).rest()
        assertArrayEquals(bytes(0, 0x7f, 0, 0x80), heard(null, 8, 2, 0x7f, 0x80))
        assertArrayEquals(bytes(0, 0x7f, 0, 0x80), heard("raw ", 8, 2, 0xff, 0x00))
        assertArrayEquals(bytes(2, 1, 0xfe, 0xff), heard(null, 16, 2, 1, 2, 0xff, 0xfe))
        assertArrayEquals(bytes(2, 1, 0xfe, 0xff), heard("sowt", 16, 2, 2, 1, 0xfe, 0xff))
        assertArrayEquals(bytes(3, 2, 1), heard("in24", 16, 1, 1, 2, 3))
        assertArrayEquals(bytes(3, 2, 1), heard("42ni", 16, 1, 3, 2, 1))
        assertArrayEquals(bytes(0xf0, 2, 1), heard("NONE", 20, 1, 1, 2, 0xf0))
        assertArrayEquals(bytes(4, 3, 2, 1), heard("twos", 32, 1, 1, 2, 3, 4))
        assertArrayEquals(bytes(0, 0, 0x80, 0xbf), heard("fl32", 32, 1, 0xbf, 0x80, 0, 0))
        assertArrayEquals(bytes(0, 0, 0x80, 0xbf), heard("FL64", 64, 1, 0xbf, 0xf0, 0, 0, 0, 0, 0, 0))
        assertThrows(UnsupportedLosslessException::class.java) { heard("ima4", 16, 1, 1, 2) }
        val odd = LosslessReader.open(Bytes(aiff(null, 16, ByteArray(10), 5, rate = 37_800)))!!.info
        assertEquals(37_800, odd.sampleRate)
        assertEquals(PcmEncoding.SIGNED_16_LE, odd.encoding)
        // a header that promises more than there is
        assertEquals(5L, LosslessReader.open(Bytes(aiff(null, 16, ByteArray(10), 500)))!!.info.frames)
    }

    @Test fun damageEndsInAnErrorAndNeverInTheWrongFormat() {
        assertNull(LosslessReader.open(Bytes("RIFF....WAVEfmt ".toByteArray())))
        assertNull(LosslessReader.open(Bytes(ByteArray(3))))
        for (name in listOf("f.wv", "f.tta", "f.ape")) {
            val whole = fixture(name)
            for (size in 0 until whole.size step 7) try {
                LosslessReader.open(Bytes(whole.copyOf(size)))?.rest()?.let { assertTrue(it.size <= 2800) }
            } catch (_: java.io.IOException) { }
            // any byte may be wrong
            for (at in whole.indices step 5) try {
                val bytes = whole.copyOf().also { it[at] = (it[at] + 91).toByte() }
                LosslessReader.open(Bytes(bytes))?.takeIf { it.info.frames < 100_000 }?.rest()
            } catch (_: java.io.IOException) { }
        }
    }

    @Test fun nothingIsLookedForBehindTheEndOfACutFile() {
        val whole = fixture("f.ape")
        val second = checkNotNull(LosslessFormats.open(Bytes(whole))).filePosition(500)
        // the second frame of 200 is gone, but for a few bytes that say nothing
        val stream = checkNotNull(LosslessFormats.open(Bytes(whole.copyOf(second.toInt() + 9))))
        assertEquals(500L, stream.info.frames)
        assertTrue(stream.filePosition(699) < second)
        assertArrayEquals(pcm().copyOf(2000), checkNotNull(LosslessReader.open(Bytes(whole.copyOf(second.toInt() + 9)))).rest())
        // half of the second frame is there
        val half = checkNotNull(LosslessReader.open(Bytes(whole.copyOf(second.toInt() + (whole.size - second.toInt()) / 2))))
        assertEquals(700L, half.info.frames)
        assertArrayEquals(pcm().copyOf(2100), half.rest().copyOf(2100))
    }

    private fun apeTag(vararg items: Pair<String, String>): ByteArray {
        val body = items.fold(ByteArray(0)) { all, (name, value) ->
            all + ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toByteArray().size).putInt(if (name == "Cover") 2 else 0).array() + name.toByteArray() + 0 + value.toByteArray()
        }
        return body + ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put("APETAGEX".toByteArray()).putInt(2000).putInt(body.size + 32).putInt(items.size).array()
    }

    @Test fun tagsAreRead() {
        val old = "TAG".toByteArray() + "Old Title".toByteArray().copyOf(30) + "Old Artist".toByteArray().copyOf(30) + ByteArray(30) + "1999".toByteArray() + ByteArray(29) + byteArrayOf(7, 0)
        val tags = LosslessTags.read(Bytes(fixture("f.ape") + apeTag("Title" to "Süß", "Cover" to "binary", "Album Artist" to "A\u0000B") + old))
        assertEquals(mapOf("TITLE" to "Süß", "ALBUM ARTIST" to "A, B", "ARTIST" to "Old Artist", "YEAR" to "1999", "TRACK" to "7"), tags.texts)
        val id3 = "ID3".toByteArray() + ByteArray(20)
        val named = LosslessTags.read(Bytes(aiff(null, 16, ByteArray(10), 5, chunk("NAME", "Caf\u00e9".toByteArray(Charsets.ISO_8859_1)), chunk("AUTH", "Someone".toByteArray()), chunk("ID3 ", id3))))
        assertEquals(mapOf("TITLE" to "Café", "ARTIST" to "Someone"), named.texts)
        assertArrayEquals(id3, named.id3.single())
        assertNotNull(LosslessTags.read(Bytes(ByteArray(0))))
    }
}
