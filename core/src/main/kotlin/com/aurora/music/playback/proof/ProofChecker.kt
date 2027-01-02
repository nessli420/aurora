package com.aurora.music.playback.proof

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import kotlin.math.abs

/** what is known of a song: the bits of its file if that holds lossless integers, and whether the decoder gives all of them. */
data class ProofSong(val fileBits: Int? = null, val allBits: Boolean = true)

/** compares samples that carry the same epoch and index. It never looks for a place where they would fit, and one thread uses it. */
class ProofChecker {
    private class Block(val epoch: Int, val song: Int, var frame: Long, var frames: Int, val channels: Int, var at: Long, val starts: Boolean, var bits: Int) {
        val end: Long get() = frame + frames
    }

    private class Mark(val epoch: Int, val song: Int, val from: Long, var to: Long)

    private class Output(val header: ProofHeader, val samples: IntArray, val odd: BitSet, val round: Long)

    private class Counts(val song: Int) {
        var bits = 32
        var used = 0
        var compared = 0L
        var samples = 0L
        var different = 0L
        var largest = 0L
        var first: ProofDifference? = null
        var sounding = 0L
        var lost = 0L
        var interruptions = 0
        var leftOut = 0L
        var unseen = 0L
    }

    private val buffer = ByteBuffer.allocateDirect(4 * ProofHeader.LARGEST).order(ByteOrder.LITTLE_ENDIAN)
    private val header = ProofHeader()
    private val scratch = IntArray(ProofHeader.LARGEST / 2)
    private val last = IntArray(2)

    private var reference: ProofReader? = null
    private var output: ProofReader? = null
    private var point: ProofPoint? = null
    private var rate = 0
    private var songs: (Int) -> ProofSong = { ProofSong() }

    // the decoded samples that the output may still bring
    private var window = IntArray(0)
    private var filled = 0L
    private val blocks = ArrayDeque<Block>()
    private val marks = ArrayDeque<Mark>()
    private val waiting = ArrayDeque<Output>()
    private val fractions = HashSet<Int>()
    private var round = 0L

    // where the first decoded samples lie, as nothing can be said about what was before them
    private var begun = false
    private var beginEpoch = 0
    private var beginFrame = 0L
    private var running = false
    private var epoch = 0
    private var next = 0L
    private var gapAt = -1L

    private var counts = Counts(0)
    // false until the output brings a song, which may be another one than before
    private var known = false

    /** [windowFrames] with [channels] are kept. A difference stays with its song, everything else has to show again. */
    fun attach(reference: ProofReader, output: ProofReader, point: ProofPoint, rate: Int, channels: Int, windowFrames: Int, songs: (Int) -> ProofSong) {
        detach()
        this.reference = reference
        this.output = output
        this.point = point
        this.rate = rate
        this.songs = songs
        window = IntArray(windowFrames * channels)
    }

    fun detach() {
        reference = null
        output = null
        window = IntArray(0)
        fractions.clear()
        known = false
        realign()
    }

    /** forgets what was found, not the decoded samples. */
    fun startOver() { counts = Counts(counts.song) }

    fun step() {
        val reference = reference ?: return
        val output = output ?: return
        round++
        // the decoder is always ahead, so what the output just brought is among its samples by now
        val whole = drain(output) { at -> keep(at) } and drain(reference) { at -> remember(at) }
        // both have to be asked
        if (!whole or output.takeBroken() or reference.takeBroken()) {
            skip(output)
            skip(reference)
            realign()
            return
        }
        while (waiting.isNotEmpty()) {
            val record = waiting.first()
            if (record.round == round && !covered(record.header)) break
            compare(waiting.removeFirst())
        }
    }

    val report: ProofReport get() {
        if (!known) return ProofReport(ProofState.WAITING, point = point, rate = rate)
        val c = counts
        val song = songs(c.song)
        val state = when {
            // silence that differs does not tell yet whether the song has values between the steps
            c.different > 0 && (c.used != 0 || song.fileBits != null) -> ProofState.DIFFERENT
            c.song in fractions -> ProofState.UNAVAILABLE
            c.compared < rate || c.sounding * 10 < rate -> ProofState.WAITING
            c.lost > 0 || c.interruptions > 0 -> ProofState.INTERRUPTED
            else -> ProofState.SAME
        }
        return ProofReport(state, ProofReason.FRACTIONS.takeIf { state == ProofState.UNAVAILABLE }, point, rate, if (c.compared > 0) c.bits else 0,
            if (c.used == 0) 0 else 32 - c.used.countTrailingZeroBits(), song.fileBits, song.allBits, c.compared, c.samples, c.different, c.largest,
            c.first, c.lost, c.interruptions, c.leftOut, c.unseen)
    }

    private fun realign() {
        blocks.clear()
        marks.clear()
        waiting.clear()
        begun = false
        running = false
        gapAt = -1
        last.fill(0)
        if (counts.different == 0L) counts = Counts(counts.song)
    }

    // false if something in it was no record
    private inline fun drain(reader: ProofReader, take: (Int) -> Unit): Boolean {
        while (true) {
            val size = reader.read(buffer)
            if (size <= 0) return true
            var at = 0
            while (at < size) {
                if (!header.read(buffer, at, size)) return false
                take(at + ProofHeader.SIZE)
                at += ProofHeader.padded(header.bytes)
            }
        }
    }

    private fun skip(reader: ProofReader) { while (reader.read(buffer) > 0) Unit }

    private fun keep(at: Int) {
        val h = ProofHeader().also { it.read(buffer, at - ProofHeader.SIZE, buffer.capacity()) }
        // samples that are not compared only count
        val count = if (h.has(ProofFlags.LOST or ProofFlags.LEFT_OUT) || h.bytes == 0) 0 else h.frames * h.channels
        val samples = IntArray(count)
        val odd = BitSet()
        unpackProof(buffer, at, h.encoding, count, samples, odd)
        waiting.addLast(Output(h, samples, odd, round))
    }

    private fun remember(at: Int) {
        val h = header
        if (h.has(ProofFlags.LEFT_OUT)) leaveOut(h)
        if (h.has(ProofFlags.LEFT_OUT) && h.bytes == 0) return
        // what was decoded for these frames before does not play any more
        while (blocks.isNotEmpty() && blocks.last().epoch == h.epoch && blocks.last().end > h.frame) {
            val block = blocks.last()
            if (block.frame >= h.frame) blocks.removeLast()
            else block.frames = (h.frame - block.frame).toInt()
        }
        if (h.has(ProofFlags.STARTS) && !h.has(ProofFlags.LEFT_OUT)) {
            marks.removeAll { it.epoch == h.epoch && it.from >= h.frame }
            for (mark in marks) if (mark.epoch == h.epoch) mark.to = minOf(mark.to, h.frame)
        }
        val count = h.frames * h.channels
        if (h.bytes == 0 || count == 0 || count > window.size) return
        if (!begun) {
            begun = true
            beginEpoch = h.epoch
            beginFrame = h.frame
        }
        val odd = BitSet()
        unpackProof(buffer, at, h.encoding, count, scratch, odd)
        if (!odd.isEmpty) ruleOut(h.song)
        store(h, count)
    }

    private fun store(h: ProofHeader, count: Int) {
        while (blocks.isNotEmpty() && blocks.first().at < filled + count - window.size) {
            val block = blocks.first()
            val gone = ((filled + count - window.size - block.at + block.channels - 1) / block.channels).toInt()
            if (gone >= block.frames) { blocks.removeFirst(); continue }
            block.frame += gone
            block.frames -= gone
            block.at += gone.toLong() * block.channels
        }
        val offset = (filled % window.size).toInt()
        val first = minOf(count, window.size - offset)
        scratch.copyInto(window, offset, 0, first)
        scratch.copyInto(window, 0, first, count)
        var bits = 0
        for (i in 0 until count) bits = bits or scratch[i]
        val before = blocks.lastOrNull()
        if (before != null && !h.has(ProofFlags.STARTS) && before.epoch == h.epoch && before.song == h.song && before.channels == h.channels &&
            before.end == h.frame && before.at + before.frames.toLong() * before.channels == filled) {
            before.frames += h.frames
            before.bits = before.bits or bits
        } else blocks.addLast(Block(h.epoch, h.song, h.frame, h.frames, h.channels, filled, h.has(ProofFlags.STARTS), bits))
        filled += count
    }

    private fun leaveOut(h: ProofHeader) {
        val before = marks.lastOrNull()
        if (before != null && before.epoch == h.epoch && before.song == h.song && h.frame in before.from..before.to) before.to = maxOf(before.to, h.end)
        else marks.addLast(Mark(h.epoch, h.song, h.frame, h.end))
    }

    private fun blockAt(epoch: Int, frame: Long) = blocks.lastOrNull { it.epoch == epoch && frame >= it.frame && frame < it.end }

    private fun markAt(epoch: Int, frame: Long) = marks.lastOrNull { it.epoch == epoch && frame >= it.from && frame < it.to }

    // where the next block or mark begins or this one ends
    private fun edge(epoch: Int, frame: Long, end: Long, block: Block?, mark: Mark?): Long {
        var to = end
        if (block != null) to = minOf(to, block.end) else for (b in blocks) if (b.epoch == epoch && b.frame > frame) to = minOf(to, b.frame)
        if (mark != null) to = minOf(to, mark.to) else for (m in marks) if (m.epoch == epoch && m.from > frame) to = minOf(to, m.from)
        return to
    }

    private fun beforeBegin(h: ProofHeader) = !begun || h.epoch - beginEpoch < 0

    private fun covered(h: ProofHeader): Boolean {
        if (!begun) return false
        if (beforeBegin(h)) return true
        var at = if (h.epoch == beginEpoch) maxOf(h.frame, beginFrame) else h.frame
        while (at < h.end) {
            val block = blockAt(h.epoch, at)
            val mark = markAt(h.epoch, at)
            if (block == null && mark == null) return false
            at = edge(h.epoch, at, h.end, block, mark)
        }
        return true
    }

    private fun compare(record: Output) {
        val h = record.header
        if (running && h.epoch - epoch < 0 || beforeBegin(h)) return
        if (!running || h.epoch != epoch) enter(h)
        if (h.has(ProofFlags.STARTS)) gapAt = -1
        else if (h.has(ProofFlags.GAP)) gapAt = h.frame
        if (h.frames == 0) return
        val begin = if (h.epoch == beginEpoch) beginFrame else Long.MIN_VALUE
        if (h.end <= begin) {
            next = h.end
            gapAt = -1
            return
        }
        // an index that was passed over was not recorded
        if (h.frame > next) counts.unseen += h.frame - maxOf(next, minOf(begin, h.frame))
        var at = maxOf(h.frame, begin)
        while (at < h.end) {
            val block = blockAt(h.epoch, at)
            val mark = markAt(h.epoch, at)
            val to = edge(h.epoch, at, h.end, block, mark)
            turn(block?.song ?: mark?.song ?: h.song)
            if (gapAt >= 0) {
                // what was before the first decoded samples is not known, and a start may come late
                if (gapAt > begin && !(block != null && block.starts && block.frame == gapAt)) counts.interruptions++
                gapAt = -1
            }
            // frames that go out again are compared again, but count once
            val fresh = maxOf(0L, to - maxOf(at, next))
            when {
                h.has(ProofFlags.LOST) -> counts.lost += fresh
                h.has(ProofFlags.LEFT_OUT) || mark != null -> counts.leftOut += fresh
                h.bytes == 0 || block == null -> counts.unseen += fresh
                else -> compare(record, block, at, (to - at).toInt(), fresh)
            }
            at = to
        }
        next = maxOf(next, h.end)
        marks.removeAll { it.epoch == epoch && it.to + window.size < next }
    }

    private fun enter(h: ProofHeader) {
        running = true
        epoch = h.epoch
        next = h.frame
        gapAt = -1
        blocks.removeAll { it.epoch - epoch < 0 }
        marks.removeAll { it.epoch - epoch < 0 }
    }

    private fun turn(song: Int) {
        if (if (known) song - counts.song > 0 else song != counts.song) {
            counts = Counts(song)
            fractions.removeAll { it - song < 0 }
        }
        known = true
    }

    // a song with values between the steps can't be compared, nor could the silence before them
    private fun ruleOut(song: Int) {
        if (fractions.add(song) && song == counts.song && songs(song).fileBits == null) counts = Counts(song)
    }

    private fun compare(record: Output, block: Block, from: Long, frames: Int, fresh: Long) {
        val h = record.header
        val song = block.song
        // without a number of bits the source may have had any value
        if (songs(song).fileBits == null && !h.encoding.isFloat && h.encoding.bits < 32 && block.bits and (-1 ushr h.encoding.bits) != 0) ruleOut(song)
        if (song in fractions) return
        val c = counts
        c.bits = minOf(c.bits, h.encoding.bits)
        val channels = maxOf(h.channels, block.channels)
        var theirs = ((block.at + (from - block.frame) * block.channels) % window.size).toInt()
        var ours = ((from - h.frame) * h.channels).toInt()
        val clean = record.odd.isEmpty
        var used = 0
        var index = from
        repeat(frames) {
            var sounds = false
            for (channel in 0 until channels) {
                var at = theirs + if (block.channels == 1) 0 else channel
                if (at >= window.size) at -= window.size
                val expected = window[at]
                val mine = ours + if (h.channels == 1) 0 else channel
                val actual = record.samples[mine]
                used = used or expected
                // one value that lasts is as silent as none
                if (expected != last[channel] && (expected > QUIET || expected < -QUIET)) sounds = true
                last[channel] = expected
                if (expected != actual || !clean && record.odd[mine]) {
                    c.different++
                    c.largest = maxOf(c.largest, 1, abs(expected.toLong() - actual))
                    if (c.first == null) c.first = ProofDifference(index, channel, expected, actual, c.compared + maxOf(0L, index - (from + frames - fresh)))
                }
            }
            if (sounds && index >= from + frames - fresh) c.sounding++
            theirs += block.channels
            if (theirs >= window.size) theirs -= window.size
            ours += h.channels
            index++
        }
        c.used = c.used or used
        c.compared += fresh
        c.samples += fresh * channels
    }

    private companion object {
        // one step of 16 bits
        const val QUIET = 1 shl 16
    }
}
