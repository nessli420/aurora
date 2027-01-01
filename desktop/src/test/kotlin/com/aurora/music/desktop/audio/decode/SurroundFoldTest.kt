package com.aurora.music.desktop.audio.decode

import com.aurora.music.playback.engine.StereoDownmix
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class SurroundFoldTest {
    @get:Rule val temp = TemporaryFolder()
    private val half = sqrt(0.5)

    // what a file without names for its channels is taken for, the same as on android
    @Test fun filesThatDontNameTheirChannelsFollowTheUsualOrder() {
        fun parts(channels: Int, loud: Int): List<Double> {
            val file = temp.newFile()
            file.writeBytes(wavBytes(48_000, channels, 16, 2_000) { _, channel -> if (channel == loud) 8_192 else 0 })
            return FfmpegDecoder.open(file.path).use { decoder ->
                assertEquals(0L, decoder.info.speakers)
                decodeAll(decoder).let { listOf(it[2_000], it[2_001]) }
            }
        }
        val three = StereoDownmix(3).matrix(); val four = StereoDownmix(4).matrix()
        for (channel in 0 until 3) assertArrayEquals("$channel", doubleArrayOf(three[channel] / 4, three[channel + 3] / 4), parts(3, channel).toDoubleArray(), 1e-6)
        for (channel in 0 until 4) assertArrayEquals("$channel", doubleArrayOf(four[channel] / 4, four[channel + 4] / 4), parts(4, channel).toDoubleArray(), 1e-6)
    }

    // the same wav with the speakers named, which takes the longer header
    private fun named(wav: ByteArray, mask: Int): ByteArray {
        val from = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        return ByteBuffer.allocate(wav.size + 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(wav, 0, 4).putInt(from.getInt(4) + 24).put(wav, 8, 8).putInt(40).putShort(0xFFFE.toShort()).put(wav, 22, 14)
            putShort(22).putShort(from.getShort(34)).putInt(mask)
            putInt(1).putShort(0).putShort(0x10).put(byteArrayOf(0x80.toByte(), 0, 0, 0xAA.toByte(), 0, 0x38, 0x9B.toByte(), 0x71))
            put(wav, 36, wav.size - 36)
        }.array()
    }

    @Test fun namedSpeakersCountMoreThanTheirNumber() {
        // 2.1, 3.0 with one channel at the back, 3.1, 5.1 and 7.1
        for (mask in listOf(0xB, 0x107, 0xF, 0x3F, 0x63F)) {
            val channels = Integer.bitCount(mask)
            val matrix = checkNotNull(StereoDownmix.ofMask(mask.toLong())).matrix()
            for (loud in 0 until channels) {
                val file = temp.newFile()
                file.writeBytes(named(wavBytes(48_000, channels, 16, 2_000) { _, channel -> if (channel == loud) 8_192 else 0 }, mask))
                FfmpegDecoder.open(file.path).use { decoder ->
                    assertEquals(mask.toLong(), decoder.info.speakers)
                    val out = decodeAll(decoder)
                    assertArrayEquals("$mask $loud", doubleArrayOf(matrix[loud] / 4, matrix[loud + channels] / 4), doubleArrayOf(out[2_000], out[2_001]), 1e-6)
                }
            }
        }
    }

    private fun decode(frames: Int, seekTo: Long = 0, sample: (Int, Int) -> Number): DoubleArray {
        val file = temp.newFile()
        file.writeBytes(wavBytes(48_000, 6, 16, frames, sample = sample))
        return FfmpegDecoder.open(file.path).use { decoder ->
            if (seekTo > 0) decoder.seekToFrame(seekTo)
            decodeAll(decoder)
        }
    }

    @Test fun everyFrameStaysInItsPlace() {
        val random = Random(5)
        val noise = IntArray(9_000) { random.nextInt(-8_000, 8_000) }
        for (frames in listOf(50, 9_000)) {
            val out = decode(frames) { frame, channel -> if (channel == 0) noise[frame] else 0 }
            assertEquals(frames * 2, out.size)
            for (i in 0 until frames) assertEquals("frame $i of $frames", noise[i] / 32_768.0 * half, out[i * 2], 1e-9)
        }
        val later = decode(9_000, seekTo = 4_321) { frame, channel -> if (channel == 0) noise[frame] else 0 }
        assertEquals((9_000 - 4_321) * 2, later.size)
        assertEquals(noise[4_321] / 32_768.0 * half, later[0], 1e-9)
    }

    @Test fun allChannelsAtFullScaleAreHeldInsteadOfClipped() {
        val out = decode(9_600) { frame, _ -> (sin(2 * PI * 1_000 * frame / 48_000) * 32_767).roundToInt() }
        val peak = out.maxOf { abs(it) }
        assertTrue("$peak", peak in 0.95..1.0)
        // still a sine, which a clipped one is not
        val steady = out.copyOfRange(9_600, 19_200)
        assertEquals(half, sqrt(steady.sumOf { it * it } / steady.size) / steady.maxOf { abs(it) }, 0.005)
    }
}
