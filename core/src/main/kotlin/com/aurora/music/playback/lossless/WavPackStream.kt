package com.aurora.music.playback.lossless

import com.aurora.music.playback.engine.PcmEncoding
import java.io.IOException
import java.util.concurrent.ConcurrentSkipListMap

/** WavPack 4 and 5. A correction file is not read, so a hybrid file plays as the lossy one that it is on its own. */
internal class WavPackStream private constructor(info: LosslessInfo, private val firstAt: Long, private val firstIndex: Long, private val end: Long) :
    LosslessStream(info) {
    private enum class Want { HEADER, BODY, SCAN }

    // where blocks start that were seen so far; the player looks here while the loader adds more
    private val points = ConcurrentSkipListMap<Long, Long>().apply { put(0L, firstAt) }
    private var pointCount = 1
    private val decoder = WavPackBlock()
    // tests turn it off to compare streams that nobody encoded
    var checked = true

    private var state = Want.HEADER
    private var fed: ByteArray? = null
    private var fedBytes = 0
    private var header: WavPackHeader? = null
    private var channel = 0
    private var scanned = 0

    // there is no table: guess, look which block is there, guess again, and walk the last few blocks
    private var target = 0L
    private var seeking = false
    private var walking = false
    private var guesses = 0
    private var back = 0L

    init { locate(0) }

    override fun filePosition(frame: Long): Long {
        val before = points.floorEntry(frame.coerceIn(0, info.frames))!!
        val after = points.higherEntry(frame)
        val lastFrame = after?.key ?: info.frames
        val lastAt = after?.value ?: end
        if (lastAt < 0 || frame - before.key < info.sampleRate) return before.value
        // a little early, the block before the frame is of use and the one after is not
        val share = (frame - before.key - info.sampleRate / 2).toDouble() / (lastFrame - before.key)
        return before.value + (share * (lastAt - before.value)).toLong()
    }

    override fun locate(frame: Long) {
        target = frame; seeking = true; walking = false; guesses = 0; back = 0; channel = 0
        guess()
    }

    private fun guess() {
        val sure = points.floorEntry(target)!!.value
        val at = filePosition(target) - back
        if (at <= sure || guesses++ >= MAX_GUESSES) { walking = true; expect(sure) } else scan(at)
    }

    private fun expect(at: Long) {
        fed = null
        if (end in 0L until at + WavPackHeader.BYTES) return want(wantedAt, 0)
        state = Want.HEADER
        want(at, WavPackHeader.BYTES)
    }

    private fun scan(at: Long) {
        fed = null
        scanned = 0
        state = Want.SCAN
        want(at, SCAN)
    }

    override fun feed(bytes: ByteArray, size: Int) { fed = bytes; fedBytes = size }

    override fun decode(): Int {
        val bytes = fed ?: return 0
        fed = null
        when (state) {
            Want.HEADER -> {
                val found = if (fedBytes < WavPackHeader.BYTES) null else WavPackHeader.read(bytes, 0)
                if (found != null) arrive(found, wantedAt) else if (fedBytes < WavPackHeader.BYTES) want(wantedAt, 0) else scan(wantedAt + 1)
            }
            Want.SCAN -> {
                for (i in 0..fedBytes - WavPackHeader.BYTES) if (bytes[i] == 'w'.code.toByte()) {
                    val found = WavPackHeader.read(bytes, i) ?: continue
                    if (found.initial && found.frames > 0 && found.index - firstIndex in 0L until info.frames) { arrive(found, wantedAt + i); return 0 }
                }
                scanned += SCAN
                when {
                    fedBytes == SCAN && scanned < MAX_GAP -> want(wantedAt + SCAN - WavPackHeader.BYTES + 1, SCAN)
                    seeking && !walking -> { walking = true; expect(points.floorEntry(target)!!.value) }
                    else -> want(wantedAt, 0)
                }
            }
            Want.BODY -> {
                val head = header!!
                if (fedBytes < head.bodyBytes) { want(wantedAt, 0); return 0 }
                val frames = head.frames
                if (channel == 0) {
                    blockStart = head.index - firstIndex
                    if (block.size < frames * info.channels) block = IntArray(frames * info.channels)
                    block.fill(0, 0, frames * info.channels)
                }
                if (channel < info.channels && head.index - firstIndex == blockStart && frames * info.channels <= block.size) {
                    decoder.decode(head, bytes, block, channel, info.channels, info.encoding, checked)
                    channel += if (head.mono) 1 else 2
                }
                expect(wantedAt + head.bodyBytes)
                if (head.final) { channel = 0; return frames }
            }
        }
        return 0
    }

    private fun arrive(head: WavPackHeader, at: Long) {
        header = head
        val index = head.index - firstIndex
        val next = at + WavPackHeader.BYTES + head.bodyBytes
        if (head.frames == 0) return expect(next)
        if (index !in 0L until info.frames) return scan(next)
        if (head.initial) {
            channel = 0
            if (pointCount < MAX_POINTS && points.put(index, at) == null) pointCount++
        } else if (channel == 0) return expect(next)
        if (seeking && head.initial) {
            if (index > target && !walking) { back = back * 2 + head.bodyBytes + SCAN; return guess() }
            if (index + head.frames <= target) {
                if (walking || target - index < info.sampleRate * 4L) { walking = true; return expect(next) }
                back = 0
                return guess()
            }
            seeking = false
        }
        state = Want.BODY
        want(at + WavPackHeader.BYTES, head.bodyBytes)
    }

    companion object {
        private const val SCAN = 32 * 1024
        private const val MAX_GAP = 3 shl 20
        private const val MAX_POINTS = 50_000
        private const val MAX_GUESSES = 12

        fun open(source: ByteSource, start: Long): WavPackStream {
            var at = start
            var first: WavPackHeader? = null
            var firstAt = start
            var channels = 0
            var rate = 0
            for (i in 0 until 64) {
                val head = WavPackHeader.read(source.bytes(at, WavPackHeader.BYTES), 0)
                    ?: throw if (i == 0) UnsupportedLosslessException("Unsupported WavPack version.") else IOException("Damaged WavPack file.")
                if (head.frames > 0) {
                    if (head.dsd) throw UnsupportedLosslessException("DSD in WavPack is not supported.")
                    if (first == null) { first = head; firstAt = at; rate = head.sampleRate(source, at) }
                    channels += if (head.mono) 1 else 2
                    if (head.final) break
                }
                at += WavPackHeader.BYTES + head.bodyBytes
            }
            val head = first ?: throw IOException("Damaged WavPack file.")
            val total = if (head.total > 0) head.total else lastFrame(source, firstAt) - head.index
            val bytes = head.bytesStored
            val info = LosslessInfo("WAVPACK", rate, channels, if (head.float) 32 else (bytes * 8 - head.shift).coerceAtLeast(1), when {
                head.float -> PcmEncoding.FLOAT_32_LE
                bytes <= 2 -> PcmEncoding.SIGNED_16_LE
                bytes == 3 -> PcmEncoding.SIGNED_24_LE
                else -> PcmEncoding.SIGNED_32_LE
            }, total, head.hybrid)
            return WavPackStream(info, firstAt, head.index, source.length)
        }

        // a file that was written into a pipe does not say how long it is
        private fun lastFrame(source: ByteSource, start: Long): Long {
            if (source.length < 0) throw UnsupportedLosslessException("The length of this WavPack file is unknown.")
            val from = maxOf(start, source.length - MAX_GAP)
            val tail = source.bytes(from, (source.length - from).toInt())
            for (i in tail.size - WavPackHeader.BYTES downTo 0) if (tail[i] == 'w'.code.toByte()) {
                val head = WavPackHeader.read(tail, i) ?: continue
                if (head.frames > 0) return head.index + head.frames
            }
            throw IOException("Damaged WavPack file.")
        }
    }
}

internal class WavPackHeader private constructor(bytes: ByteArray, at: Int) {
    val bodyBytes = bytes.le32(at + 4) - 24
    val version = bytes.le16(at + 8)
    val index = bytes.leLong(at + 16) or (bytes.u8(at + 10).toLong() shl 32)
    /** 0 when it is unknown. */
    val total = bytes.leLong(at + 12).let { if (it == 0xffffffffL) 0L else it + (bytes.u8(at + 11).toLong() shl 32) - bytes.u8(at + 11) }
    val frames = bytes.le32(at + 20)
    val flags = bytes.le32(at + 24)
    val crc = bytes.le32(at + 28)

    fun has(flag: Int) = flags and flag != 0
    val bytesStored get() = (flags and 3) + 1
    val mono get() = has(4)
    val monoData get() = has(4 or (1 shl 30))
    val hybrid get() = has(8)
    val joint get() = has(0x10)
    val float get() = has(0x80)
    val initial get() = has(0x800)
    val final get() = has(0x1000)
    val shift get() = flags ushr 13 and 31
    val dsd get() = flags < 0

    fun sampleRate(source: ByteSource, at: Long): Int {
        val code = flags ushr 23 and 15
        if (code < 15) return RATES[code]
        var place = at + BYTES
        val end = place + bodyBytes
        while (place + 4 <= end) {
            val head = source.bytes(place, 4)
            val large = head[0] < 0
            val words = if (large) head.u8(1) or (head.le16(2) shl 8) else head.u8(1)
            place += if (large) 4 else 2
            if (head.u8(0) and 0x3f == 0x27) {
                val rate = source.bytes(place, 4)
                val top = if (words == 2 && head.u8(0) and 0x40 == 0) rate.u8(3) and 0x7f else 0
                return rate.le16(0) or (rate.u8(2) shl 16) or (top shl 24)
            }
            place += words * 2L
        }
        throw IOException("Damaged WavPack file.")
    }

    companion object {
        const val BYTES = 32
        private const val MAX_BODY = 16 shl 20
        private const val MAX_FRAMES = 1 shl 20
        private val RATES = intArrayOf(6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000, 64000, 88200, 96000, 192000)

        fun read(bytes: ByteArray, at: Int): WavPackHeader? {
            if (at + BYTES > bytes.size || bytes.text(at, 4) != "wvpk") return null
            return WavPackHeader(bytes, at).takeIf { it.version in 0x402..0x410 && it.bodyBytes in 0..MAX_BODY && it.frames in 0..MAX_FRAMES }
        }
    }
}

internal class WavPackBlock {
    private class Pass(val term: Int, val delta: Int) {
        var weightA = 0
        var weightB = 0
        val a = IntArray(8)
        val b = IntArray(8)
    }
    private class Level { val median = IntArray(3); var slow = 0; var limit = 0 }

    private lateinit var head: WavPackHeader
    private lateinit var bits: LowBits
    private val levels = arrayOf(Level(), Level())
    private var passes = emptyArray<Pass>()
    private val rate = IntArray(2)
    private val rateStep = IntArray(2)
    private var zeros = 0
    private var holdZero = false
    private var holdOne = false
    private var data = IntArray(0)

    // what the last bits of 32 bit samples and floats need
    private var sentBits = 0
    private var wideZeros = 0
    private var wideOnes = 0
    private var wideSame = 0
    private var maxWidth = 0
    private var floatFlags = 0
    private var floatShift = 0
    private var floatExponent = 0
    private var minZeros = 0
    private var maxOnes = 0
    private var extra: LowBits? = null
    private var extraCrc = 0

    /** Writes one or two channels of [out]; leaves them silent when the block is damaged. */
    fun decode(head: WavPackHeader, body: ByteArray, out: IntArray, channel: Int, stride: Int, encoding: PcmEncoding, checked: Boolean) {
        this.head = head
        val count = head.frames * if (head.monoData) 1 else 2
        if (data.size < count) data = IntArray(count)
        if (!parse(body, head.bodyBytes) || !words(count)) return
        // they are stored from the last to the first
        for (i in passes.size - 1 downTo 0) if (head.monoData) mono(passes[i], count) else stereo(passes[i], count)
        var crc = -1
        if (head.monoData) for (i in 0 until count) crc = crc * 3 + data[i]
        else for (i in 0 until count step 2) {
            if (head.joint) { data[i + 1] -= data[i] shr 1; data[i] += data[i + 1] }
            crc = crc * 9 + data[i] * 3 + data[i + 1]
        }
        if (checked && crc != head.crc) return
        val sound = if (head.float) floats(count) else integers(count)
        if (checked && !sound) return
        // a file may change its sample format on the way, the player can not
        if (head.float != (encoding == PcmEncoding.FLOAT_32_LE)) return
        val lift = if (head.float) 0 else (encoding.bytesPerSample - head.bytesStored) * 8
        val wide = if (head.mono || channel + 1 >= stride) 1 else 2
        for (frame in 0 until head.frames) for (c in 0 until wide) {
            val value = data[if (head.monoData) frame else frame * 2 + c]
            out[frame * stride + channel + c] = if (lift >= 0) value shl lift else value shr -lift
        }
    }

    private fun parse(body: ByteArray, size: Int): Boolean {
        for (level in levels) { level.median.fill(0); level.slow = 0; level.limit = 0 }
        passes = emptyArray()
        rate.fill(0); rateStep.fill(0)
        zeros = 0; holdZero = false; holdOne = false
        sentBits = 0; wideZeros = 0; wideOnes = 0; wideSame = 0; maxWidth = 0
        floatFlags = 0; floatShift = 0; floatExponent = 0; minZeros = 0; maxOnes = 0
        extra = null
        var found = false
        val sides = if (head.monoData) 1 else 2
        var at = 0
        while (at + 2 <= size) {
            val id = body.u8(at)
            var bytes = body.u8(at + 1) * 2
            at += 2
            if (id and 0x80 != 0) { if (at + 2 > size) return false; bytes += body.le16(at) shl 9; at += 2 }
            var from = at
            if (bytes > size - at) return false
            at += bytes
            val to = at - if (id and 0x40 != 0) 1 else 0
            if (to < from) return false
            fun next() = exp(body.le16(from).toShort().toInt()).also { from += 2 }
            when (id and 0x3f) {
                0x2 -> {
                    if (to - from > 16) return false
                    passes = Array(to - from) { Pass((body.u8(from + it) and 31) - 5, body.u8(from + it) ushr 5) }
                    if (passes.any { it.term == 0 || it.term < -3 || it.term in 9..16 || it.term > 18 || it.term < 0 && head.monoData }) return false
                }
                0x3 -> {
                    if (to - from > passes.size * sides) return false
                    for (i in 0 until (to - from) / sides) {
                        passes[i].weightA = weight(body[from + i * sides].toInt())
                        if (sides == 2) passes[i].weightB = weight(body[from + i * 2 + 1].toInt())
                    }
                }
                0x4 -> {
                    if (head.version == 0x402 && head.hybrid) from += 2 * sides
                    for (pass in passes) {
                        val depth = if (pass.term > 8) 2 else if (pass.term < 0) 1 else pass.term
                        if (from + depth * sides * 2 > to) break
                        if (pass.term > 8) {
                            for (i in 0 until depth) pass.a[i] = next()
                            if (sides == 2) for (i in 0 until depth) pass.b[i] = next()
                        } else for (i in 0 until depth) { pass.a[i] = next(); if (sides == 2) pass.b[i] = next() }
                    }
                }
                0x5 -> {
                    if (to - from != 6 * sides) return false
                    for (c in 0 until sides) for (i in 0..2) levels[c].median[i] = next()
                }
                0x6 -> {
                    val both = sides * 2
                    if (to - from < both * if (head.has(0x200)) 2 else 1) return false
                    if (head.has(0x200)) for (c in 0 until sides) levels[c].slow = next()
                    for (c in 0 until sides) { rate[c] = body.le16(from) shl 16; from += 2 }
                    if (to - from >= both) for (c in 0 until sides) rateStep[c] = next()
                }
                0x8 -> {
                    if (to - from != 4) return false
                    floatFlags = body.u8(from); floatShift = body.u8(from + 1); floatExponent = body.u8(from + 2)
                }
                0x9 -> {
                    if (to - from != 4) return false
                    sentBits = body.u8(from) and 31; wideZeros = body.u8(from + 1) and 31
                    wideOnes = body.u8(from + 2) and 31; wideSame = body.u8(from + 3) and 31
                }
                0xa -> { bits = LowBits(body, from, to); found = true }
                0xc, 0x2c -> {
                    if (to - from <= 4) return false
                    extraCrc = body.le32(from)
                    val stream = LowBits(body, from + 4, to)
                    if (id and 0x3f == 0x2c) { if (head.float) { minZeros = stream.bits(5); maxOnes = stream.bits(5) } else maxWidth = stream.bits(5) }
                    extra = stream
                }
            }
        }
        return found
    }

    private fun weight(byte: Int): Int { val wide = byte * 8; return if (wide > 0) wide + (wide + 64 shr 7) else wide }

    private fun median(level: Level, i: Int) = (level.median[i] ushr 4) + 1
    private fun up(level: Level, i: Int) { level.median[i] += (level.median[i] + (128 ushr i) ushr 7 - i) * 5 }
    private fun down(level: Level, i: Int) { level.median[i] -= (level.median[i] + (128 ushr i) - 2 ushr 7 - i) * 2 }

    private fun gamma(): Int {
        val length = bits.ones(33)
        if (length == 33) return -1
        return if (length < 2) length else bits.bits(length - 1) or (1 shl length - 1)
    }

    private fun words(count: Int): Boolean {
        val sides = if (head.monoData) 1 else 2
        for (i in 0 until count) {
            val side = i and sides - 1
            val level = levels[side]
            if (!holdZero && !holdOne && levels[0].median[0] and 1.inv() == 0 && levels[1].median[0] and 1.inv() == 0) {
                if (zeros > 0) zeros-- else {
                    zeros = gamma()
                    if (zeros < 0) return false
                    if (zeros > 0) { levels[0].median.fill(0); levels[1].median.fill(0) }
                }
                if (zeros > 0) { level.slow -= level.slow + 128 shr 8; data[i] = 0; continue }
            }
            var ones = 0
            if (holdZero) holdZero = false
            else {
                ones = bits.ones(17)
                if (ones == 17) return false
                if (ones == 16) { ones = gamma(); if (ones < 0) return false; ones += 16 }
                val carry = if (holdOne) 1 else 0
                holdOne = ones and 1 != 0
                holdZero = !holdOne
                ones = (ones ushr 1) + carry
            }
            if (head.hybrid && side == 0) limits()
            var low = 0
            var high: Int
            if (ones == 0) { high = median(level, 0) - 1; down(level, 0) }
            else {
                low = median(level, 0); up(level, 0)
                if (ones == 1) { high = low + median(level, 1) - 1; down(level, 1) }
                else {
                    low += median(level, 1); up(level, 1)
                    if (ones == 2) { high = low + median(level, 2) - 1; down(level, 2) }
                    else { low += (ones - 2) * median(level, 2); high = low + median(level, 2) - 1; up(level, 2) }
                }
            }
            low = low and Int.MAX_VALUE; high = high and Int.MAX_VALUE
            if (low > high) high = low
            var middle = high + low + 1 ushr 1
            if (level.limit == 0) middle = low + code(high - low)
            else while (high - low > level.limit) {
                if (bits.bit() != 0) low = middle else high = middle - 1
                middle = high + low + 1 ushr 1
            }
            data[i] = if (bits.bit() != 0) middle.inv() else middle
            if (head.has(0x200)) { level.slow -= level.slow + 128 shr 8; level.slow += log(middle) }
            if (bits.overrun) return false
        }
        return true
    }

    private fun code(most: Int): Int {
        if (most < 1) return 0
        val width = 32 - Integer.numberOfLeadingZeros(most)
        val short = (1L shl width) - most - 1
        val value = bits.bits(width - 1)
        return if (value < short) value else (value * 2L - short).toInt() + bits.bit()
    }

    private fun limits() {
        val sides = if (head.monoData) 1 else 2
        for (c in 0 until sides) rate[c] += rateStep[c]
        var first = rate[0] ushr 16
        var second = rate[1] ushr 16
        if (!head.has(0x200)) { levels[0].limit = exp(first); if (sides == 2) levels[1].limit = exp(second); return }
        val a = levels[0].slow + 128 shr 8
        val b = levels[1].slow + 128 shr 8
        if (sides == 2 && head.has(0x400)) {
            val balance = b - a + second + 1 shr 1
            when {
                balance > first -> { second = first * 2; first = 0 }
                -balance > first -> { first *= 2; second = 0 }
                else -> { second = first + balance; first -= balance }
            }
        }
        levels[0].limit = if (a - first > -0x100) exp(a - first + 0x100) else 0
        if (sides == 2) levels[1].limit = if (b - second > -0x100) exp(b - second + 0x100) else 0
    }

    private fun scaled(weight: Int, sample: Int) = (weight.toLong() * sample + 512 shr 10).toInt()
    private fun turn(weight: Int, delta: Int, a: Int, b: Int) = if (a == 0 || b == 0) weight else if (a xor b < 0) weight - delta else weight + delta

    private fun mono(pass: Pass, count: Int) = side(pass.term, pass.delta, pass.weightA, pass.a, 0, 1, count)

    private fun side(term: Int, delta: Int, start: Int, past: IntArray, from: Int, step: Int, count: Int) {
        var weight = start
        var i = from
        if (term > 8) while (i < count) {
            val guess = if (term == 17) 2 * past[0] - past[1] else past[0] + (past[0] - past[1] shr 1)
            val rest = data[i]
            past[1] = past[0]
            past[0] = scaled(weight, guess) + rest
            weight = turn(weight, delta, guess, rest)
            data[i] = past[0]
            i += step
        } else {
            var m = 0
            while (i < count) {
                val guess = past[m]
                val rest = data[i]
                val value = scaled(weight, guess) + rest
                past[m + term and 7] = value
                weight = turn(weight, delta, guess, rest)
                data[i] = value
                m = m + 1 and 7
                i += step
            }
        }
    }

    private fun stereo(pass: Pass, count: Int) {
        if (pass.term > 0) {
            side(pass.term, pass.delta, pass.weightA, pass.a, 0, 2, count)
            side(pass.term, pass.delta, pass.weightB, pass.b, 1, 2, count)
            return
        }
        // one channel is told from the other
        var pastA = pass.a[0]
        var pastB = pass.b[0]
        for (i in 0 until count step 2) {
            val left = data[i]
            val right = data[i + 1]
            val guessLeft: Int
            val guessRight: Int
            when (pass.term) {
                -1 -> {
                    guessLeft = pastA; data[i] = left + scaled(pass.weightA, guessLeft)
                    guessRight = data[i]; data[i + 1] = right + scaled(pass.weightB, guessRight)
                    pastA = data[i + 1]
                }
                -2 -> {
                    guessRight = pastB; data[i + 1] = right + scaled(pass.weightB, guessRight)
                    guessLeft = data[i + 1]; data[i] = left + scaled(pass.weightA, guessLeft)
                    pastB = data[i]
                }
                else -> {
                    guessLeft = pastA; data[i] = left + scaled(pass.weightA, guessLeft)
                    guessRight = pastB; data[i + 1] = right + scaled(pass.weightB, guessRight)
                    pastB = data[i]; pastA = data[i + 1]
                }
            }
            pass.weightA = turn(pass.weightA, pass.delta, guessLeft, left).coerceIn(-1024, 1024)
            pass.weightB = turn(pass.weightB, pass.delta, guessRight, right).coerceIn(-1024, 1024)
        }
    }

    private fun integers(count: Int): Boolean {
        var shift = head.shift
        val more = extra
        if (head.has(0x100)) {
            if (more == null) {
                // without the correction file the last bits are gone, zeros take their place
                if (sentBits != 0 || head.hybrid && head.bytesStored == 4) shift += sentBits + wideZeros + wideOnes + wideSame
                else for (i in 0 until count) data[i] = widened(data[i])
            } else {
                var crc = -1
                for (i in 0 until count) {
                    var value = data[i]
                    if (sentBits > 0) {
                        val width = 32 - Integer.numberOfLeadingZeros(if (value < 0) value.inv() else value) + sentBits
                        val read = if (maxWidth == 0 || width <= maxWidth) sentBits else (sentBits - (width - maxWidth)).coerceAtLeast(0)
                        value = (value shl read or more.bits(read)) shl sentBits - read
                    }
                    value = widened(value)
                    data[i] = value
                    crc = crc * 9 + (value and 0xffff) * 3 + (value ushr 16)
                }
                if (crc != extraCrc) return false
            }
        }
        shift = shift and 31
        if (head.hybrid) {
            val top = ((1L shl head.bytesStored * 8 - 1) - 1).toInt() shr shift
            for (i in 0 until count) data[i] = data[i].coerceIn(-top - 1, top) shl shift
        } else if (shift > 0) for (i in 0 until count) data[i] = data[i] shl shift
        return true
    }

    private fun widened(value: Int) = when {
        wideZeros > 0 -> value shl wideZeros
        wideOnes > 0 -> (value + 1 shl wideOnes) - 1
        wideSame > 0 -> (value + (value and 1) shl wideSame) - (value and 1)
        else -> value
    }

    // whole numbers with one exponent for all become floats again
    private fun floats(count: Int): Boolean {
        val more = extra
        var crc = -1
        for (i in 0 until count) {
            var value = data[i]
            var sign = 0
            var exponent = 0
            var mantissa = 0
            if (value == 0) {
                if (more != null && floatFlags and ZEROS_SENT != 0) {
                    if (more.bit() != 0) {
                        mantissa = more.bits(23)
                        if (floatExponent >= 25) exponent = more.bits(8)
                        sign = more.bit()
                    } else if (floatFlags and NEGATIVE_ZEROS != 0) sign = more.bit()
                }
            } else {
                exponent = floatExponent
                value = value shl (floatShift and 31)
                if (value < 0) { value = -value; sign = 1 }
                if (more != null && value == 0x1000000) {
                    if (more.bit() != 0) mantissa = more.bits(23)
                    exponent = 255
                } else {
                    while (value ushr 24 != 0) { value = value ushr 1; exponent++ }
                    var gone = 0
                    if (exponent != 0) while (value and 0x800000 == 0 && --exponent != 0) { gone++; value = value shl 1 }
                    gone = gone and 31
                    if (gone > 0) {
                        val mask = (1 shl gone) - 1
                        if (floatFlags and SHIFT_ONES != 0 || more != null && floatFlags and SHIFT_SAME != 0 && more.bit() != 0) value = value or mask
                        else if (more != null && floatFlags and SHIFT_SENT != 0) {
                            var zeros = if (maxOnes != 0 && gone > maxOnes) gone - maxOnes else 0
                            if (minZeros > zeros) zeros = minOf(minZeros, gone)
                            value = value or (more.bits(gone - zeros) shl zeros and mask)
                        }
                    }
                    mantissa = value and 0x7fffff
                }
            }
            exponent = exponent and 255
            crc = crc * 27 + mantissa * 9 + exponent * 3 + sign
            data[i] = sign shl 31 or (exponent shl 23) or mantissa
        }
        return more == null || crc == extraCrc
    }

    private companion object {
        const val SHIFT_ONES = 1
        const val SHIFT_SAME = 2
        const val SHIFT_SENT = 4
        const val ZEROS_SENT = 8
        const val NEGATIVE_ZEROS = 16
        val EXP = IntArray(256) { Math.round((Math.pow(2.0, it / 256.0) - 1) * 256).toInt() }
        val LOG = IntArray(256) { Math.round(Math.log(1 + it / 256.0) / Math.log(2.0) * 256).toInt() }

        // logarithms with eight bits behind the point
        fun exp(log: Int): Int {
            if (log < 0) return -exp(-log)
            val value = EXP[log and 255] or 256
            val power = log shr 8
            return if (power <= 9) value ushr 9 - power else value shl (power - 9 and 31)
        }

        fun log(of: Int): Int {
            val value = of + (of ushr 9)
            val width = 32 - Integer.numberOfLeadingZeros(value)
            return (width shl 8) + LOG[(if (width <= 9) value shl 9 - width else value ushr width - 9) and 255]
        }
    }
}
