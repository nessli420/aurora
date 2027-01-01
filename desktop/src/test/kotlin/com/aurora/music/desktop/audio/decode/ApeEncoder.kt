package com.aurora.music.desktop.audio.decode

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Writes Monkey's Audio files for tests, since nothing else here does. FFmpeg has to read them before they prove anything. */
internal class ApeEncoder(private val version: Int, private val level: Int, private val bits: Int, private val channels: Int, private val rate: Int = 44_100,
    frameLength: Int = 73728 * 4) {
    private val frameLength = if (version < 3980) 73728 * 4 else frameLength

    fun encode(samples: IntArray, id3: ByteArray = ByteArray(0), wavHeader: ByteArray = ByteArray(44) { it.toByte() }, tail: ByteArray = ByteArray(0)): ByteArray {
        val total = samples.size / channels
        val count = (total + frameLength - 1) / frameLength
        val stream = Bytes()
        val starts = IntArray(count)
        for (i in 0 until count) {
            starts[i] = stream.size
            Frame(stream).encode(samples.copyOfRange(i * frameLength * channels, minOf(samples.size, (i + 1) * frameLength * channels)))
        }
        while (stream.size % 4 != 0) stream.add(0)
        val data = ByteArray(stream.size) { stream[it xor 3].toByte() }
        val last = total - (count - 1) * frameLength
        val head: ByteBuffer
        if (version >= 3980) {
            val at = 76 + count * 4 + wavHeader.size
            head = ByteBuffer.allocate(at).order(ByteOrder.LITTLE_ENDIAN).put("MAC ".toByteArray()).putShort(version.toShort()).putShort(0)
                .putInt(52).putInt(24).putInt(count * 4).putInt(wavHeader.size).putInt(data.size).putInt(0).putInt(0).put(ByteArray(16))
                .putShort(level.toShort()).putShort(0).putInt(frameLength).putInt(last).putInt(count).putShort(bits.toShort()).putShort(channels.toShort()).putInt(rate)
            for (start in starts) head.putInt(at + start)
            head.put(wavHeader)
        } else {
            val at = 36 + wavHeader.size + count * 4
            head = ByteBuffer.allocate(at).order(ByteOrder.LITTLE_ENDIAN).put("MAC ".toByteArray()).putShort(version.toShort()).putShort(level.toShort())
                .putShort((16 or if (bits == 8) 1 else if (bits == 24) 8 else 0).toShort()).putShort(channels.toShort()).putInt(rate).putInt(wavHeader.size).putInt(0)
                .putInt(count).putInt(last).putInt(count).put(wavHeader)
            for (start in starts) head.putInt(at + start)
        }
        return ByteArrayOutputStream().apply { write(id3); write(head.array()); write(data); write(tail) }.toByteArray()
    }

    private class Bytes {
        private var bytes = ByteArray(1024)
        var size = 0
        fun add(value: Int) { if (size == bytes.size) bytes = bytes.copyOf(size * 2); bytes[size++] = value.toByte() }
        fun word(value: Int) { for (shift in 24 downTo 0 step 8) add(value ushr shift) }
        fun carry() { var i = size - 1; while (++bytes[i] == 0.toByte()) i-- }
        operator fun get(i: Int) = bytes[i].toInt() and 255
    }

    private inner class Frame(private val out: Bytes) {
        private var low = 0L
        private var range = 1L shl 31
        private val k = intArrayOf(10, 10)
        private val sum = longArrayOf(16384, 16384)
        private val filters = Array(2) { when (level) {
            2000 -> listOf(Filter(16, 11)); 3000 -> listOf(Filter(64, 11)); 4000 -> listOf(Filter(256, 13), Filter(32, 10))
            5000 -> listOf(Filter(1280, 15), Filter(256, 13), Filter(16, 11)); else -> emptyList()
        } }

        fun encode(samples: IntArray) {
            val crc = CRC32()
            for (sample in samples) if (bits == 8) crc.update(sample + 128) else for (shift in 0 until bits step 8) crc.update(sample shr shift and 255)
            val silent = samples.all { it == 0 }
            val same = channels == 2 && (samples.indices step 2).all { samples[it] == samples[it + 1] }
            val special = (if (silent) 3 else 0) or if (same) 4 else 0
            out.word((crc.value ushr 1).toInt() or if (special != 0) Int.MIN_VALUE else 0)
            if (special != 0) out.word(special)
            out.add(0)
            if (!silent) {
                if (channels == 1 || same) alone(samples) else both(samples)
            }
            repeat(5) { emit() }
        }

        private fun alone(samples: IntArray) {
            val past = IntArray(4)
            val weights = intArrayOf(360, 317, -109, 98)
            var smooth = 0
            var last = 0
            for (i in samples.indices step channels) {
                shift(past, last)
                val now = samples[i] - (smooth * 31 shr 5)
                val rest = now - (dot(past, weights) shr 10)
                for (n in 0..3) weights[n] += sign(past[n]) * sign(rest)
                smooth = samples[i]; last = now
                value(0, filters[0].fold(rest) { value, filter -> filter.next(value) })
            }
        }

        private fun both(samples: IntArray) {
            val own = Array(2) { IntArray(4) }
            val other = Array(2) { IntArray(5) }
            val ownWeights = Array(2) { intArrayOf(360, 317, -109, 98) }
            val otherWeights = Array(2) { IntArray(5) }
            val smooth = IntArray(2)
            val last = IntArray(2)
            val seen = IntArray(2)
            for (i in samples.indices step 2) {
                val y = samples[i + 1] - samples[i]
                val inputs = intArrayOf(y, samples[i] + y / 2)
                for (c in 0..1) {
                    shift(own[c], last[c])
                    shift(other[c], smooth[1 - c] - (seen[c] * 31 shr 5))
                    seen[c] = smooth[1 - c]
                    val now = inputs[c] - (smooth[c] * 31 shr 5)
                    val rest = now - (dot(own[c], ownWeights[c]) + (dot(other[c], otherWeights[c]) shr 1) shr 10)
                    for (n in 0..3) ownWeights[c][n] += sign(own[c][n]) * sign(rest)
                    for (n in 0..4) otherWeights[c][n] += sign(other[c][n]) * sign(rest)
                    smooth[c] = inputs[c]; last[c] = now
                    value(c, filters[c].fold(rest) { value, filter -> filter.next(value) })
                }
            }
        }

        // the value, its change, and the changes before
        private fun shift(past: IntArray, value: Int) {
            for (n in past.size - 1 downTo 2) past[n] = past[n - 1]
            past[1] = value - past[0]; past[0] = value
        }
        private fun dot(a: IntArray, b: IntArray) = a.indices.sumOf { a[it] * b[it] }
        private fun sign(value: Int) = Integer.signum(value)

        private fun value(channel: Int, value: Int) {
            val x = if (value > 0) value * 2 - 1 else -value * 2
            if (version >= 3990) {
                val pivot = (sum[channel] / 32).toInt().coerceAtLeast(1)
                val over = x / pivot
                symbol(over, S3980)
                if (over >= 63) { number(over ushr 16, 16); number(over and 0xffff, 16) }
                val base = x % pivot
                if (pivot < 0x10000) part(base, pivot) else {
                    var wide = pivot
                    var small = 0
                    while (wide > 0xffff) { wide = wide shr 1; small++ }
                    part(base shr small, wide + 1); part(base and (1 shl small) - 1, 1 shl small)
                }
            } else {
                var width = maxOf(k[channel] - 1, 0)
                val over = x ushr width
                symbol(over, S3970)
                if (over >= 63) { width = 32 - Integer.numberOfLeadingZeros(x); number(width, 5) }
                val rest = x and (1 shl width) - 1
                if (width <= 16) number(rest, width) else { number(rest and 0xffff, 16); number(rest ushr 16, width - 16) }
            }
            sum[channel] += (x + 1L) / 2 - (sum[channel] + 16) / 32
            if (sum[channel] < (if (k[channel] > 0) 16L shl k[channel] else 0)) k[channel]-- else if (sum[channel] >= 32L shl k[channel] && k[channel] < 24) k[channel]++
        }

        private fun symbol(over: Int, counts: IntArray) {
            val i = minOf(over, 63)
            if (i < 21) write(counts[i], counts[i + 1] - counts[i]) { it shr 16 } else write(65493 + i - 21, 1) { it shr 16 }
        }
        private fun number(value: Int, count: Int) = write(value, 1) { it shr count }
        private fun part(value: Int, total: Int) = write(value, 1) { it / total }

        private inline fun write(from: Int, wide: Int, share: (Long) -> Long) {
            while (range <= 1L shl 23) { emit(); range = range shl 8 }
            val step = share(range)
            low += step * from
            range = step * wide
        }

        private fun emit() {
            if (low >= 1L shl 31) out.carry()
            out.add((low shr 23).toInt() and 255)
            low = low shl 8 and (1L shl 31) - 1
        }
    }

    private inner class Filter(private val order: Int, private val shift: Int) {
        private val weights = ShortArray(order)
        private val past = ArrayDeque<Int>(List(order) { 0 })
        private val steps = ArrayDeque<Int>(List(order) { 0 })
        private var average = 0L

        fun next(value: Int): Int {
            var sum = 0
            for (i in 0 until order) sum += weights[i] * past[i]
            val rest = value - (sum + (1 shl shift - 1) shr shift)
            for (i in 0 until order) weights[i] = (weights[i] + Integer.signum(rest) * steps[i]).toShort()
            past.removeFirst(); past.addLast(value.coerceIn(-32768, 32767))
            val size = Math.abs(value).toLong()
            steps.removeFirst()
            steps.addLast(Integer.signum(value) * if (version < 3980) 4 else if (size > average * 3) 32 else if (size > average + average / 3) 16 else 8)
            for (back in if (version < 3980) intArrayOf(4, 8) else intArrayOf(1, 2, 8)) steps[order - 1 - back] = steps[order - 1 - back] / 2
            average += (size - average) / 16
            return rest
        }
    }

    private companion object {
        val S3970 = intArrayOf(0, 14824, 28224, 39348, 47855, 53994, 58171, 60926, 62682, 63786, 64463, 64878, 65126, 65276, 65365, 65419, 65450, 65469, 65480, 65487, 65491, 65493)
        val S3980 = intArrayOf(0, 19578, 36160, 48417, 56323, 60899, 63265, 64435, 64971, 65232, 65351, 65416, 65447, 65466, 65476, 65482, 65485, 65488, 65490, 65491, 65492, 65493)
    }
}
