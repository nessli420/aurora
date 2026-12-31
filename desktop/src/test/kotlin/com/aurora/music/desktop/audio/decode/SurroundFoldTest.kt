package com.aurora.music.desktop.audio.decode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class SurroundFoldTest {
    @get:Rule val temp = TemporaryFolder()
    private val fiveOne = 0x3FL
    private val half = sqrt(0.5)

    @Test fun fiveOneLosesThreeDecibelsNotSeven() {
        val matrix = checkNotNull(SurroundFold.matrix(fiveOne))
        assertArrayEquals(doubleArrayOf(half, 0.0, 0.5, 0.0, 0.5, 0.0, 0.0, half, 0.5, 0.0, 0.0, 0.5), matrix, 1e-12)
        assertEquals(-3.01, 20 * log10(matrix[0]), 0.01)
        // six unrelated channels of one level come out at that level
        assertEquals(1.0, matrix.take(6).sumOf { it * it }, 1e-12)
    }

    @Test fun placesAreReadFromTheMask() {
        // left, right and bass only: nothing is added up, so nothing is turned down
        assertArrayEquals(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), SurroundFold.matrix(0b1011), 1e-12)
        val sevenOne = checkNotNull(SurroundFold.matrix(0x63F))
        assertEquals(1 / sqrt(2.5), sevenOne[0], 1e-12)
        assertEquals(half / sqrt(2.5), sevenOne[6], 1e-12)
        assertEquals(0.0, sevenOne[7], 0.0)
        assertNull("a place nobody knows the side of", SurroundFold.matrix(1L shl 40))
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
