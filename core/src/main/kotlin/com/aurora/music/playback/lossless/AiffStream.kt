package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.IOException
import kotlin.math.roundToInt

/** AIFF and AIFC with plain samples. */
internal class AiffStream private constructor(info: LosslessInfo, private val layout: Layout, private val width: Int, private val dataAt: Long) :
    LosslessStream(info) {
    private enum class Layout { BIG, LITTLE, UNSIGNED, FLOAT }

    private val fileFrame = width * info.channels
    private var fed: ByteArray? = null
    private var fedFrames = 0
    private var next = 0L

    init { block = IntArray(FRAMES * info.channels); locate(0) }

    override fun filePosition(frame: Long) = dataAt + frame.coerceIn(0, info.frames) * fileFrame

    override fun locate(frame: Long) { next = frame; fed = null; ask() }

    private fun ask() = want(filePosition(next), (minOf(FRAMES.toLong(), info.frames - next) * fileFrame).toInt())

    override fun feed(bytes: ByteArray, size: Int) {
        fed = bytes
        fedFrames = size / fileFrame
        if (fedFrames == 0) { fed = null; want(wantedAt, 0) }
    }

    override fun decode(): Int {
        val bytes = fed ?: return 0
        fed = null
        // eight bits become sixteen, no output takes them as they are
        val lift = if (width == 1) 8 else 0
        for (i in 0 until fedFrames * info.channels) {
            val at = i * width
            block[i] = when (layout) {
                Layout.BIG -> { var v = bytes[at].toInt(); for (k in 1 until width) v = v shl 8 or bytes.u8(at + k); v shl lift }
                Layout.LITTLE -> { var v = bytes[at + width - 1].toInt(); for (k in width - 2 downTo 0) v = v shl 8 or bytes.u8(at + k); v shl lift }
                Layout.UNSIGNED -> bytes.u8(at) - 128 shl lift
                Layout.FLOAT -> if (width == 4) bytes.be32(at) else
                    java.lang.Double.longBitsToDouble(bytes.beLong(at) shl 32 or bytes.beLong(at + 4)).toFloat().toRawBits()
            }
        }
        blockStart = next
        next += fedFrames
        ask()
        return fedFrames
    }

    companion object {
        private const val FRAMES = 4096

        fun open(source: ByteSource, start: Long): AiffStream {
            val chunks = AiffChunks(source, start)
            var common: ByteArray? = null
            var dataAt = -1L
            var dataBytes = 0L
            while (common == null || dataAt < 0) {
                val chunk = chunks.next() ?: break
                when (chunk.id) {
                    "COMM" -> common = source.bytes(chunk.at, minOf(chunk.size, 22L).toInt())
                    "SSND" -> {
                        val offset = source.bytes(chunk.at, 8).beLong(0)
                        dataAt = chunk.at + 8 + offset
                        // a recorder that was cut off leaves no size behind
                        val open = chunk.size == 0L || chunk.size >= 0xffffff00L
                        val room = if (source.length >= 0) source.length - dataAt else Long.MAX_VALUE
                        dataBytes = if (open) room else minOf(chunk.size - 8 - offset, room)
                    }
                }
            }
            val head = common?.takeIf { it.size >= 18 }
            if (head == null || dataAt < 0 || dataBytes <= 0) throw IOException("Damaged AIFF file.")
            val channels = head.be16(0)
            val bits = head.be16(6)
            val kind = if (chunks.compressed && head.size >= 22) head.text(18, 4) else "NONE"
            fun plain() = if (bits in 1..32) (bits + 7) / 8 else throw UnsupportedLosslessException("Unsupported AIFF sample size.")
            val (layout, width) = when (kind) {
                "NONE", "twos" -> Layout.BIG to plain()
                "sowt" -> Layout.LITTLE to plain()
                "raw " -> (if (bits <= 8) Layout.UNSIGNED else Layout.BIG) to plain()
                "in24" -> Layout.BIG to 3
                "in32" -> Layout.BIG to 4
                "42ni" -> Layout.LITTLE to 3
                "23ni" -> Layout.LITTLE to 4
                "fl32", "FL32" -> Layout.FLOAT to 4
                "fl64", "FL64" -> Layout.FLOAT to 8
                else -> throw UnsupportedLosslessException("Unsupported AIFC compression.")
            }
            if (channels !in 1..8) throw UnsupportedLosslessException("Unsupported AIFF channels.")
            val held = dataBytes / (width * channels)
            val stated = head.beLong(2)
            val rate = extended(head, 8)
            val info = LosslessInfo("AIFF", if (rate in 1.0..1e6) rate.roundToInt() else 0, channels,
                if (layout == Layout.FLOAT || kind.startsWith("in") || kind.endsWith("ni")) width * 8 else bits,
                when {
                    layout == Layout.FLOAT -> PcmEncoding.FLOAT_32_LE
                    width <= 2 -> PcmEncoding.SIGNED_16_LE
                    width == 3 -> PcmEncoding.SIGNED_24_LE
                    else -> PcmEncoding.SIGNED_32_LE
                }, if (stated > 0) minOf(stated, held) else held)
            return AiffStream(info, layout, width, dataAt)
        }

        // sign, 15 bits of exponent and 64 of mantissa with its first one written out
        private fun extended(bytes: ByteArray, at: Int): Double =
            if (bytes[at] < 0) -1.0 else (bytes.beLong(at + 2) * 4294967296.0 + bytes.beLong(at + 6)) * Math.pow(2.0, bytes.be16(at) - 16383.0 - 63)
    }
}

internal class AiffChunk(val id: String, val at: Long, val size: Long)

internal class AiffChunks(private val source: ByteSource, start: Long) {
    val compressed = source.bytes(start + 8, 4).text(0, 4) == "AIFC"
    private var at = start + 12
    private var count = 0

    fun next(): AiffChunk? {
        if (count++ > 10_000 || source.length in 0L until at + 8) return null
        val head = source.bytes(at, 8)
        val size = head.beLong(4)
        return AiffChunk(head.text(0, 4), at + 8, size).also { at += 8 + size + (size and 1) }
    }
}
