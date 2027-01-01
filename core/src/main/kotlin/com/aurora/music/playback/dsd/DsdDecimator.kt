package com.aurora.music.playback.dsd

/** The same filter as [DsdPcmDecoder] for many frames at once, a few rows of its table at a time, so that they stay in the processor's cache. */
class DsdDecimator(bitRate: Int, private val channels: Int) {
    private val lookup: DoubleArray
    /** Bytes of a channel that a frame reaches back from its place, and as many forward. */
    val reach: Int
    /** Bytes of a channel from one frame to the next. */
    val step: Int

    // the bytes of a block, those that are one step apart next to each other
    private val lanes: ByteArray
    private val sums = DoubleArray(BLOCK)

    init {
        require(DsdFormat.supportsBitRate(bitRate) && channels in 1..2)
        val taps = 512 * (bitRate / 2_822_400)
        lookup = DsdPcmDecoder.lookupFor(bitRate, taps)
        reach = taps / 16
        step = bitRate / PCM_RATE / 8
        check(reach * 2 == SPAN * step)
        lanes = ByteArray(step * WIDTH)
    }

    /** [bits] from [offset] on are the interleaved bytes from [reach] before the first frame to as far behind the last one. */
    fun decimate(bits: ByteArray, offset: Int, frames: Int, output: DoubleArray, outputOffset: Int = 0) {
        require(frames >= 0 && offset >= 0 && offset + ((frames - 1) * step + 2 * reach) * channels <= bits.size)
        for (at in 0 until frames step BLOCK) {
            val count = minOf(BLOCK, frames - at)
            for (channel in 0 until channels) {
                for (lane in 0 until step) {
                    var from = offset + (at * step + lane) * channels + channel
                    for (i in lane * WIDTH until lane * WIDTH + count + SPAN - 1) {
                        lanes[i] = bits[from]
                        from += step * channels
                    }
                }
                filter(count)
                var to = (outputOffset + at) * 2 + channel
                for (i in 0 until count) {
                    output[to] = sums[i]
                    if (channels == 1) output[to + 1] = sums[i]
                    to += 2
                }
            }
        }
    }

    private fun filter(count: Int) {
        val lookup = lookup
        val lanes = lanes
        val sums = sums
        sums.fill(0.0, 0, count)
        // the first coefficients belong to the newest bits
        for (group in 0 until reach * 2 step 4) {
            val row = group shl 8
            val a = place(group); val b = place(group + 1); val c = place(group + 2); val d = place(group + 3)
            for (i in 0 until count) {
                sums[i] += lookup[row + (lanes[a + i].toInt() and 255)] + lookup[row + 256 + (lanes[b + i].toInt() and 255)] +
                    lookup[row + 512 + (lanes[c + i].toInt() and 255)] + lookup[row + 768 + (lanes[d + i].toInt() and 255)]
            }
        }
    }

    private fun place(group: Int): Int = (reach * 2 - 1 - group).let { it % step * WIDTH + it / step }

    companion object {
        const val PCM_RATE = 176_400
        private const val BLOCK = 1024
        // how many steps the filter covers at every rate
        private const val SPAN = 32
        private const val WIDTH = BLOCK + SPAN
    }
}
