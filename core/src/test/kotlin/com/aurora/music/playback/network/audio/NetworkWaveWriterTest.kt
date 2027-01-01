package com.aurora.music.playback.network.audio

import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.PcmEncoding
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.math.abs

class NetworkWaveWriterTest {
    @Test fun shapedNetworkWavePreservesFramesAndContinuesStateAcrossWrites() {
        val large = render(8192, true)
        assertArrayEquals(large, render(17, true))
        val bytes = ByteBuffer.wrap(large).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48000, bytes.getInt(24))
        assertEquals(32768 * 4, bytes.getInt(40))
        bytes.position(44)
        val samples = DoubleArray(32768 * 2) { bytes.short.toDouble() }
        assertEquals(0.0, samples.average(), .0002)
        assertTrue(samples.all { abs(it) < 16 })
        assertEquals(4.05, samples.sumOf { it * it } / samples.size, .2)
        assertFalse(large.contentEquals(render(8192, false)))
    }

    @Test fun samplesOf24BitsAreReadBackByAnotherReader() {
        val values = intArrayOf(0, 1, -1, 8_388_607, -8_388_608, 1_234_567, -7_654_321, 255)
        for (raw in listOf(false, true)) for (rate in listOf(44_100, 192_000)) {
            val file = File.createTempFile("aurora-24-", ".wav")
            try {
                NetworkWaveWriter(file, rate, encoding = PcmEncoding.SIGNED_24_LE, raw = raw).use { writer ->
                    val block = AudioBlock(AudioStreamFormat(rate, ChannelLayout.STEREO), 4)
                    block.begin(4)
                    for (i in values.indices) block.samples[i] = values[i] / 8_388_608.0
                    writer.write(block)
                    writer.finish()
                }
                val format = AudioFormat(rate.toFloat(), 24, 2, true, raw)
                val stream = if (raw) AudioInputStream(file.inputStream().buffered(), format, 4) else AudioSystem.getAudioInputStream(file)
                stream.use {
                    assertEquals(4L, it.frameLength)
                    assertTrue("${it.format}", it.format.matches(format))
                    val bytes = it.readAllBytes()
                    assertArrayEquals(values, IntArray(8) { at ->
                        val three = bytes.copyOfRange(at * 3, at * 3 + 3).let { part -> if (raw) part else part.reversedArray() }
                        java.math.BigInteger(three).toInt()
                    })
                }
                assertEquals(if (raw) 24L else 92L, file.length())
            } finally { file.delete() }
        }
    }

    @Test fun aLongerFrameLeavesLessRoomInTheLimit() {
        assertTrue(NetworkWaveWriter.fits(460_000, 192_000, 24))
        assertFalse(NetworkWaveWriter.fits(470_000, 192_000, 24))
        assertTrue(NetworkWaveWriter.fits(470_000, 192_000, 16))
    }

    private fun render(chunk: Int, shaped: Boolean): ByteArray {
        val file = File.createTempFile("aurora-dither-", ".wav")
        try {
            NetworkWaveWriter(file, dither = if (shaped) OutputDitherMode.NOISE_SHAPED else OutputDitherMode.TPDF).use { writer ->
                val block = AudioBlock(AudioStreamFormat(48000, ChannelLayout.STEREO), chunk)
                var remaining = 32768
                while (remaining > 0) {
                    val count = minOf(chunk, remaining)
                    block.begin(count)
                    writer.write(block)
                    remaining -= count
                }
                writer.finish()
                assertEquals(32768L, writer.framesWritten)
            }
            return file.readBytes()
        } finally { file.delete() }
    }
}
