package com.aurora.music.playback.proof

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

internal typealias Signal = (frame: Long, channel: Int) -> Int

// left-justified, as the checker sees them
internal fun pattern(bits: Int): Signal = { frame, channel -> ProofPattern.sample(frame, channel, bits) shl (32 - bits) }

internal fun music(bits: Int): Signal = { frame, channel ->
    val t = frame / 44_100.0
    val value = .5 * sin(2 * PI * 220 * t + channel) + .2 * sin(2 * PI * 3_331 * t) + .05 * sin(2 * PI * 9_973 * t)
    (value * (1L shl (bits - 1))).roundToLong().toInt() shl (32 - bits)
}

internal fun noise(bits: Int): Signal = { frame, channel -> Random(frame * 2 + channel).nextInt() shr (32 - bits) shl (32 - bits) }

internal fun put(into: ByteBuffer, at: Int, encoding: ProofEncoding, value: Int) {
    when (encoding) {
        ProofEncoding.S16 -> into.putShort(at, (value shr 16).toShort())
        ProofEncoding.S24 -> { into.putShort(at, (value shr 8).toShort()); into.put(at + 2, (value shr 24).toByte()) }
        ProofEncoding.S24_IN_32, ProofEncoding.S32 -> into.putInt(at, value)
        ProofEncoding.S24_LOW -> into.putInt(at, value shr 8)
        ProofEncoding.F32 -> into.putFloat(at, (value / FULL_SCALE).toFloat())
        ProofEncoding.F64 -> into.putDouble(at, value / FULL_SCALE)
    }
}

// a player with a queue between its decoder and its output, which both write what the real ones do
internal class ProofRig(
    val rate: Int = 48_000, private val queue: Int = 9_600, private val block: Int = 1_024,
    private val from: ProofEncoding = ProofEncoding.S24, private val to: ProofEncoding = ProofEncoding.S24,
    private val inChannels: Int = 2, private val outChannels: Int = 2, limit: Long = ProofPlan.DESKTOP_LIMIT,
    var signal: Signal = pattern(24), private val info: (Int) -> ProofSong = { ProofSong(24) },
    val checker: ProofChecker = ProofChecker(),
) {
    val plan = ProofPlan.of(rate, inChannels, queue.toLong(), limit)!!
    val reference = ProofRing(plan.referenceBytes)
    val output = ProofRing(plan.outputBytes)
    val report get() = checker.report
    var epoch = 1
    var song = 1
    var decoded = 0L
    var handed = 0L
    // what the output gets on purpose or by mistake
    var change: (frame: Long, channel: Int, value: Int) -> Int = { _, _, value -> value }
    // samples of the output that are not those of the decoder
    var wrong = 0L
    private val scratch = ByteBuffer.allocate(65_535 * 16).order(ByteOrder.LITTLE_ENDIAN)
    private val kept = queue + 300_000
    private val queued = IntArray(kept * inChannels)

    init { attach() }

    fun attach(output: ProofReader = this.output) = checker.attach(reference, output, ProofPoint.WASAPI, rate, inChannels, plan.windowFrames, info)

    // the decoder reads on
    fun decode(frames: Int, flags: Int = 0, recorded: Boolean = true) {
        var left = frames
        var marks = flags
        while (left > 0) {
            val count = minOf(left, block)
            for (i in 0 until count) for (channel in 0 until inChannels) {
                val value = signal(decoded + i, channel)
                queued[place(decoded + i) + channel] = value
                put(scratch, (i * inChannels + channel) * from.bytes, from, value)
            }
            if (recorded) reference.push(scratch, 0, count, from, inChannels, epoch, song, decoded, marks)
            decoded += count
            left -= count
            marks = 0
        }
    }

    // the output takes what the decoder gave before
    fun hand(frames: Int, flags: Int = 0) {
        var left = frames
        var marks = flags
        while (left > 0) {
            val count = minOf(left, block)
            for (i in 0 until count) for (channel in 0 until outChannels) {
                val expected = queued[place(handed + i) + if (inChannels == 1) 0 else channel]
                val value = change(handed + i, channel, expected)
                if (value != expected) wrong++
                put(scratch, (i * outChannels + channel) * to.bytes, to, value)
            }
            output.push(scratch, 0, count, to, outChannels, epoch, 0, handed, marks)
            handed += count
            left -= count
            marks = marks and ProofFlags.LEFT_OUT
        }
    }

    private fun place(frame: Long) = (frame % kept).toInt() * inChannels

    // plays on with the queue full
    fun play(frames: Int, flags: Int = 0) {
        var left = frames
        var marks = flags
        while (left > 0) {
            val count = minOf(left, maxOf(block, 2_048))
            val short = (queue + count - (decoded - handed)).toInt()
            if (short > 0) decode(short)
            hand(count, marks)
            checker.step()
            left -= count
            marks = 0
        }
        checker.step()
    }

    // what was decoded ahead is thrown away, and the next frames come from elsewhere
    fun seek(signal: Signal, song: Int = this.song, index: Long = handed) {
        epoch++
        this.song = song
        this.signal = signal
        decoded = index
        handed = index
    }
}
