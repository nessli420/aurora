package com.aurora.music.desktop.audio.decode

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** One channel of dsd from a second order modulator, the first bit on top. */
internal fun modulated(bytes: Int, sample: (Int) -> Double): ByteArray {
    val bits = ByteArray(bytes)
    var first = 0.0
    var second = 0.0
    for (bit in 0 until bytes * 8) {
        val out = if (second >= 0) 1.0 else -1.0
        first += sample(bit) - out
        second += first - out
        if (out > 0) bits[bit / 8] = (bits[bit / 8].toInt() or (128 shr bit % 8)).toByte()
    }
    return bits
}

internal fun dsdTone(bitRate: Int, bytes: Int, hz: Int = 1_000, level: Double = 0.5) = modulated(bytes) { level * sin(2 * PI * hz * it / bitRate) }

internal fun randomDsd(bytes: Int, seed: Int): ByteArray = Random(seed).nextBytes(bytes)

/** The channels' bytes in turn, as dff files, discs and the decoders have them. */
internal fun interleaved(vararg channels: ByteArray) = ByteArray(channels.sumOf { it.size }) { channels[it % channels.size][it / channels.size] }

internal fun dsf(bitRate: Int, vararg channels: ByteArray, lsbFirst: Boolean = true): ByteArray {
    val blocks = (channels[0].size + 4095) / 4096
    val data = blocks * 4096 * channels.size
    val buffer = ByteBuffer.allocate(92 + data).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("DSD ".toByteArray()).putLong(28).putLong(92L + data).putLong(0)
    buffer.put("fmt ".toByteArray()).putLong(52).putInt(1).putInt(0).putInt(if (channels.size == 1) 1 else 2).putInt(channels.size).putInt(bitRate)
    buffer.putInt(if (lsbFirst) 1 else 8).putLong(channels[0].size * 8L).putInt(4096).putInt(0)
    buffer.put("data".toByteArray()).putLong(12L + data)
    for (block in 0 until blocks) for (channel in channels) for (i in block * 4096 until (block + 1) * 4096) {
        val byte = channel.getOrElse(i) { 0 }.toInt() and 255
        buffer.put((if (lsbFirst) Integer.reverse(byte) ushr 24 else byte).toByte())
    }
    return buffer.array()
}

private fun chunk(id: String, vararg parts: ByteArray): ByteArray {
    val size = parts.sumOf { it.size }
    val buffer = ByteBuffer.allocate(12 + size + size % 2).put(id.toByteArray()).putLong(size.toLong())
    parts.forEach(buffer::put)
    return buffer.array()
}

private fun ints(vararg values: Int) = ByteBuffer.allocate(values.size * 4).also { b -> values.forEach(b::putInt) }.array()
private fun short(value: Int) = ByteBuffer.allocate(2).putShort(value.toShort()).array()

private fun dff(bitRate: Int, channels: Int, compression: String, sound: ByteArray): ByteArray {
    val names = if (channels == 1) "C   ".toByteArray() else "SLFTSRGT".toByteArray()
    val properties = chunk("PROP", "SND ".toByteArray(), chunk("FS  ", ints(bitRate)), chunk("CHNL", short(channels), names),
        chunk("CMPR", compression.toByteArray(), byteArrayOf(1, 'x'.code.toByte())))
    return chunk("FRM8", "DSD ".toByteArray(), chunk("FVER", ints(0x01050000)), properties, sound)
}

internal fun dff(bitRate: Int, vararg channels: ByteArray) = dff(bitRate, channels.size, "DSD ", chunk("DSD ", interleaved(*channels)))

internal fun dstDff(channels: Int, frames: List<ByteArray>) = dff(2_822_400, channels, "DST ",
    chunk("DST ", chunk("FRTE", ints(frames.size), short(75)), *frames.map { chunk("DSTF", it) }.toTypedArray()))

internal class DiscTrack(val firstFrame: Int, val frames: Int, val title: String, val artist: String = "")

/** A small sacd image. [frames] hold 9408 bytes each, or with [dst] what an encoder made of them. */
internal fun sacdImage(frames: List<ByteArray>, tracks: List<DiscTrack>, dst: Boolean = false, album: String = "Test album", artist: String = "Test artist"): ByteArray {
    val start = 580
    val audio = ArrayList<ByteArray>()
    // the sector each frame begins in
    val at = ArrayList<Int>()
    if (dst) frames.forEachIndexed { index, frame ->
        at += audio.size
        val pieces = frame.toList().chunked(2000)
        pieces.forEachIndexed { i, piece ->
            audio += sector {
                put(if (i == 0) 0x25 else 0x21).putShort((0x1000 or piece.size or if (i == 0) 0x8000 else 0).toShort())
                if (i == 0) put((index / 4500).toByte()).put((index / 75 % 60).toByte()).put((index % 75).toByte()).put((pieces.size shl 2).toByte())
                put(piece.toByteArray())
            }
        }
    } else {
        val all = ByteArrayOutputStream().also { out -> frames.forEach(out::write) }.toByteArray()
        frames.indices.forEach { at += it * 9408 / 2016 }
        for (from in all.indices step 2016) {
            val size = min(2016, all.size - from)
            val begins = (from + 9407) / 9408 * 9408
            val split = begins.takeIf { it < from + size }
            val parts = if (split == null) listOf(2016 to false) else if (split == from) listOf(2016 to true) else listOf(split - from to false, from + 2016 - split to true)
            audio += sector {
                put((parts.size + 1 shl 5 or (if (split != null) 4 else 0)).toByte())
                putShort((0x2000 or (32 - 1 - (parts.size + 1) * 2 - if (split != null) 3 else 0)).toShort())
                for ((length, first) in parts) putShort((0x1000 or length or if (first) 0x8000 else 0).toShort())
                if (split != null) (split / 9408).let { put((it / 4500).toByte()).put((it / 75 % 60).toByte()).put((it % 75).toByte()) }
                position(32)
                put(all, from, size)
            }
        }
    }
    val sectors = HashMap<Int, ByteArray>()
    sectors[510] = sector { put("SACDMTOC".toByteArray()).put(1).put(20).putInt(64, 540).put(138, 2) }
    sectors[511] = sector {
        put("SACDText".toByteArray()).putShort(16, 64).putShort(18, 300)
        position(64); put(album.toByteArray(Charsets.ISO_8859_1)); position(300); put(artist.toByteArray(Charsets.ISO_8859_1))
    }
    sectors[540] = sector {
        put("TWOCHTOC".toByteArray()).put(1).put(20).putShort(4).put(20, 4).put(21, if (dst) 0 else 2).put(32, 2).put(69, tracks.size.toByte())
        putInt(72, start).putInt(76, start + audio.size - 1).put(90, 2).putShort(128, 3)
    }
    sectors[541] = sector {
        put("SACDTRL1".toByteArray())
        tracks.forEachIndexed { i, track ->
            val end = at.getOrElse(track.firstFrame + track.frames) { audio.size }
            putInt(8 + i * 4, start + at[track.firstFrame]).putInt(1028 + i * 4, (end - at[track.firstFrame] + if (dst) 0 else 1).coerceAtMost(audio.size - at[track.firstFrame]))
        }
    }
    sectors[542] = sector {
        put("SACDTRL2".toByteArray())
        tracks.forEachIndexed { i, track ->
            for ((place, frame) in listOf(8 + i * 4 to track.firstFrame, 1028 + i * 4 to track.frames)) put(place, (frame / 4500).toByte()).put(place + 1, (frame / 75 % 60).toByte()).put(place + 2, (frame % 75).toByte())
        }
    }
    sectors[543] = sector {
        put("SACDTTxt".toByteArray())
        var free = 8 + tracks.size * 2
        tracks.forEachIndexed { i, track ->
            putShort(8 + i * 2, free.toShort())
            position(free)
            val texts = listOf(1 to track.title, 2 to track.artist).filter { it.second.isNotEmpty() }
            put(texts.size.toByte()).put(ByteArray(3))
            for ((type, text) in texts) put(type.toByte()).put(0).put(text.toByteArray(Charsets.ISO_8859_1)).put(0)
            free = position()
        }
    }
    return ByteArray((start + audio.size) * 2048).also { image ->
        sectors.forEach { (sector, bytes) -> bytes.copyInto(image, sector * 2048) }
        audio.forEachIndexed { i, bytes -> bytes.copyInto(image, (start + i) * 2048) }
    }
}

private fun sector(write: ByteBuffer.() -> Unit) = ByteArray(2048).also { ByteBuffer.wrap(it).write() }

/** Frames of a disc from the bytes of its channels. */
internal fun discFrames(left: ByteArray, right: ByteArray): List<ByteArray> = interleaved(left, right).toList().chunked(9408).map { it.toByteArray() }

/** Packs frames as a disc's encoder does, with filters fitted to their bits. */
internal class DstEncoder(private val channels: Int, private val ownTables: Boolean = true, private val halfChance: Boolean = true,
    private val order: Int = 40, private val prediction: Int = 1) {
    private val bits = ArrayList<Boolean>()

    fun uncoded(frame: ByteArray) = byteArrayOf(0) + frame

    fun encode(frame: ByteArray): ByteArray {
        bits.clear()
        val time = frame.size / channels * 8
        val values = Array(channels) { channel -> IntArray(time) { t -> if (frame[t / 8 * channels + channel].toInt() shr (7 - t % 8) and 1 == 1) 1 else -1 } }
        val tables = if (ownTables) channels else 1
        val filters = List(tables) { fit(values[it]) }
        fun filterOf(channel: Int) = if (ownTables) channel else 0
        fun past(channel: Int, t: Int) = if (t >= 0) values[channel][t] else if (t % 2 == 0) 1 else -1
        fun predict(channel: Int, t: Int): Int = filters[filterOf(channel)].let { filter -> filter.indices.sumOf { filter[it] * past(channel, t - 1 - it) } }
        val sums = Array(channels) { channel -> IntArray(time) { predict(channel, it) } }
        fun wrong(channel: Int, t: Int) = (sums[channel][t] < 0) != (values[channel][t] < 0)
        val chances = List(tables) { table ->
            IntArray(32) { level ->
                var all = 1; var missed = 1
                for (channel in 0 until channels) if (filterOf(channel) == table) for (t in 0 until time) if (min(abs(sums[channel][t]) / 8, 31) == level) {
                    all++
                    if (wrong(channel, t)) missed++
                }
                (256 * missed / all).coerceIn(1, 128)
            }
        }
        // coded, one segment for everything, the same one for both kinds of tables
        put(1, 1); put(1, 1); put(1, 1); put(1, 1); put(1, 1)
        if (channels > 1 && !ownTables) put(1, 1) else { put(0, 1); if (channels > 1) put(1, 1) }
        repeat(channels) { put(if (halfChance) 1 else 0, 1) }
        for (filter in filters) table(filter, 7, 9, FILTER)
        for (chance in chances) table(chance, 6, 7, CHANCE, 1)
        put(0, 1)
        val coder = Coder()
        coder.code((Integer.reverse(filters[0][0] and 127) ushr 25) + 1, true)
        for (t in 0 until time) for (channel in 0 until channels) {
            val table = filterOf(channel)
            val chance = if (halfChance && t < filters[table].size) 128 else chances[table][min(abs(sums[channel][t]) / 8, 31)]
            coder.code(chance, wrong(channel, t))
        }
        coder.finish()
        while (bits.size % 8 != 0) bits += false
        return ByteArray(bits.size / 8) { i -> (0..7).fold(0) { byte, b -> byte * 2 + if (bits[i * 8 + b]) 1 else 0 }.toByte() }
    }

    private fun put(value: Int, count: Int) { for (i in count - 1 downTo 0) bits += value shr i and 1 == 1 }

    private fun table(values: IntArray, lengthBits: Int, valueBits: Int, factors: List<List<Int>>, least: Int = 0) {
        put(values.size - 1, lengthBits)
        if (prediction < 0) {
            put(0, 1)
            return values.forEach { put(it - least and ((1 shl valueBits) - 1), valueBits) }
        }
        put(1, 1); put(prediction, 2)
        val weights = factors[prediction]
        for (i in weights.indices) put(values[i] - least and ((1 shl valueBits) - 1), valueBits)
        put(LOW, 3)
        for (i in weights.size until values.size) {
            val sum = weights.indices.sumOf { weights[it] * values[i - 1 - it] }
            val guess = if (sum >= 0) (sum + 4) / 8 else -((3 - sum) / 8)
            val rest = values[i] + guess
            repeat(abs(rest) shr LOW) { put(0, 1) }
            put(1, 1)
            put(abs(rest) and (1 shl LOW) - 1, LOW)
            if (rest != 0) put(if (rest < 0) 1 else 0, 1)
        }
    }

    // the least squares prediction of a bit from those before it
    private fun fit(values: IntArray): IntArray {
        val r = DoubleArray(order + 1) { lag -> (lag until values.size).sumOf { values[it] * values[it - lag] }.toDouble() }
        r[0] *= 1.0001
        var a = DoubleArray(order + 1).also { it[0] = 1.0 }
        var error = r[0]
        for (m in 1..order) {
            val k = -(0 until m).sumOf { a[it] * r[m - it] } / error
            a = DoubleArray(order + 1) { if (it > m) 0.0 else a[it] + k * a[m - it] }
            error *= 1 - k * k
        }
        val most = a.drop(1).maxOf(::abs)
        return IntArray(order) { (-a[it + 1] * 200 / maxOf(most, 1.0)).roundToInt() }
    }

    // carries go back into the bits that are already there
    private inner class Coder {
        private var low = 0
        private var range = 4095

        fun code(chance: Int, wrong: Boolean) {
            val part = (range shr 8 or (range shr 7 and 1)) * chance
            if (wrong) { low += range - part; range = part } else range -= part
            carry()
            while (range < 2048) {
                bits += low and 2048 != 0
                low = low shl 1 and 4095
                range = range shl 1
            }
        }

        fun finish() {
            low += range - 1
            carry()
            put(low, 12)
        }

        private fun carry() {
            if (low < 4096) return
            low -= 4096
            var at = bits.size - 1
            while (bits[at]) bits[at--] = false
            bits[at] = true
        }
    }

    private companion object {
        const val LOW = 3
        val FILTER = listOf(listOf(-8), listOf(-16, 8), listOf(-9, -5, 6))
        val CHANCE = listOf(listOf(-8), listOf(-16, 8), listOf(-24, 24, -8))
    }
}
