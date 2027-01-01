package com.aurora.music.playback.network.audio

import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.network.PcmForm
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** files put together here from what the formats' own descriptions say. */
class CodedAudioTest {
    private fun file(bytes: ByteArray, block: (File) -> Unit) {
        val file = File.createTempFile("aurora-coded-", ".audio")
        try { file.writeBytes(bytes); block(file) } finally { file.delete() }
    }
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    // 128 kbit/s at 44.1 kHz: 417 bytes a frame, 320 at 48 kHz: 960, and 64 at 22.05 kHz: 208
    private val cd = bytes(0xff, 0xfb, 0x90, 0x00) + ByteArray(413)
    private val high = bytes(0xff, 0xfb, 0xe4, 0x00) + ByteArray(956)
    private val low = bytes(0xff, 0xf3, 0x80, 0x00) + ByteArray(204)
    private fun times(count: Int, frame: ByteArray) = ByteArrayOutputStream().also { out -> repeat(count) { out.write(frame) } }.toByteArray()

    @Test fun anMp3IsAsLongAsItsFrames() {
        file(times(1_000, cd)) { assertEquals(1_000 * 1_152 * 1_000L / 44_100, CodedAudio.mpegMs(it)) }
        file(times(250, high)) { assertEquals("24 ms each", 6_000L, CodedAudio.mpegMs(it)) }
        file(times(1_000, low)) { assertEquals(1_000 * 576 * 1_000L / 22_050, CodedAudio.mpegMs(it)) }
        // 320 and 128 kbit/s in turns, as a file of varying bitrate has them
        val loud = bytes(0xff, 0xfb, 0xe0, 0x00) + ByteArray(1_040)
        file(times(500, cd + loud)) { assertEquals(1_000 * 1_152 * 1_000L / 44_100, CodedAudio.mpegMs(it)) }
    }

    @Test fun tagsJunkAndACutEndDoNotCount() {
        // a size of 300 in the seven bit groups of a tag
        val tag = "ID3".toByteArray() + bytes(4, 0, 0, 0, 0, 2, 44) + ByteArray(300) { 0xff.toByte() }
        val junk = ByteArray(5_000) { (it * 7).toByte() }
        val song = tag + times(400, cd) + junk + times(100, cd) + cd.copyOf(200) + "TAG".toByteArray() + ByteArray(125)
        file(song) { assertEquals(500 * 1_152 * 1_000L / 44_100, CodedAudio.mpegMs(it)) }
        file(ByteArray(20_000) { (it * 31).toByte() }) { assertEquals(0L, CodedAudio.mpegMs(it)) }
        file(ByteArray(0)) { assertEquals(0L, CodedAudio.mpegMs(it)) }
    }

    private fun crc8(data: ByteArray): Int = data.fold(0) { start, value ->
        (7 downTo 0).fold(start) { sum, bit -> (sum shl 1 and 255) xor if ((sum shr 7) xor (value.toInt() shr bit and 1) == 1) 7 else 0 }
    }
    // mono, 16 bits, every sample the same. the number is written as utf-8 does it
    private fun flacFrame(number: Int): ByteArray {
        val head = bytes(0xff, 0xf8, 0xc9, 0x08) + String(Character.toChars(number)).toByteArray()
        return head + crc8(head).toByte() + bytes(0, 0x12, 0x34, 0, 0)
    }
    private fun flac(frames: Int, blocks: Int): ByteArray {
        val samples = frames * 4_096L
        val info = bytes(0x10, 0, 0x10, 0, 0, 0, 0, 0, 0, 0) + bytes(0x0a, 0xc4, 0x40, 0xf0 or (samples shr 32).toInt()) +
            ByteArray(4) { (samples shr (24 - 8 * it)).toByte() } + ByteArray(16)
        return "fLaC".toByteArray() + bytes(0x80, 0, 0, 34) + info + ByteArrayOutputStream().also { out -> repeat(blocks) { out.write(flacFrame(it)) } }.toByteArray()
    }

    @Test fun aFlacThatWasCutOffEndsWithItsLastFrame() {
        file(flac(3_000, 3_000)) { assertEquals(3_000 * 4_096L, CodedAudio.flacFrames(it)) }
        file(flac(3_000, 1_200)) { assertEquals(1_200 * 4_096L, CodedAudio.flacFrames(it)) }
        file(flac(3_000, 100) + ByteArray(20)) { assertEquals(100 * 4_096L, CodedAudio.flacFrames(it)) }
        file(flac(3_000, 0) + ByteArray(50_000) { (it * 31).toByte() }) { assertEquals(0L, CodedAudio.flacFrames(it)) }
    }

    @Test fun onlyAClearDifferenceReplacesWhatTheFileStates() {
        assertEquals(200_000L, CodedAudio.lengthMs(200_000, 200_026))
        assertEquals(120_000L, CodedAudio.lengthMs(200_000, 120_000))
        assertEquals(200_000L, CodedAudio.lengthMs(200_000, 0))
        assertEquals(700L, CodedAudio.lengthMs(0, 700))
    }

    @Test fun aLosslessFileTellsItsDepth() {
        val cd = flac(1, 0)
        assertEquals(16, CodedAudio.losslessBits("audio/flac", cd))
        val deep = cd.copyOf().also { it[20] = 0x43; it[21] = 0x70 }
        assertEquals(24, CodedAudio.losslessBits("audio/flac", deep))
        // 4096 samples a packet, version 0, 24 bits, 40, 10, 14, 2 channels
        val alac = bytes(0, 0, 0x10, 0, 0, 24, 40, 10, 14, 2, 0, 255) + ByteArray(8) + bytes(0, 1, 0x77, 0)
        assertEquals(24, CodedAudio.losslessBits("audio/alac", alac))
        assertEquals(0, CodedAudio.losslessBits("audio/mpeg", alac))
        assertEquals(0, CodedAudio.losslessBits("audio/alac", ByteArray(0)))
    }

    @Test fun samplesOfAKnownDepthComeOutOfAFloatDecoderUnchanged() {
        val source = ShortArray(8_192) { (it * 7_919 % 65_536 - 32_768).toShort() }
        val form = PcmForm(44_100, 16, "audio/wav")
        val bits = CodedAudio.losslessBits("audio/flac", flac(1, 0))
        val plan = NetworkOutputPlan(44_100, bits, 2, processed = false, form, OutputRatePolicy())
        assertFalse(plan.changed)
        val file = File.createTempFile("aurora-coded-", ".wav")
        try {
            NetworkWaveWriter(file, 44_100, dither = plan.dither).use { writer ->
                val block = AudioBlock(AudioStreamFormat(44_100, ChannelLayout.STEREO), 4_096)
                block.begin(4_096)
                for (i in source.indices) block.samples[i] = (source[i] / 32_768f).toDouble()
                writer.write(block)
                writer.finish()
            }
            val out = ByteBuffer.wrap(file.readBytes(), 44, 16_384).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            assertArrayEquals(source, ShortArray(8_192) { out.get(it) })
        } finally { file.delete() }
    }
}
