package com.aurora.music.playback.proof

import java.nio.ByteBuffer
import java.util.BitSet

// the order is that of Encoding in native/common/proof_tap.h
enum class ProofEncoding(val bytes: Int, val bits: Int) {
    S16(2, 16), S24(3, 24), S24_IN_32(4, 24), S32(4, 32), F32(4, 24), S24_LOW(4, 24), F64(8, 32);

    val isFloat: Boolean get() = this == F32 || this == F64

    companion object { val all = entries.toTypedArray() }
}

object ProofFlags {
    const val LOST = 1
    const val LEFT_OUT = 2
    // silence went out right before this record
    const val GAP = 4
    // nothing before this record belongs to it
    const val STARTS = 8
}

// 32 bytes, then the samples, filled up to 8 bytes; frames without samples were not recorded
class ProofHeader {
    var bytes = 0
    var encoding = ProofEncoding.S16
    var channels = 0
    var flags = 0
    var frames = 0
    var epoch = 0
    var song = 0
    var frame = 0L

    val end: Long get() = frame + frames
    fun has(flag: Int) = flags and flag != 0

    // false where no record can be
    fun read(buffer: ByteBuffer, at: Int, limit: Int): Boolean {
        if (at + SIZE > limit) return false
        bytes = buffer.getInt(at)
        encoding = ProofEncoding.all.getOrNull(buffer.getShort(at + 4).toInt()) ?: return false
        channels = buffer.getShort(at + 6).toInt()
        flags = buffer.getInt(at + 8)
        frames = buffer.getInt(at + 12)
        epoch = buffer.getInt(at + 16)
        song = buffer.getInt(at + 20)
        frame = buffer.getLong(at + 24)
        if (bytes < 0 || frames < 0 || channels !in 1..2 || bytes > limit - at - SIZE) return false
        return bytes == 0 || bytes.toLong() == frames.toLong() * channels * encoding.bytes
    }

    companion object {
        const val SIZE = 32
        // no record is larger, header included
        const val LARGEST = 64 * 1024

        fun padded(bytes: Int): Int = SIZE + (bytes + 7) / 8 * 8
    }
}

// makes left-justified int32 of any encoding and marks in [odd] what has no such value
internal fun unpackProof(buffer: ByteBuffer, at: Int, encoding: ProofEncoding, count: Int, into: IntArray, odd: BitSet) {
    when (encoding) {
        ProofEncoding.S16 -> for (i in 0 until count) into[i] = buffer.getShort(at + i * 2).toInt() shl 16
        ProofEncoding.S24 -> for (i in 0 until count) {
            val p = at + i * 3
            into[i] = (buffer.getShort(p).toInt() and 0xFFFF shl 8) or (buffer.get(p + 2).toInt() shl 24)
        }
        // what lies in the unused byte counts as a difference
        ProofEncoding.S24_IN_32, ProofEncoding.S32 -> for (i in 0 until count) into[i] = buffer.getInt(at + i * 4)
        // here the unused byte is the sign, which nothing reads
        ProofEncoding.S24_LOW -> for (i in 0 until count) into[i] = buffer.getInt(at + i * 4) shl 8
        ProofEncoding.F32, ProofEncoding.F64 -> for (i in 0 until count) {
            val value = (if (encoding == ProofEncoding.F32) buffer.getFloat(at + i * 4).toDouble() else buffer.getDouble(at + i * 8)) * FULL_SCALE
            into[i] = value.toInt()
            if (into[i].toDouble() != value) odd.set(i)
        }
    }
}

internal const val FULL_SCALE = 2_147_483_648.0
