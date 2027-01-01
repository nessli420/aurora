package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.IOException
import kotlin.math.abs

/** Monkey's Audio from version 3.95 on. */
internal class ApeStream private constructor(info: LosslessInfo, private val version: Int, private val level: Int, private val frameLength: Int,
    private val offsets: LongArray) : LosslessStream(info) {
    private var index = 0
    private var now: ApeFrame? = null
    private var packet = ByteArray(0)

    init { block = IntArray(STEP * info.channels); locate(0) }

    override fun filePosition(frame: Long) = aligned(offsets, (frame / frameLength).toInt().coerceIn(0, offsets.size - 2))

    override fun locate(frame: Long) { index = (frame / frameLength).toInt(); now = null; ask() }

    private fun ask() {
        if (index >= offsets.size - 1) return want(wantedAt, 0)
        val from = aligned(offsets, index)
        want(from, (offsets[index + 1] - from + 3 and 3L.inv()).toInt() + 4)
    }

    override fun feed(bytes: ByteArray, size: Int) {
        if (size < LEAST) return want(wantedAt, 0)
        if (packet.size < size + 4) packet = ByteArray(size + 4)
        System.arraycopy(bytes, 0, packet, 0, size)
        packet.fill(0, size, size + 4)
        blockStart = index.toLong() * frameLength
        now = ApeFrame(packet, size, (offsets[index] - wantedAt).toInt(), minOf(frameLength.toLong(), info.frames - blockStart).toInt(), info, version, level)
        index++
        // fewer bytes than asked for, so the file ends here
        if (size < wanted) want(wantedAt, 0) else ask()
    }

    override fun decode(): Int {
        val frame = now ?: return 0
        blockStart = (index - 1L) * frameLength + frame.done
        val count = frame.read(block, STEP)
        if (frame.done == frame.blocks) now = null
        return count
    }

    companion object {
        private const val STEP = 4096
        private const val MAX_FRAMES = 4_000_000L
        private const val MAX_PACKET = 64L shl 20
        private const val LEAST = 16

        // frames start at any byte, the words they are made of count from the first frame
        private fun aligned(offsets: LongArray, index: Int) = offsets[index] - (offsets[index] - offsets[0] and 3L)

        fun open(source: ByteSource, start: Long): ApeStream {
            val version = source.bytes(start + 4, 2).le16(0)
            if (version < 3950) throw UnsupportedLosslessException("Monkey's Audio files older than version 3.95 are not supported.")
            val level: Int
            val frameLength: Long
            val lastFrame: Long
            val count: Long
            val bits: Int
            val channels: Int
            val rate: Int
            val tableAt: Long
            val firstAt: Long
            var dataBytes = 0L
            if (version >= 3980) {
                val top = source.bytes(start, 52)
                val head = source.bytes(start + top.leLong(8), 24)
                level = head.le16(0); frameLength = head.leLong(4); lastFrame = head.leLong(8); count = head.leLong(12)
                bits = head.le16(16); channels = head.le16(18); rate = head.le32(20)
                tableAt = start + top.leLong(8) + top.leLong(12)
                firstAt = tableAt + top.leLong(16) + top.leLong(20)
                dataBytes = top.leLong(24) or (top.leLong(28) shl 32)
                if (top.leLong(16) / 4 < count) throw IOException("Damaged Monkey's Audio file.")
            } else {
                val head = source.bytes(start, 32)
                val flags = head.le16(8)
                level = head.le16(6); channels = head.le16(10); rate = head.le32(12); count = head.leLong(24); lastFrame = head.leLong(28)
                bits = if (flags and 1 != 0) 8 else if (flags and 8 != 0) 24 else 16
                frameLength = 73728L * 4
                var at = start + 32
                if (flags and 4 != 0) at += 4
                val entries = if (flags and 16 != 0) source.bytes(at, 4).leLong(0).also { at += 4 } else count
                if (entries < count) throw IOException("Damaged Monkey's Audio file.")
                // the header of the wav file is in here unless it can be made up again
                tableAt = at + if (flags and 32 != 0) 0 else head.leLong(16)
                firstAt = tableAt + entries * 4
            }
            if (bits != 8 && bits != 16 && bits != 24 || channels !in 1..2) throw UnsupportedLosslessException("Unsupported Monkey's Audio sample format.")
            if (level !in 1000..5000 || level % 1000 != 0) throw UnsupportedLosslessException("Unsupported Monkey's Audio compression level.")
            if (count !in 1..MAX_FRAMES || frameLength !in 1L..(1L shl 24) || lastFrame !in 1..frameLength) throw IOException("Damaged Monkey's Audio file.")
            val table = source.bytes(tableAt, count.toInt() * 4)
            val offsets = LongArray(count.toInt() + 1)
            offsets[0] = firstAt
            var high = 0L
            for (i in 1 until count.toInt()) {
                // the table has only the lower 32 bits
                if (table.leLong(i * 4) < table.leLong(i * 4 - 4)) high += 1L shl 32
                offsets[i] = start + high + table.leLong(i * 4)
                if (offsets[i] - offsets[i - 1] !in 1..MAX_PACKET) throw IOException("Damaged Monkey's Audio file.")
            }
            val last = offsets[count.toInt() - 1]
            offsets[count.toInt()] = when {
                firstAt + dataBytes - last in 1..MAX_PACKET -> firstAt + dataBytes
                source.length >= 0 -> minOf(source.length, last + MAX_PACKET)
                else -> last + frameLength * channels * (bits / 8) + 64
            }
            if (offsets.last() <= last) throw IOException("Damaged Monkey's Audio file.")
            val info = LosslessInfo("APE", rate, channels, bits, if (bits == 24) PcmEncoding.SIGNED_24_LE else PcmEncoding.SIGNED_16_LE,
                (count - 1) * frameLength + lastFrame)
            // a broken download ends inside a frame, whose first part still plays
            val held = if (source.length < 0) count.toInt() else (0 until count.toInt()).count { aligned(offsets, it) + LEAST <= source.length }
            if (held == 0) throw IOException("Damaged Monkey's Audio file.")
            return ApeStream(info.upTo(held * frameLength), version, level, frameLength.toInt(), offsets.copyOf(held + 1))
        }
    }
}

/** One frame, which knows nothing of the ones before it. */
internal class ApeFrame(private val words: ByteArray, size: Int, skip: Int, val blocks: Int, info: LosslessInfo, private val version: Int, level: Int) {
    private class Side { var k = 10; var sum = 16384L }

    private val channels = info.channels
    private val top = 1 shl info.bits - 1
    private val lift = if (info.bits == 8) 8 else 0
    private val end = size + 3 and 3.inv()
    private var at = skip
    var done = 0; private set
    // its checksum would tell only at the end, long after the first samples were heard, but samples out of range tell at once
    private var damaged = false

    private val special: Int
    private val single: Boolean
    private val filters: Array<Array<ApeFilter>>
    private val first = Side()
    private val second = Side()
    private val predictors = Array(2) { ApePredictor() }

    private var held: Int
    private var low: Long
    private var range = 128L
    private var share = 0L

    init {
        special = if (word() < 0) word() else 0
        single = channels == 1 || special and 4 != 0
        filters = Array(if (single) 1 else 2) {
            when (level) {
                2000 -> arrayOf(ApeFilter(16, 11, version))
                3000 -> arrayOf(ApeFilter(64, 11, version))
                4000 -> arrayOf(ApeFilter(32, 10, version), ApeFilter(256, 13, version))
                5000 -> arrayOf(ApeFilter(16, 11, version), ApeFilter(256, 13, version), ApeFilter(1280, 15, version))
                else -> emptyArray()
            }
        }
        at++
        held = byte()
        low = (held ushr 1).toLong()
    }

    // little endian words, read from their high end
    private fun byte(): Int { val from = at++ xor 3; return if (from < end) words.u8(from) else 0 }
    private fun word(): Int { var value = 0; repeat(4) { value = value shl 8 or byte() }; return value }

    fun read(out: IntArray, most: Int): Int {
        val count = minOf(most, blocks - done)
        val silent = if (channels == 1) special and 3 != 0 else special and 3 == 3
        for (i in 0 until count) {
            var left = 0
            var right = 0
            if (!silent && !damaged) {
                if (single) {
                    left = predictors[0].alone(filtered(0, value(first)))
                    right = left
                } else {
                    val a = filtered(0, value(first))
                    val b = filtered(1, value(second))
                    val difference = predictors[0].next(a, predictors[1])
                    left = predictors[1].next(b, predictors[0]) - difference / 2
                    right = left + difference
                }
                if (left < -top || left >= top || right < -top || right >= top) damaged = true
                if (damaged) { left = 0; right = 0 }
            }
            out[i * channels] = left shl lift
            if (channels == 2) out[i * 2 + 1] = right shl lift
        }
        if (at > end + 8) damaged = true
        done += count
        return count
    }

    private fun filtered(channel: Int, value: Int): Int {
        var now = value
        for (filter in filters[channel]) now = filter.next(now)
        return now
    }

    private fun fill() {
        while (range <= 1L shl 23) {
            held = held shl 8 or byte()
            low = low shl 8 or (held ushr 1 and 255).toLong()
            range = range shl 8
        }
    }
    private fun part(total: Int): Int { fill(); share = range / total; return (low / share).toInt() }
    private fun partBits(count: Int): Int { fill(); share = range ushr count; return (low / share).toInt() }
    private fun take(from: Int, wide: Int) {
        low -= share * from
        range = share * wide
        if (low >= range) { damaged = true; low = 0; range = 1L shl 31 }
    }
    private fun number(count: Int) = partBits(count).also { take(it, 1) }

    private fun symbol(counts: IntArray): Int {
        val value = partBits(16)
        if (value > 65492) { take(value, 1); return minOf(value, 65535) - 65535 + 63 }
        var i = 0
        while (counts[i + 1] <= value) i++
        take(counts[i], counts[i + 1] - counts[i])
        return i
    }

    private fun value(side: Side): Int {
        val x: Int
        if (version >= 3990) {
            var over = symbol(COUNTS_3980)
            if (over == 63) over = number(16) shl 16 or number(16)
            val pivot = (side.sum ushr 5).toInt().coerceAtLeast(1)
            val base = if (pivot < 0x10000) part(pivot).also { take(it, 1) } else {
                val small = 16 - Integer.numberOfLeadingZeros(pivot)
                val high = part((pivot ushr small) + 1).also { take(it, 1) }
                (high shl small) + part(1 shl small).also { take(it, 1) }
            }
            x = base + over * pivot
        } else {
            var over = symbol(COUNTS_3970)
            val width = if (over == 63) number(5).also { over = 0 } else (side.k - 1).coerceAtLeast(0)
            x = (if (width <= 16) number(width) else number(16) or (number(width - 16) shl 16)) + (over shl width)
        }
        val limit = if (side.k > 0) 1L shl side.k + 4 else 0L
        side.sum += ((x.toLong() and 0xffffffffL) + 1) / 2 - (side.sum + 16 ushr 5)
        if (side.sum < limit) side.k-- else if (side.sum >= 1L shl side.k + 5 && side.k < 24) side.k++
        return (x ushr 1 xor (x and 1) - 1) + 1
    }

    private companion object {
        val COUNTS_3970 = intArrayOf(0, 14824, 28224, 39348, 47855, 53994, 58171, 60926, 62682, 63786, 64463, 64878, 65126, 65276, 65365, 65419, 65450, 65469,
            65480, 65487, 65491, 65493)
        val COUNTS_3980 = intArrayOf(0, 19578, 36160, 48417, 56323, 60899, 63265, 64435, 64971, 65232, 65351, 65416, 65447, 65466, 65476, 65482, 65485, 65488,
            65490, 65491, 65492, 65493)
    }
}

/** A long filter whose weights follow the signs of what it did not foresee. */
internal class ApeFilter(private val order: Int, private val shift: Int, private val version: Int) {
    private val weights = ShortArray(order)
    private val past = ShortArray(order + ROOM)
    private val steps = ShortArray(order + ROOM)
    private var at = order
    private var average = 0

    fun next(rest: Int): Int {
        val value = rest + (sum() + (1 shl shift - 1) shr shift)
        learn(rest)
        keep(value)
        return value
    }

    // three plain loops, so that the runtime can do several steps at once
    private fun sum(): Int {
        val weights = weights
        val past = past
        val from = at - order
        var sum = 0
        for (i in 0 until order) sum += weights[i] * past[from + i]
        return sum
    }

    private fun learn(rest: Int) {
        val weights = weights
        val steps = steps
        val from = at - order
        if (rest < 0) for (i in 0 until order) weights[i] = (weights[i] - steps[from + i]).toShort()
        else if (rest > 0) for (i in 0 until order) weights[i] = (weights[i] + steps[from + i]).toShort()
    }

    private fun keep(value: Int) {
        past[at] = value.coerceIn(-32768, 32767).toShort()
        val size = abs(value.toLong())
        val step = when {
            value == 0 -> 0
            version < 3980 -> 4
            size > average * 3L -> 32
            size > average + average / 3 -> 16
            else -> 8
        }
        steps[at] = (if (value < 0) -step else step).toShort()
        if (version < 3980) { halve(4); halve(8) } else {
            average += (size.toInt() - average) / 16
            halve(1); halve(2); halve(8)
        }
        if (++at == past.size) {
            System.arraycopy(past, at - order, past, 0, order)
            System.arraycopy(steps, at - order, steps, 0, order)
            at = order
        }
    }

    private fun halve(back: Int) { steps[at - back] = (steps[at - back] / 2).toShort() }

    private companion object { const val ROOM = 2048 }
}

internal class ApePredictor {
    private var last = 0
    private var smooth = 0
    private var otherBefore = 0
    private val pastA = IntArray(4)
    private val signsA = IntArray(4)
    private val weightsA = intArrayOf(360, 317, -109, 98)
    private val pastB = IntArray(5)
    private val signsB = IntArray(5)
    private val weightsB = IntArray(5)

    private fun push(past: IntArray, signs: IntArray, value: Int) {
        for (i in past.size - 1 downTo 2) { past[i] = past[i - 1]; signs[i] = signs[i - 1] }
        past[1] = value - past[0]; signs[1] = Integer.signum(past[1])
        past[0] = value; signs[0] = Integer.signum(value)
    }
    private fun sum(past: IntArray, weights: IntArray): Int { var sum = 0; for (i in past.indices) sum += past[i] * weights[i]; return sum }
    private fun learn(signs: IntArray, weights: IntArray, rest: Int) { val sign = Integer.signum(rest); for (i in signs.indices) weights[i] += signs[i] * sign }

    fun alone(rest: Int): Int {
        push(pastA, signsA, last)
        last = rest + (sum(pastA, weightsA) shr 10)
        learn(signsA, weightsA, rest)
        smooth = last + (smooth * 31 shr 5)
        return smooth
    }

    fun next(rest: Int, other: ApePredictor): Int {
        push(pastA, signsA, last)
        push(pastB, signsB, other.smooth - (otherBefore * 31 shr 5))
        otherBefore = other.smooth
        last = rest + (sum(pastA, weightsA) + (sum(pastB, weightsB) shr 1) shr 10)
        smooth = last + (smooth * 31 shr 5)
        learn(signsA, weightsA, rest)
        learn(signsB, weightsB, rest)
        return smooth
    }
}
