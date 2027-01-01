package com.aurora.music.playback.dsd

import kotlin.math.abs
import kotlin.math.min

/**
 * Unpacks the losslessly packed DSD of SACDs and DFF files after ISO/IEC 14496-3 subpart 10, bit for bit. DSD64 in mono or stereo
 * with one segment for all channels, which is what discs hold.
 */
class DstFrameDecoder(val channels: Int) {
    init { require(channels in 1..2) { "Use mono or stereo DST." } }
    val frameBytes: Int get() = CHANNEL_BYTES * channels
    private var data = ByteArray(0)
    private var bit = 0
    private var bits = 0
    private val filterMap = IntArray(channels)
    private val chanceMap = IntArray(channels)
    private val halfChance = BooleanArray(channels)
    private val filterLength = IntArray(channels)
    private val chanceLength = IntArray(channels)
    private val filters = Array(channels) { IntArray(128) }
    private val chances = Array(channels) { IntArray(64) }
    // what 8 earlier bits add to the prediction, for each byte of the 128
    private val sums = Array(channels) { ShortArray(16 * 256) }
    private val recent = LongArray(channels)
    private val older = LongArray(channels)

    /** [output] gets the bytes of the channels in turn, the first bit on top. */
    fun decode(input: ByteArray, output: ByteArray) {
        require(input.size in 2..1_048_576 && output.size == frameBytes)
        data = input; bit = 0; bits = input.size * 8
        if (take(1) == 0) {
            require(take(7) and 63 == 0 && input.size - 1 >= frameBytes) { "Invalid DST frame." }
            input.copyInto(output, 0, 1, 1 + frameBytes)
            return
        }
        if (take(3) != 7) throw UnsupportedOperationException("This DST segmentation mode is not supported.")
        val shared = take(1) == 1
        val filterCount = readMap(filterMap)
        val chanceCount = if (shared) filterCount.also { filterMap.copyInto(chanceMap) } else readMap(chanceMap)
        for (channel in 0 until channels) halfChance[channel] = take(1) == 1
        for (i in 0 until filterCount) filterLength[i] = readTable(filters[i], 7, 9, true, FILTER_PREDICTION)
        for (i in 0 until chanceCount) chanceLength[i] = readTable(chances[i], 6, 7, false, CHANCE_PREDICTION)
        require(take(1) == 0 && bit < bits) { "Invalid DST frame." }
        for (i in 0 until filterCount) buildSums(i)
        unpack(output)
    }

    private fun unpack(output: ByteArray) {
        recent.fill(START); older.fill(START)
        var code = take(12)
        require(code < 4095) { "Invalid DST frame." }
        // the coder begins with one bit that only the encoder needs
        val first = 15 * ((Integer.reverse(filters[0][0] and 127) ushr 25) + 1)
        var coded = 4095 - first
        if (code >= coded) { code -= coded; coded = first }
        val more = Integer.numberOfLeadingZeros(coded) - 20
        coded = coded shl more
        code = (code shl more) or take(more)
        // from here on the input comes in whole bytes
        val data = data
        var next = (bit + 7) ushr 3
        var ready = -bit and 7
        var pool = if (ready > 0 && next <= data.size) data[next - 1].toInt() else 0
        for (time in 0 until CHANNEL_BYTES * 8) for (channel in 0 until channels) {
            val filter = filterMap[channel]
            val length = filterLength[filter]
            val near = recent[channel]
            val far = older[channel]
            val sum = predict(sums[filter], length, near, far)
            val index = chanceMap[channel]
            val rarity = if (halfChance[channel] && time < length) 128 else chances[index][min(abs(sum) ushr 3, chanceLength[index] - 1)]
            // the next bit is the less likely one when the code lies in the upper part. without branches, as nobody can foresee them
            val lower = ((coded ushr 8) or (coded ushr 7 and 1)) * rarity
            val upper = coded - lower
            val likely = code - upper shr 31
            coded = (upper and likely) or (lower and likely.inv())
            code -= upper and likely.inv()
            if (ready < 12) while (ready <= 24) {
                pool = (pool shl 8) or if (next < data.size) data[next].toInt() and 255 else 0
                next++
                ready += 8
            }
            val shift = Integer.numberOfLeadingZeros(coded) - 20
            ready -= shift
            coded = coded shl shift
            code = (code shl shift) or (pool ushr ready and (1 shl shift) - 1)
            val bits = (near shl 1) or ((sum ushr 31) xor (likely and 1)).toLong()
            older[channel] = (far shl 1) or (near ushr 63)
            recent[channel] = bits
            if (time and 7 == 7) output[(time ushr 3) * channels + channel] = bits.toByte()
        }
        // the coder reads a little further than it needs, but a frame that was cut off ends in noise
        require(next * 8 - ready <= data.size * 8 + 32) { "Invalid DST frame." }
    }

    private fun predict(table: ShortArray, length: Int, recent: Long, older: Long): Int {
        var sum = half(table, 0, recent)
        if (length > 64) sum += half(table, 2048, older)
        return sum.toShort().toInt()
    }

    private fun half(table: ShortArray, row: Int, history: Long): Int {
        val new = history.toInt()
        val old = (history ushr 32).toInt()
        return table[row + (new and 255)] + table[row + 256 + (new ushr 8 and 255)] + table[row + 512 + (new ushr 16 and 255)] + table[row + 768 + (new ushr 24)] +
            table[row + 1024 + (old and 255)] + table[row + 1280 + (old ushr 8 and 255)] + table[row + 1536 + (old ushr 16 and 255)] + table[row + 1792 + (old ushr 24)]
    }

    private fun readMap(map: IntArray): Int {
        map.fill(0)
        if (take(1) == 1) return 1
        var count = 1
        for (channel in 1 until map.size) {
            val index = take(32 - Integer.numberOfLeadingZeros(count))
            require(index <= count) { "Invalid DST channel map." }
            if (index == count) count++
            map[channel] = index
        }
        return count
    }

    private fun readTable(table: IntArray, lengthBits: Int, valueBits: Int, signed: Boolean, prediction: Array<IntArray>): Int {
        val length = take(lengthBits) + 1
        fun plain(): Int = take(valueBits).let { if (!signed) it + 1 else if (it >= 1 shl valueBits - 1) it - (1 shl valueBits) else it }
        if (take(1) == 0) {
            for (i in 0 until length) table[i] = plain()
            return length
        }
        val method = take(2)
        require(method < 3) { "Invalid DST table." }
        val factors = prediction[method]
        require(length >= factors.size) { "Invalid DST table." }
        for (i in factors.indices) table[i] = plain()
        val low = take(3)
        for (i in factors.size until length) {
            var guess = 0
            for (k in factors.indices) guess += factors[k] * table[i - k - 1]
            val value = rice(low) + if (guess >= 0) -((guess + 4) / 8) else (3 - guess) / 8
            require(if (signed) value in -256..255 else value in 1..128) { "Invalid DST table." }
            table[i] = value
        }
        return length
    }

    private fun rice(low: Int): Int {
        var high = 0
        while (take(1) == 0) require(++high <= 512 && bit < bits) { "Invalid DST table." }
        val value = (high shl low) + take(low)
        return if (value != 0 && take(1) == 1) -value else value
    }

    private fun buildSums(index: Int) {
        val table = sums[index]
        val filter = filters[index]
        val length = filterLength[index]
        // what lies behind the filter adds nothing
        val end = if (length > 64) 128 else 64
        for (first in 0 until end step 8) for (value in 0..255) {
            var sum = 0
            for (i in 0 until min(8, length - first)) sum += if (value ushr i and 1 == 1) filter[first + i] else -filter[first + i]
            table[(first shl 5) + value] = sum.toShort()
        }
    }

    // zeros follow the end, as the coder reads a little further than it needs
    private fun take(count: Int): Int {
        var value = 0
        for (i in 0 until count) {
            val at = bit++
            value = (value shl 1) or if (at < bits) data[at ushr 3].toInt() ushr (7 - (at and 7)) and 1 else 0
        }
        return value
    }

    companion object {
        /** A frame lasts a 75th of a second. */
        const val CHANNEL_BYTES = 4704
        private const val START = 0x5555_5555_5555_5555L.shl(1)
        private val FILTER_PREDICTION = arrayOf(intArrayOf(-8), intArrayOf(-16, 8), intArrayOf(-9, -5, 6))
        private val CHANCE_PREDICTION = arrayOf(intArrayOf(-8), intArrayOf(-16, 8), intArrayOf(-24, 24, -8))
    }
}
