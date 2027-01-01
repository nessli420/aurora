package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.IOException
import java.util.zip.CRC32

/** True Audio, version 1. */
internal class TtaStream private constructor(info: LosslessInfo, private val frameLength: Int, private val offsets: LongArray) : LosslessStream(info) {
    private val bytes = (info.bits + 7) / 8
    private var index = 0
    private var fed: ByteArray? = null
    private var fedBytes = 0

    init { locate(0) }

    override fun filePosition(frame: Long) = offsets[(frame / frameLength).toInt().coerceIn(0, offsets.size - 2)]

    override fun locate(frame: Long) { index = (frame / frameLength).toInt(); fed = null; ask() }

    private fun ask() = if (index >= offsets.size - 1) want(wantedAt, 0) else want(offsets[index], (offsets[index + 1] - offsets[index]).toInt())

    override fun feed(bytes: ByteArray, size: Int) {
        if (size < wanted) return want(wantedAt, 0)
        fed = bytes; fedBytes = size
    }

    override fun decode(): Int {
        val packet = fed ?: return 0
        fed = null
        blockStart = index.toLong() * frameLength
        val frames = minOf(frameLength.toLong(), info.frames - blockStart).toInt()
        if (block.size < frames * info.channels) block = IntArray(frames * info.channels)
        // a damaged part is silent, not noise
        if (!whole(packet, fedBytes) || !unpack(packet, fedBytes - 4, frames)) block.fill(0, 0, frames * info.channels)
        index++
        ask()
        return frames
    }

    private fun whole(packet: ByteArray, size: Int) = CRC32().run { update(packet, 0, size - 4); value.toInt() == packet.le32(size - 4) }

    private class Channel(bytes: Int) {
        private val shift = if (bytes == 2) 9 else 10
        private val lag = if (bytes == 1) 4 else 5
        private val weights = IntArray(8)
        private val signs = IntArray(8)
        private val past = IntArray(8)
        private var error = 0
        private var last = 0
        private var short = 10
        private var long = 10
        private var shortSum = 1 shl 14
        private var longSum = 1 shl 14

        fun rest(bits: LowBits): Int {
            var value = bits.ones(1 shl 20)
            if (value > 0) {
                value = (value - 1 shl long) + bits.bits(long)
                longSum += value - (longSum ushr 4)
                if (long > 0 && longSum < 1 shl long + 4) long-- else if (longSum > 1 shl long + 5) long++
                value += 1 shl short
            } else value = bits.bits(short)
            shortSum += value - (shortSum ushr 4)
            if (short > 0 && shortSum < 1 shl short + 4) short-- else if (shortSum > 1 shl short + 5) short++
            return if (value and 1 != 0) (value ushr 1) + 1 else -(value ushr 1)
        }

        fun restore(rest: Int): Int {
            var sum = 1 shl shift - 1
            for (i in 0..7) {
                if (error < 0) weights[i] -= signs[i] else if (error > 0) weights[i] += signs[i]
                sum += past[i] * weights[i]
            }
            error = rest
            for (i in 0..3) { signs[i] = signs[i + 1]; past[i] = past[i + 1] }
            // the nearer it is, the more it counts
            for (i in 4..7) signs[i] = (if (past[i] < 0) -1 else 1) * NEARNESS[i - 4]
            val value = rest + (sum shr shift)
            // the value and its first, second and third difference
            val first = value - past[7]
            val second = first - past[6]
            past[4] = second - past[5]
            past[5] = second
            past[6] = first
            past[7] = value
            last = value + ((last.toLong() shl lag) - last shr lag).toInt()
            return last
        }

        private companion object { val NEARNESS = intArrayOf(1, 2, 2, 4) }
    }

    private fun unpack(packet: ByteArray, size: Int, frames: Int): Boolean {
        val bits = LowBits(packet, 0, size)
        val count = info.channels
        val channels = Array(count) { Channel(bytes) }
        val lift = if (bytes == 1) 8 else 0
        for (at in 0 until frames * count step count) {
            for (c in 0 until count) block[at + c] = channels[c].restore(channels[c].rest(bits))
            if (bits.overrun) return false
            if (count > 1) {
                block[at + count - 1] += block[at + count - 2] / 2
                for (c in count - 2 downTo 0) block[at + c] = block[at + c + 1] - block[at + c]
            }
            if (lift > 0) for (c in 0 until count) block[at + c] = block[at + c] shl lift
        }
        return true
    }

    companion object {
        private const val HEAD = 22
        private const val MAX_PACKET = 64L shl 20

        fun open(source: ByteSource, start: Long): TtaStream {
            val head = source.bytes(start, HEAD)
            if (head.le16(4) != 1) throw UnsupportedLosslessException("Encrypted or unknown TTA file.")
            val bits = head.le16(8)
            if (bits !in 8..24) throw UnsupportedLosslessException("Unsupported TTA sample size.")
            val info = LosslessInfo("TTA", head.le32(10), head.le16(6), bits,
                if (bits > 16) PcmEncoding.SIGNED_24_LE else PcmEncoding.SIGNED_16_LE, head.leLong(14))
            val frameLength = 256 * info.sampleRate / 245
            val count = (info.frames + frameLength - 1) / frameLength
            if (count > 4_000_000) throw IOException("Damaged TTA file.")
            val table = source.bytes(start + HEAD, count.toInt() * 4 + 4)
            val offsets = LongArray(count.toInt() + 1)
            offsets[0] = start + HEAD + table.size
            for (i in 0 until count.toInt()) {
                val size = table.leLong(i * 4)
                if (size !in 5..MAX_PACKET) throw IOException("Damaged TTA file.")
                offsets[i + 1] = offsets[i] + size
            }
            // what a broken download left out can not be played, and nobody should be sent there
            val whole = if (source.length < 0) count.toInt() else (1..count.toInt()).count { offsets[it] <= source.length }
            if (whole == 0) throw IOException("Damaged TTA file.")
            return TtaStream(info.upTo(whole.toLong() * frameLength), frameLength, offsets.copyOf(whole + 1))
        }
    }
}
