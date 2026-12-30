package com.aurora.music.playback.loudness

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel

class GainTagReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val wanted = GainTags(-6.2f, 1.5f, .98f, 1.02f)
    private val values = listOf("REPLAYGAIN_TRACK_GAIN" to "-6.20 dB", "replaygain_album_gain" to "+1,50 dB",
        "REPLAYGAIN_TRACK_PEAK" to "0.980000", "REPLAYGAIN_ALBUM_PEAK" to "1.02")

    private fun read(bytes: ByteArray): GainTags? {
        val file = folder.newFile().apply { writeBytes(bytes) }
        return FileChannel.open(file.toPath()).use(GainTagReader::read)
    }
    private fun bytes(write: ByteArrayOutputStream.() -> Unit) = ByteArrayOutputStream().apply(write).toByteArray()
    private fun ByteArrayOutputStream.text(value: String) = write(value.toByteArray(Charsets.ISO_8859_1))
    private fun ByteArrayOutputStream.big(value: Int, count: Int = 4) { for (i in count - 1 downTo 0) write(value ushr i * 8) }
    private fun ByteArrayOutputStream.little(value: Int, count: Int = 4) { for (i in 0 until count) write(value ushr i * 8) }
    private fun ByteArrayOutputStream.safe(value: Int) { for (i in 3 downTo 0) write(value ushr i * 7 and 127) }

    private fun comments(pairs: List<Pair<String, String>> = values) = bytes {
        little(6); text("vendor"); little(pairs.size + 1)
        for ((key, value) in listOf("TITLE" to "Song") + pairs) { val line = "$key=$value".toByteArray(); little(line.size); write(line) }
    }
    private fun id3(version: Int, encoding: Int = 0, picture: Int = 0) = bytes {
        val body = bytes {
            if (picture > 0) { text("APIC"); if (version == 4) safe(picture) else big(picture); big(0, 2); write(ByteArray(picture) { 7 }) }
            for ((key, value) in values) {
                val content = bytes {
                    write(encoding)
                    when (encoding) {
                        1 -> { write("$key".toByteArray(Charsets.UTF_16)); big(0, 2); write(value.toByteArray(Charsets.UTF_16)) }
                        else -> { text(key); write(0); text(value) }
                    }
                }
                text(if (version == 2) "TXX" else "TXXX")
                when (version) { 2 -> big(content.size, 3); 3 -> { big(content.size); big(0, 2) }; else -> { safe(content.size); big(0, 2) } }
                write(content)
            }
        }
        text("ID3"); write(version); write(0); write(0); safe(body.size + 50); write(body); write(ByteArray(50))
    }

    @Test fun flacIsReadPastItsPicture() {
        val block = comments()
        val file = bytes {
            text("fLaC"); write(0); big(34, 3); write(ByteArray(34)); write(6); big(500_000, 3); write(ByteArray(500_000))
            write(0x84); big(block.size, 3); write(block); write(ByteArray(100))
        }
        assertEquals(wanted, read(file))
        assertEquals(wanted, read(id3(4).copyOf(10).also { it.fill(0, 6, 10) } + file))
    }

    @Test fun everyId3VersionIsRead() {
        for (version in 2..4) assertEquals("version $version", wanted, read(id3(version) + ByteArray(2000)))
        assertEquals(wanted, read(id3(3, encoding = 1) + ByteArray(2000)))
        assertEquals(wanted, read(id3(4, picture = 300_000) + ByteArray(2000)))
    }

    @Test fun vorbisAndOpusAreRead() {
        fun page(serial: Int, vararg packets: ByteArray) = bytes {
            val laces = packets.flatMap { p -> List(p.size / 255) { 255 } + p.size % 255 }
            text("OggS"); write(0); write(0); write(ByteArray(8)); little(serial); little(0); little(0); write(laces.size); laces.forEach(::write)
            packets.forEach(::write)
        }
        val vorbis = bytes { text("\u0003vorbis"); write(comments()); write(1) }
        assertEquals(wanted, read(page(5, bytes { text("\u0001vorbis"); write(ByteArray(23)) }) + page(5, vorbis) + page(5, ByteArray(40))))
        val opus = bytes { text("OpusTags"); write(comments(listOf("R128_TRACK_GAIN" to "-2816", "R128_ALBUM_GAIN" to "-256"))) }
        assertEquals(GainTags(-6f, 4f), read(page(9, bytes { text("OpusHead"); write(ByteArray(11)) }) + page(9, opus)))
    }

    @Test fun mp4IsReadThroughItsAtoms() {
        fun atom(name: String, body: ByteArray) = bytes { big(body.size + 8); text(name); write(body) }
        val items = values.map { (key, value) ->
            atom("----", atom("mean", bytes { big(0); text("com.apple.iTunes") }) + atom("name", bytes { big(0); text(key) }) + atom("data", bytes { big(1); big(0); text(value) }))
        }.reduce(ByteArray::plus)
        val meta = atom("meta", bytes { big(0); write(atom("hdlr", ByteArray(25))); write(atom("ilst", atom("covr", ByteArray(5000)) + items)) })
        assertEquals(wanted, read(atom("ftyp", bytes { text("M4A "); big(0) }) + atom("mdat", ByteArray(3000)) + atom("moov", atom("mvhd", ByteArray(100)) + atom("udta", meta))))
    }

    @Test fun apeTagsDsfAndWaveAreRead() {
        val items = bytes { for ((key, value) in values) { little(value.length); little(0); text(key); write(0); text(value) } }
        val ape = items + bytes { text("APETAGEX"); little(2000); little(items.size + 32); little(values.size); little(0); write(ByteArray(8)) }
        assertEquals(wanted, read(ByteArray(3000) { 3 } + ape))
        assertEquals(wanted, read(ByteArray(3000) { 3 } + ape + bytes { text("TAG"); write(ByteArray(125)) }))
        assertEquals(wanted, read(bytes { text("DSD "); little(28); little(0); little(0); little(0); little(528); little(0); write(ByteArray(500)) } + id3(3)))
        val tag = id3(3)
        assertEquals(wanted, read(bytes { text("RIFF"); little(0); text("WAVE"); text("data"); little(101); write(ByteArray(102)); text("id3 "); little(tag.size); write(tag) }))
    }

    @Test fun filesWithoutALevelOrBrokenOnesSayNothing() {
        assertNull(read(ByteArray(0))); assertNull(read(ByteArray(5000)))
        assertNull(read(bytes { text("fLaC"); write(0x84); big(100_000, 3); little(-1) }))
        assertNull(read(id3(3).copyOf(40)))
        assertNull(read(bytes { text("OggS") }))
        val odd = bytes { text("fLaC"); val block = comments(listOf("REPLAYGAIN_TRACK_GAIN" to "NaN", "REPLAYGAIN_ALBUM_GAIN" to "900 dB")); write(0x84); big(block.size, 3); write(block) }
        assertNull(read(odd))
        val random = java.util.Random(3)
        for (whole in listOf(id3(4) + ByteArray(500), bytes { text("fLaC"); val block = comments(); write(0x84); big(block.size, 3); write(block) }))
            repeat(300) { read(whole.copyOf().also { bytes -> repeat(4) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() } }) }
    }
}
