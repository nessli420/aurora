package com.aurora.music.playback.lossless

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.exoplayer.source.BundledExtractorsAdapter
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.aurora.music.playback.CountedExtractor
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Loads the way the player does: piece by piece, from another place when the extractor asks for it. */
internal class LoadedExtractor(private val file: ByteArray, private val lengthKnown: Boolean = true) : ExtractorOutput, TrackOutput {
    val extractor = LosslessExtractor()
    lateinit var format: Format
    lateinit var map: SeekMap
    val times = ArrayList<Long>()
    val heard = ByteArrayOutputStream()
    var opened = 0
    private var input = open(0)

    init { check(extractor.sniff(input)); extractor.init(this); input = open(0) }

    private fun open(from: Long): DefaultExtractorInput {
        // files and servers refuse this
        check(from <= file.size) { "$from is behind the end" }
        opened++
        var at = from.toInt()
        val reader = DataReader { into, offset, length ->
            if (at >= file.size) C.RESULT_END_OF_INPUT else minOf(length, file.size - at, 5000).also { System.arraycopy(file, at, into, offset, it); at += it }
        }
        return DefaultExtractorInput(reader, from, if (lengthKnown) file.size.toLong() else C.LENGTH_UNSET.toLong())
    }

    fun play(most: Int = Int.MAX_VALUE) {
        val holder = PositionHolder()
        while (heard.size() < most) when (extractor.read(input, holder)) {
            Extractor.RESULT_END_OF_INPUT -> return
            Extractor.RESULT_SEEK -> input = open(holder.position)
        }
    }

    fun seek(timeUs: Long) {
        val point = map.getSeekPoints(timeUs).first
        input = open(point.position)
        extractor.seek(point.position, timeUs)
        times.clear(); heard.reset()
    }

    override fun track(id: Int, type: Int): TrackOutput = this
    override fun endTracks() = Unit
    override fun seekMap(seekMap: SeekMap) { map = seekMap }
    override fun format(format: Format) { this.format = format }
    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("unused")
    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { heard.write(data.data, data.position, length); data.skipBytes(length) }
    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
}

class LosslessExtractorTest {
    // 24 bits at 96 kHz, with the sound behind a picture that nobody needs
    private fun aiff(frames: Int): ByteArray {
        fun chunk(id: String, body: ByteArray) = id.toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + body + ByteArray(body.size % 2)
        val common = ByteBuffer.allocate(18).putShort(2).putInt(frames).putShort(24).putShort((16383 + 16).toShort()).putLong(96_000L shl 47).array()
        val sound = ByteArray(8 + frames * 6) { if (it < 8) 0 else ((it - 8) * 31 shr 2).toByte() }
        val body = "AIFF".toByteArray() + chunk("COMM", common) + chunk("APPL", ByteArray(300_001)) + chunk("SSND", sound)
        return "FORM".toByteArray() + ByteBuffer.allocate(4).putInt(body.size).array() + body
    }
    private fun byte(at: Int) = (at / 3 * 3 + 2 - at % 3).let { (it * 31 shr 2).toByte() }

    @Test fun aiffPlaysAndSeeks() {
        val frames = 50_000
        for (known in listOf(true, false)) for (tag in listOf(ByteArray(0), "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 2, 0) + ByteArray(256))) {
            val player = LoadedExtractor(tag + aiff(frames), known)
            player.play()
            assertEquals("audio/raw", player.format.sampleMimeType)
            assertEquals("audio/x-aiff", player.format.containerMimeType)
            assertEquals(C.ENCODING_PCM_24BIT, player.format.pcmEncoding)
            assertEquals(96_000, player.format.sampleRate)
            assertEquals(LosslessSourceInfo("AIFF", 24, false, false), LosslessSourceInfo.from(player.format))
            assertTrue(player.map.isSeekable)
            assertEquals(frames * 1_000_000L / 96_000, player.map.durationUs)
            // little endian now
            assertArrayEquals(ByteArray(frames * 6) { byte(it) }, player.heard.toByteArray())
            assertEquals(0L, player.times.first())
            player.seek(250_000)
            player.play()
            assertEquals(250_000L, player.times.first())
            assertArrayEquals(ByteArray((frames - 24_000) * 6) { byte(24_000 * 6 + it) }, player.heard.toByteArray())
        }
    }

    // monkey's audio with nothing but silence, each frame of 73728 samples followed by [gap] bytes of no meaning
    private fun silence(frames: Int, gap: Int = 0): ByteArray {
        val size = 16 + gap
        val file = ByteBuffer.allocate(76 + frames * (4 + size)).order(ByteOrder.LITTLE_ENDIAN).put("MAC ".toByteArray()).putShort(3990).putShort(0)
            .putInt(52).putInt(24).putInt(frames * 4).putInt(0).putInt(frames * size).putInt(0).putInt(0).put(ByteArray(16))
            .putShort(2000).putShort(0).putInt(73_728).putInt(73_728).putInt(frames).putShort(16).putShort(2).putInt(44_100)
        repeat(frames) { file.putInt(76 + frames * 4 + it * size) }
        repeat(frames) { file.putInt(Int.MIN_VALUE).putInt(3).putLong(0).put(ByteArray(gap)) }
        return file.array()
    }

    @Test fun aCutFileIsNeverOpenedBehindItsEnd() {
        val whole = silence(20, gap = 300_000)
        // the start of the eleventh frame is there, the twelfth begins further away than anybody would read over
        val player = LoadedExtractor(whole.copyOf(76 + 80 + 10 * 300_016 + 100_000))
        player.play()
        assertEquals(11 * 73_728 * 4, player.heard.size())
        assertEquals(11 * 73_728L * 1_000_000 / 44_100, player.map.durationUs)
        for (share in listOf(50, 90, 100)) {
            player.seek(player.map.durationUs * share / 100)
            player.play()
            assertEquals(share == 100, player.heard.size() == 0)
        }
        player.seek(20 * 73_728L * 1_000_000 / 44_100)
        player.play()
        assertEquals(0, player.heard.size())
    }

    // the same questions at the same moments as in ProgressiveMediaPeriod
    @Test fun longSilenceStopsForTheLoadControl() {
        val file = silence(100)
        var heard = 0L
        val output = object : ExtractorOutput, TrackOutput {
            override fun track(id: Int, type: Int): TrackOutput = this
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
            override fun format(format: Format) = Unit
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("unused")
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { heard += length; data.skipBytes(length) }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
        }
        val adapter = BundledExtractorsAdapter { arrayOf<Extractor>(LosslessExtractor()) }
        val extractor = CountedExtractor(adapter)
        val holder = PositionHolder()
        fun connect(from: Long) {
            var at = from.toInt()
            val reader = DataReader { into, offset, length ->
                if (at >= file.size) C.RESULT_END_OF_INPUT else minOf(length, file.size - at).also { System.arraycopy(file, at, into, offset, it); at += it }
            }
            adapter.init(reader, Uri.EMPTY, emptyMap(), from, file.size.toLong(), extractor.opened(from, output))
        }
        var questions = 0
        var before = 0L
        var most = 0L
        var position = 0L
        connect(0)
        while (true) {
            val result = extractor.read(holder)
            val at = extractor.currentInputPosition
            if (at > position + (1 shl 20)) { position = at; questions++; most = maxOf(most, heard - before); before = heard }
            // where a broken load goes on is a place in the file
            assertTrue(extractor.currentInputPosition <= file.size)
            if (result == Extractor.RESULT_END_OF_INPUT) break
            if (result == Extractor.RESULT_SEEK) { position = holder.position; connect(position) }
        }
        assertEquals(100L * 73_728 * 4, heard)
        // a new connection starts the count again
        assertTrue("$most bytes at once", most <= 2 shl 20)
        assertTrue("$questions questions", questions >= 27)
    }

    @Test fun otherFilesAreLeftToTheOthers() {
        for (file in listOf("RIFF....WAVEfmt ", "FORM....8SVXVHDR", "fLaC............", "ID3", "ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0004abcdfLaC............")) {
            val bytes = file.toByteArray(Charsets.ISO_8859_1)
            var at = 0
            val input = DefaultExtractorInput({ into, offset, length ->
                if (at == bytes.size) C.RESULT_END_OF_INPUT else minOf(length, bytes.size - at).also { System.arraycopy(bytes, at, into, offset, it); at += it }
            }, 0, bytes.size.toLong())
            assertFalse(file, LosslessExtractor().sniff(input))
        }
    }
}
