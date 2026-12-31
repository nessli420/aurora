package com.aurora.music.playback.engine

import com.aurora.music.playback.ImpulseResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

class MeasuredRoomTest {
    @get:Rule val folder = TemporaryFolder()
    private val block = MeasuredRoom.BLOCK

    // what the room plays, from the first frame of the input on
    private fun play(room: MeasuredRoom, input: DoubleArray, frames: Int): DoubleArray {
        val result = DoubleArray(frames)
        val fed = DoubleArray(block * 2); val heard = DoubleArray(block * 2)
        for (start in 0 until frames step block) {
            for (i in 0 until block) { fed[i * 2] = input.getOrElse(start + i) { 0.0 }; fed[i * 2 + 1] = fed[i * 2] }
            room.process(fed, heard)
            for (i in 0 until block) if (start + block + i < frames) result[start + block + i] = heard[i * 2]
        }
        return result
    }

    private fun echo(room: MeasuredRoom, frames: Int): Int {
        val out = play(room, doubleArrayOf(1.0), frames)
        return out.indices.maxBy { abs(out[it]) }
    }

    @Test fun bothPartsTogetherAreTheWholeRoom() {
        val random = java.util.Random(2)
        val taps = FloatArray(7_000) { if (it < 40) 0f else (random.nextGaussian() * .1 * exp(-it / 2_000.0)).toFloat() }.also { it[40] = 1f }
        val room = MeasuredRoom.prepare(ImpulseResponse(taps, taps, 48_000), 48_000)
        val input = DoubleArray(5_000) { random.nextGaussian() }
        val expected = DoubleArray(9_000) { n ->
            var sum = 0.0
            for (t in block until taps.size - 40) if (n - t in input.indices) sum += taps[40 + t] * min(1.0, (t - block) / 48.0) * input[n - t]
            sum
        }
        assertArrayEquals(expected, play(room, input, expected.size), 1e-9)
        room.reset()
        assertArrayEquals("nothing stays behind after a seek", expected, play(room, input, expected.size), 1e-9)
    }

    private fun matrix(vararg paths: FloatArray): ImpulseResponse {
        val frames = paths.first().size
        val wav = ByteBuffer.allocate(44 + frames * 16).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + frames * 16); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(3); putShort(4); putInt(48_000); putInt(48_000 * 16); putShort(16); putShort(32)
            put("data".toByteArray()); putInt(frames * 16)
            for (i in 0 until frames) for (path in paths) putFloat(path[i])
        }
        return ImpulseResponse.loadWavResult(folder.newFile().apply { writeBytes(wav.array()) }).getOrThrow()
    }

    @Test fun aRoomRecordedWithTwoSpeakersKeepsThemApart() {
        fun path(direct: Float, echo: Int, gain: Float) = FloatArray(3_000).also { it[100] = direct; it[100 + echo] = gain }
        val impulse = matrix(path(1f, 500, .4f), path(.5f, 600, .2f), path(.4f, 700, .1f), path(.9f, 800, .3f))
        val room = MeasuredRoom.prepare(impulse, 48_000)
        fun heard(input: Int, output: Int): Pair<Int, Double> {
            val x = DoubleArray(block * 2); val y = DoubleArray(block * 2); val all = DoubleArray(2_048)
            room.reset()
            for (start in 0 until 2_048 step block) {
                x.fill(0.0); if (start == 0) x[input] = 1.0
                room.process(x, y)
                for (i in 0 until block) if (start + block + i < all.size) all[start + block + i] = y[i * 2 + output]
            }
            return all.indices.maxBy { abs(all[it]) }.let { it to all[it] }
        }
        for ((route, expected) in listOf((0 to 0) to (500 to .4), (1 to 1) to (800 to .3), (0 to 1) to (600 to .2), (1 to 0) to (700 to .1))) {
            val (at, gain) = heard(route.first, route.second)
            assertEquals("from ${route.first} to ${route.second}", expected.first, at)
            assertEquals(expected.second, gain, 1e-6)
        }
    }

    @Test fun reflectionsKeepTheirPlaceAtEverySampleRate() {
        for ((recorded, playing) in listOf(44_100 to 44_100, 96_000 to 96_000, 192_000 to 192_000, 44_100 to 96_000, 48_000 to 192_000, 96_000 to 44_100)) {
            for (ms in listOf(5, 60)) {
                val taps = FloatArray(recorded / 5).also { it[700] = 1f; it[700 + recorded * ms / 1000] = .5f }
                val room = MeasuredRoom.prepare(ImpulseResponse(taps, taps, recorded), playing)
                assertEquals("$ms ms from $recorded to $playing Hz", playing * ms / 1000.0, echo(room, playing / 5).toDouble(), 1.0)
            }
        }
    }

    @Test fun longRoomsAreShortenedInsteadOfRefused() {
        val random = java.util.Random(5)
        val taps = FloatArray(48_000 * 3) { if (it < 30_000) 0f else (random.nextGaussian() * .1 * exp(-3.0 * (it - 30_000) / 48_000)).toFloat() }
        taps[30_000] = 1f; taps[30_000 + 48_000] = .9f
        for (rate in listOf(96_000, 192_000)) {
            val room = MeasuredRoom.prepare(ImpulseResponse(taps, taps, 48_000), rate)
            assertEquals(rate.toDouble(), echo(room, rate * 5 / 4).toDouble(), 1.0)
            assertTrue(room.frames in rate..PrecisionConvolver.MAX_IR_FRAMES)
        }
    }

    @Test fun onlyWhatCanBeHeardIsConvolved() {
        val taps = FloatArray(48_000 * 4).also { it[100] = 1f; it[9_000] = .1f; it[150_000] = 2e-6f }
        val room = MeasuredRoom.prepare(ImpulseResponse(taps, taps, 48_000), 48_000)
        assertEquals(8_901, room.frames)
        assertEquals(8_900, echo(room, 12_000))
    }

    @Test fun silenceAndADryRecordingAreNoRoom() {
        fun reason(taps: FloatArray) = runCatching { MeasuredRoom.prepare(ImpulseResponse(taps, taps, 48_000), 96_000) }.exceptionOrNull()?.message
        assertEquals("Impulse response is silent", reason(FloatArray(4_000)))
        assertEquals("Impulse response has no room after its direct sound", reason(FloatArray(4_000).also { it[50] = 1f }))
    }
}
