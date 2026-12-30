package com.aurora.music.playback.engine

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.random.Random

class PrecisionEngineTest {
    private val stereo = AudioStreamFormat(48_000, ChannelLayout.STEREO)

    @Test fun everyIntegerBoundaryRoundTripsExactlyIncludingLeastSignificantBits() {
        for (encoding in listOf(PcmEncoding.SIGNED_16_LE, PcmEncoding.SIGNED_24_LE, PcmEncoding.SIGNED_32_LE)) {
            val random = Random(91023)
            val input = ByteArray(1024 * 2 * encoding.bytesPerSample) { random.nextInt(256).toByte() }
            // Include signed minimum, maximum, zero, and +/- one in every integer format.
            val bits = encoding.integerBits
            val edge = longArrayOf(-(1L shl (bits - 1)), (1L shl (bits - 1)) - 1, 0, 1, -1)
            edge.forEachIndexed { i, value ->
                repeat(encoding.bytesPerSample) { byte -> input[i * encoding.bytesPerSample + byte] = (value shr (byte * 8)).toByte() }
            }
            val output = run(input, encoding)
            assertArrayEquals(encoding.name, input, output)
        }
    }

    @Test fun float32RoundTripPreservesFiniteDecoderValuesAndSignedZero() {
        val values = floatArrayOf(-0f, 0f, Float.MIN_VALUE, -Float.MIN_VALUE, 0.25f, 1.25f, -3.5f, Float.MAX_VALUE)
        val input = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach(input::putFloat)
        assertArrayEquals(input.array(), run(input.array(), PcmEncoding.FLOAT_32_LE))
    }

    @Test fun integerOutputQuantizesOnlyAtFinalBoundary() {
        val block = AudioBlock(stereo, 2)
        block.begin(2); doubleArrayOf(2.0, -2.0, 1.0 / 65536, -1.0 / 65536).copyInto(block.samples)
        val output = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        PcmBoundary.encode(block, PcmEncoding.SIGNED_16_LE, output)
        output.flip()
        assertEquals(32767.toShort(), output.short); assertEquals((-32768).toShort(), output.short)
        assertEquals(1.toShort(), output.short); assertEquals(0.toShort(), output.short)
    }

    @Test fun tpdfDitherIsDeterministicAndRemainsWithinOneLsbAtSilence() {
        val block = AudioBlock(stereo, 1024); block.begin(1024)
        val a = ByteBuffer.allocate(4096); val b = ByteBuffer.allocate(4096)
        PcmBoundary.encode(block, PcmEncoding.SIGNED_16_LE, a, TpdfDither(733))
        PcmBoundary.encode(block, PcmEncoding.SIGNED_16_LE, b, TpdfDither(733))
        assertArrayEquals(a.array(), b.array())
        a.flip(); a.order(ByteOrder.LITTLE_ENDIAN)
        var nonzero = 0
        while (a.hasRemaining()) { val value = a.short.toInt(); assertTrue(value in -1..1); if (value != 0) nonzero++ }
        assertTrue(nonzero in 300..800)
    }

    @Test fun binary64SamplesAreNotNarrowed() {
        val precise = 1.0 + 2.0.pow(-40)
        val input = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putDouble(precise).putDouble(-precise).array()
        assertArrayEquals(input, run(input, PcmEncoding.FLOAT_64_LE))
    }

    @Test fun anUnstableBiquadIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { BiquadCoefficients(1.0, 0.0, 0.0, 2.0, 0.0) }
    }

    @Test fun nonFiniteDecoderSamplesBecomeSilence() {
        val bytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY).putFloat(0.25f).putFloat(-0.25f).array()
        val out = ByteBuffer.wrap(run(bytes, PcmEncoding.FLOAT_32_LE)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0f, out.float, 0f); assertEquals(0f, out.float, 0f)
        assertEquals(0.25f, out.float, 0f); assertEquals(-0.25f, out.float, 0f)
    }

    private fun run(bytes: ByteArray, encoding: PcmEncoding): ByteArray {
        val frames = bytes.size / (encoding.bytesPerSample * 2)
        val block = AudioBlock(stereo, frames)
        block.begin(frames)
        PcmBoundary.decode(ByteBuffer.wrap(bytes), encoding, block)
        val output = ByteBuffer.allocate(bytes.size)
        PcmBoundary.encode(block, encoding, output)
        return output.array()
    }
}
