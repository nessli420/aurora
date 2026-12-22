package com.aurora.music.playback.dsd

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random

@UnstableApi
class DsdExtractorDeviceTest {
    @Test fun rawOutputRetainsBitsAndExactSeekOriginWithoutPcmConversion() {
        val random = Random(15)
        val channels = Array(2) { ByteArray(12345).also(random::nextBytes) }
        val expected = ByteArray(channels[0].size * 2) { channels[it % 2][it / 2] }
        for (rate in DsdFormat.supportedBitRates) for (bytes in listOf(DsdFixtures.dsf(channels, rate),
            DsdFixtures.dsf(channels, rate, lsb = false), DsdFixtures.dff(channels, rate))) {
            val harness = Harness(bytes, raw = true)
            try {
                harness.finish()
                assertArrayEquals(expected, harness.output.samples.toByteArray())
                assertEquals(RawDsdAudioRenderer.MIME, harness.output.format!!.sampleMimeType)
                assertEquals(C.ENCODING_INVALID, harness.output.format!!.pcmEncoding)
                val duration = harness.output.seekMap!!.durationUs
                val seek = duration / 2
                harness.seek(seek); harness.finish()
                val first = seek * 176400 / 1_000_000 * (rate / 176400) / 8
                assertArrayEquals(expected.copyOfRange(first.toInt() * 2, expected.size), harness.output.samples.toByteArray())
                assertEquals(first * 8 * 1_000_000 / rate, harness.output.timestamps.first())
                harness.seek(duration); harness.finish()
                assertEquals(0, harness.output.samples.size())
            } finally { harness.close() }
        }
    }

    @Test fun dsfBothBitOrdersAndDffProduceIdenticalPcmAndSourceMetadata() {
        for (rate in DsdFormat.supportedBitRates) {
            val random = Random(91)
            val source = Array(2) { ByteArray(12345).also(random::nextBytes) }
            val dsf = Harness(DsdFixtures.dsf(source, rate)); dsf.finish()
            val msb = Harness(DsdFixtures.dsf(source, rate, lsb = false)); msb.finish()
            val dff = Harness(DsdFixtures.dff(source, rate)); dff.finish()
            assertArrayEquals(dsf.output.samples.toByteArray(), msb.output.samples.toByteArray())
            assertArrayEquals(dsf.output.samples.toByteArray(), dff.output.samples.toByteArray())
            for ((harness, name) in listOf(dsf to "DSF", dff to "DFF")) {
                val format = requireNotNull(harness.output.format)
                assertEquals(MimeTypes.AUDIO_RAW, format.sampleMimeType)
                assertEquals(C.ENCODING_PCM_FLOAT, format.pcmEncoding)
                assertEquals(176400, format.sampleRate); assertEquals(2, format.channelCount)
                val info = requireNotNull(DsdSourceInfo.from(format))
                assertEquals(name, info.container); assertEquals(rate, info.bitRate)
                assertEquals(source[0].size * 8L, info.sampleCount)
                assertEquals(source[0].size * 8L * 1_000_000 / rate, requireNotNull(harness.output.seekMap).durationUs)
                val titles = (0 until requireNotNull(format.metadata).length()).map { format.metadata!![it] }.filterIsInstance<TextInformationFrame>()
                assertTrue(titles.any { it.id == "TIT2" && it.values == listOf("$name fixture") })
                assertEquals(((source[0].size * 8L + rate / 176400 - 1) / (rate / 176400) * 8).toInt(), harness.output.samples.size())
                assertEquals(0L, harness.output.timestamps.first())
                assertTrue(harness.output.timestamps.zipWithNext().all { (first, second) -> second > first })
            }
        }
    }

    @Test fun aTagThatGrewOrShrankWithoutTheHeaderKnowingStillPlays() {
        val source = Array(2) { ByteArray(9001).also(Random(17)::nextBytes) }
        val saved = DsdFixtures.dsf(source, title = "Old title")
        val plain = Harness(saved); plain.finish()
        val end = java.nio.ByteBuffer.wrap(saved).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(20).toInt()
        val longer = DsdFixtures.dsf(source, title = "A much longer title than before").let { saved.copyOf(end) + it.copyOfRange(end, it.size) }
        for ((bytes, title) in listOf(longer to "A much longer title than before", saved.copyOf(end) to null)) {
            val edited = Harness(bytes); edited.finish()
            assertArrayEquals(plain.output.samples.toByteArray(), edited.output.samples.toByteArray())
            val tags = requireNotNull(edited.output.format).metadata
            assertEquals(title, tags?.let { all -> (0 until all.length()).map { all[it] }.filterIsInstance<TextInformationFrame>().firstOrNull { it.id == "TIT2" }?.values?.first() })
        }
    }

    @Test fun seekPrerollProducesExactContinuousSuffixIncludingFinalPartialDsfBits() {
        val random = Random(82)
        val source = Array(2) { ByteArray(44001).also(random::nextBytes) }
        for (rate in DsdFormat.supportedBitRates) for (bytes in listOf(
            DsdFixtures.dsf(source, rate, sampleCount = source[0].size * 8L - 3), DsdFixtures.dff(source, rate))) {
            val harness = Harness(bytes); harness.finish()
            val all = harness.output.samples.toByteArray()
            val duration = requireNotNull(harness.output.seekMap).durationUs
            for (time in listOf(0L, duration / 3, duration * 2 / 3)) {
                harness.seek(time); harness.finish()
                val firstFrame = time * 176400 / 1_000_000
                assertArrayEquals(all.copyOfRange(firstFrame.toInt() * 8, all.size), harness.output.samples.toByteArray())
                assertEquals(firstFrame * 1_000_000 / 176400, harness.output.timestamps.first())
            }
            harness.seek(duration); harness.finish()
            assertEquals(0, harness.output.samples.size())
            assertTrue(harness.output.timestamps.isEmpty())
            harness.seek(0); harness.finish()
            assertArrayEquals(all, harness.output.samples.toByteArray())
        }
    }

    @Test fun monoDsfPaddingIsNotDecodedAndMalformedContainersFailBeforeOutput() {
        val source = arrayOf(ByteArray(321) { 0xa5.toByte() })
        val harness = Harness(DsdFixtures.dsf(source, sampleCount = 2561)); harness.finish()
        assertEquals(161 * 4, harness.output.samples.size())
        assertEquals(1, harness.output.format!!.channelCount)
        val dsf = DsdFixtures.dsf(source)
        // a tag that is cut off does no harm, but the audio in front of it has to be whole
        val audioEnd = java.nio.ByteBuffer.wrap(dsf).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(20).toInt()
        val invalid = listOf(dsf.copyOf(audioEnd - 1), DsdFixtures.dff(source, compression = "DST "),
            dsf.copyOf().apply { this[73] = 0 })
        for (bytes in invalid) {
            val rejected = Harness(bytes)
            try { rejected.finish(); fail("Malformed DSD must fail") } catch (_: ParserException) { }
            assertEquals(0, rejected.output.samples.size())
        }
    }

    internal class Harness(private val bytes: ByteArray, raw: Boolean = false) : AutoCloseable {
        val output = Output()
        private val extractor = DsdExtractor(rawOutput = raw).apply { init(output) }
        private var input = inputAt(0)
        init { assertTrue(extractor.sniff(input)); assertEquals(0L, input.position) }
        fun finish() {
            val holder = PositionHolder()
            repeat(10000) {
                when (extractor.read(input, holder)) {
                    Extractor.RESULT_END_OF_INPUT -> return
                    Extractor.RESULT_SEEK -> input = inputAt(holder.position)
                }
            }
            fail("Extractor did not terminate")
        }
        fun seek(timeUs: Long) {
            val point = requireNotNull(output.seekMap).getSeekPoints(timeUs).first
            extractor.seek(point.position, timeUs); input = inputAt(point.position)
            output.samples.reset(); output.timestamps.clear()
        }
        override fun close() = extractor.release()
        private fun inputAt(position: Long): DefaultExtractorInput {
            var cursor = position.toInt()
            val reader = DataReader { target, offset, length ->
                if (cursor == bytes.size) -1 else minOf(length, 37, bytes.size - cursor).also { count ->
                    bytes.copyInto(target, offset, cursor, cursor + count); cursor += count
                }
            }
            return DefaultExtractorInput(reader, position, bytes.size.toLong())
        }
    }

    internal class Output : ExtractorOutput, TrackOutput {
        var format: Format? = null
        var seekMap: SeekMap? = null
        val samples = ByteArrayOutputStream()
        val timestamps = ArrayList<Long>()
        override fun track(id: Int, type: Int): TrackOutput { assertEquals(C.TRACK_TYPE_AUDIO, type); return this }
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("Unexpected reader output")
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buffer = ByteArray(length); data.readBytes(buffer, 0, length); samples.write(buffer)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            assertEquals(C.BUFFER_FLAG_KEY_FRAME, flags); assertEquals(0, offset); assertNull(cryptoData); timestamps += timeUs
        }
    }
}
