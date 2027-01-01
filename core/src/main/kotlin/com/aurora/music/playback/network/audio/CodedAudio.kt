package com.aurora.music.playback.network.audio

import java.io.File
import java.io.RandomAccessFile

/** what a compressed file really holds, where its header is wrong or the decoder doesn't say. */
object CodedAudio {
    private const val TOLERANCE_MS = 1_000L
    private const val WINDOW = 64 * 1024
    private const val FLAC_TAIL = 512 * 1024
    private val RATES = intArrayOf(44_100, 48_000, 32_000)
    private val KBITS = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val LOW_KBITS = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
    // version, layer and rate, which stay the same in a file
    private const val SAME = 0xfffe0c00.toInt()

    /** [statedMs] unless the file was [measuredMs] long and that is clearly another length. */
    fun lengthMs(statedMs: Long, measuredMs: Long): Long =
        if (measuredMs > 0 && (statedMs <= 0 || kotlin.math.abs(measuredMs - statedMs) > TOLERANCE_MS)) measuredMs else statedMs

    /** the depth a lossless file was made from, out of its codec's setup data. 0 for any other. */
    fun losslessBits(mimeType: String, setup: ByteArray): Int = when {
        mimeType == "audio/flac" && setup.size >= 22 -> ((setup[20].toInt() and 1) shl 4 or (setup[21].toInt() and 0xf0 shr 4)) + 1
        mimeType == "audio/alac" && setup.size >= 24 -> setup[5].toInt()
        else -> 0
    }.takeIf { it in 8..24 } ?: 0

    /** the length of an mp3 by all of its frames, 0 when it has none. Without a table in front its header only allows a guess. */
    fun mpegMs(file: File): Long = RandomAccessFile(file, "r").use { input ->
        val end = input.length()
        val window = ByteArray(WINDOW)
        var from = 0L
        var held = 0
        fun byte(at: Long): Int {
            if (at !in from until from + held) {
                input.seek(at)
                from = at
                held = input.read(window).coerceAtLeast(0)
            }
            return if (at - from < held) window[(at - from).toInt()].toInt() and 255 else 0
        }
        fun header(at: Long) = if (at + 4 > end) 0 else (0..3).fold(0) { value, i -> value shl 8 or byte(at + i) }
        var at = 0L
        while (at + 10 <= end && byte(at) == 'I'.code && byte(at + 1) == 'D'.code && byte(at + 2) == '3'.code) {
            at += 10 + (6L..9L).fold(0) { size, i -> size shl 7 or (byte(at + i) and 127) } + if (byte(at + 5) and 16 != 0) 10 else 0
        }
        var first = 0
        var rate = 0
        var samples = 0L
        var following = false
        while (at + 4 <= end) {
            val header = header(at)
            val size = frameBytes(header)
            val next = at + size
            val fits = size > 0 && next <= end && (first == 0 || header and SAME == first) &&
                (following || next == end || frameBytes(header(next)) > 0 && header(next) and SAME == header and SAME)
            following = fits
            if (!fits) { at++; continue }
            if (first == 0) { first = header and SAME; rate = rate(header) }
            samples += if (lowRate(header)) 576 else 1_152
            at = next
        }
        if (rate == 0) 0 else samples * 1_000 / rate
    }

    private fun lowRate(header: Int) = header ushr 19 and 3 != 3
    private fun rate(header: Int): Int = RATES[header ushr 10 and 3] shr when (header ushr 19 and 3) { 3 -> 0; 2 -> 1; else -> 2 }
    // 0 for what is no frame of an mp3
    private fun frameBytes(header: Int): Int {
        val bitrate = header ushr 12 and 15
        if (header ushr 21 != 0x7ff || header ushr 19 and 3 == 1 || header ushr 17 and 3 != 1 || header ushr 10 and 3 == 3 || bitrate !in 1..14) return 0
        return (if (lowRate(header)) 72 * LOW_KBITS[bitrate] else 144 * KBITS[bitrate]) * 1_000 / rate(header) + (header ushr 9 and 1)
    }

    /** how many samples a flac goes up to, by its last frames. 0 when they can't be told, a file that was cut off still states all of them. */
    fun flacFrames(file: File): Long = RandomAccessFile(file, "r").use { input ->
        if (input.length() < 42) return@use 0
        input.seek(10)
        val block = input.readUnsignedShort()
        input.seek(maxOf(42, input.length() - FLAC_TAIL))
        val size = (input.length() - input.filePointer).toInt()
        val tail = ByteArray(size + 16).also { input.readFully(it, 0, size) }
        var last = 0L
        // a look-alike in the samples doesn't go on where another frame ended
        val ends = HashSet<Long>()
        for (at in 0 until size) {
            if (tail[at] != 0xff.toByte() || tail[at + 1].toInt() and 0xfe != 0xf8) continue
            val (start, count) = flacHeader(tail, at, block) ?: continue
            if (start in ends) last = start + count
            ends += start + count
        }
        last
    }

    /** the first sample of a frame and how many it has, null when its check sum says it is none. */
    private fun flacHeader(data: ByteArray, from: Int, fixedBlock: Int): Pair<Long, Int>? {
        fun byte(at: Int) = data[at].toInt() and 255
        val blockCode = byte(from + 2) shr 4
        val rateCode = byte(from + 2) and 15
        if (blockCode == 0 || rateCode == 15 || byte(from + 3) and 1 != 0) return null
        var at = from + 4
        val lead = byte(at++)
        val more = Integer.numberOfLeadingZeros(lead.inv() shl 24).let { if (it == 0) 0 else it - 1 }
        if (lead in 0x80..0xbf || lead == 0xff) return null
        var number = if (more == 0) lead.toLong() else (lead and (0x3f shr more)).toLong()
        repeat(more) { number = number shl 6 or (byte(at++) and 63).toLong() }
        val count = when (blockCode) {
            1 -> 192
            in 2..5 -> 576 shl (blockCode - 2)
            6 -> byte(at++) + 1
            7 -> { at += 2; (byte(at - 2) shl 8 or byte(at - 1)) + 1 }
            else -> 256 shl (blockCode - 8)
        }
        at += when (rateCode) { 12 -> 1; 13, 14 -> 2; else -> 0 }
        var sum = 0
        for (i in from until at) {
            sum = sum xor byte(i)
            repeat(8) { sum = if (sum and 128 != 0) sum shl 1 xor 0x107 else sum shl 1 }
        }
        if (sum != byte(at)) return null
        return (if (byte(from + 1) and 1 == 0) number * fixedBlock else number) to count
    }
}
