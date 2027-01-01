package com.aurora.music.playback.proof

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import kotlin.concurrent.thread

class ProofRingTest {
    private fun room(bytes: Int = 4 * ProofHeader.LARGEST) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private class Record(val header: ProofHeader, val samples: IntArray)

    private fun records(from: ByteBuffer, size: Int): List<Record> = buildList {
        var at = 0
        while (at < size) {
            val header = ProofHeader()
            assertTrue(header.read(from, at, size))
            val samples = IntArray(if (header.bytes == 0) 0 else header.frames * header.channels)
            unpackProof(from, at + ProofHeader.SIZE, header.encoding, samples.size, samples, BitSet())
            add(Record(header, samples))
            at += ProofHeader.padded(header.bytes)
        }
        assertEquals(size, at)
    }

    // native/tests/proof_tap_test.cpp writes the same bytes
    @Test fun theBytesAreThoseOfTheNativeTap() {
        val fixed = "0c00000001000200020000000200000003000000070000000200000001000000" + "010000ffffffffff7f00008000000000"
        val source = ByteBuffer.wrap(byteArrayOf(1, 0, 0, -1, -1, -1, -1, -1, 0x7F, 0, 0, -0x80))
        val ring = ProofRing(0)
        val into = room()
        // what was there before must not show in the padding
        repeat(3) { ring.push(DoubleArray(16_376) { -1 / FULL_SCALE }, 8_188, 2, 1, 1, 0); ring.read(into) }
        ring.push(source, 0, 2, ProofEncoding.S24, 2, 3, 7, 0x0000000100000002, ProofFlags.LEFT_OUT)
        val size = ring.read(into)
        assertEquals(fixed, (0 until size).joinToString("") { "%02x".format(into.get(it)) })

        val bytes = ByteBuffer.wrap(fixed.chunked(2).map { it.toInt(16).toByte() }.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        val record = records(bytes, bytes.capacity()).single()
        with(record.header) {
            assertEquals(listOf<Any>(12, ProofEncoding.S24, 2, ProofFlags.LEFT_OUT, 2, 3, 7, 0x0000000100000002),
                listOf<Any>(this.bytes, encoding, channels, flags, frames, epoch, song, frame))
        }
        assertArrayEquals(intArrayOf(1 shl 8, -1 shl 8, 0x7FFFFF shl 8, -0x800000 shl 8), record.samples)
    }

    @Test fun whatIsNoRecordIsRefused() {
        fun reads(change: ByteBuffer.() -> Unit): Boolean {
            val buffer = room(64).putInt(0, 8).putShort(4, 0).putShort(6, 2).putInt(12, 2).apply(change)
            return ProofHeader().read(buffer, 0, 64)
        }
        assertTrue(reads { })
        assertFalse(reads { putShort(4, 7) })
        assertFalse(reads { putShort(6, 3) })
        assertFalse(reads { putInt(12, 3) })
        assertFalse(reads { putInt(0, 800); putInt(12, 200) })
        assertFalse(ProofHeader().read(room(31), 0, 31))
    }

    @Test fun everyEncodingBecomesTheSameInt() {
        for (encoding in ProofEncoding.entries) for (value in listOf(-0x12345600, 0x7FFFFF00, Int.MIN_VALUE)) {
            val buffer = room(8)
            put(buffer, 0, encoding, value)
            val into = IntArray(1)
            val odd = BitSet()
            unpackProof(buffer, 0, encoding, 1, into, odd)
            assertEquals(encoding.name, if (encoding == ProofEncoding.S16) value and -0x10000 else value, into[0])
            assertTrue(odd.isEmpty)
        }
        for (value in listOf(1.0, -1.1, .1, Double.NaN, Double.POSITIVE_INFINITY)) {
            val odd = BitSet()
            unpackProof(room(8).putDouble(0, value), 0, ProofEncoding.F64, 1, IntArray(1), odd)
            assertTrue("$value", odd[0])
        }
    }

    @Test fun doublesAreKeptAsIntsUnlessTheyLieBetweenThem() {
        val ring = ProofRing(0)
        val into = room()
        ring.push(doubleArrayOf(-1.0, 1 / FULL_SCALE, -0.0, .5), 2, 2, 1, 1, 0)
        val whole = records(into, ring.read(into)).single()
        assertEquals(ProofEncoding.S32, whole.header.encoding)
        assertArrayEquals(intArrayOf(Int.MIN_VALUE, 1, 0, 1 shl 30), whole.samples)
        ring.push(doubleArrayOf(.5, .25, .1, .5), 2, 2, 1, 1, 2)
        assertEquals(ProofEncoding.F32, records(into, ring.read(into)).single().header.encoding)
        val odd = BitSet()
        unpackProof(into, ProofHeader.SIZE, ProofEncoding.F32, 4, IntArray(4), odd)
        assertEquals(4, odd.cardinality())
    }

    @Test fun aLargeBlockComesInPartsWithOneStartAndOneGap() {
        val ring = ProofRing(1 shl 20)
        val frames = 20_000
        ring.push(DoubleArray(frames * 2) { it / FULL_SCALE }, frames, 2, 1, 1, 5, ProofFlags.STARTS or ProofFlags.GAP or ProofFlags.LOST)
        val into = room()
        val parts = records(into, ring.read(into))
        assertEquals(listOf(ProofFlags.STARTS or ProofFlags.GAP or ProofFlags.LOST, ProofFlags.LOST, ProofFlags.LOST), parts.map { it.header.flags })
        var next = 5L
        for (part in parts) {
            assertEquals(next, part.header.frame)
            for (i in part.samples.indices) assertEquals((next - 5).toInt() * 2 + i, part.samples[i])
            next = part.header.end
        }
        assertEquals(frames + 5L, next)
    }

    @Test fun aFullRingKeepsRoomForNotesAndTellsWhenThatIsGone() {
        val ring = ProofRing(0)
        val samples = DoubleArray(2_048)
        repeat(40) { ring.push(samples, 1_024, 2, 1, 1, it * 1_024L) }
        assertFalse(ring.takeBroken())
        val into = room()
        val seen = records(into, ring.read(into))
        // 15 of them fit in 128 kb with the room for notes, and one note stands for the rest
        assertEquals((0 until 16).map { it * 1_024L }, seen.map { it.header.frame })
        assertEquals((0 until 16).map { if (it < 15) 8_192 else 0 }, seen.map { it.header.bytes })
        assertTrue(seen.all { it.header.frames == 1_024 })
        repeat(15) { ring.push(samples, 1_024, 2, 1, 1, 0) }
        repeat(ProofRing.NOTES / ProofHeader.SIZE) { ring.note(0, 1, 1, 1, ProofFlags.LEFT_OUT) }
        assertFalse(ring.takeBroken())
        repeat(400) { ring.note(0, 1, 1, 1, ProofFlags.LEFT_OUT) }
        assertTrue(ring.takeBroken())
        assertFalse(ring.takeBroken())
    }

    @Test fun whatDoesNotFitIsToldOnceUntilSomethingElseComes() {
        val ring = ProofRing(0)
        val samples = DoubleArray(2_048)
        fun push(frame: Long, epoch: Int = 1, song: Int = 1, flags: Int = 0) = ring.push(samples, 1_024, 2, epoch, song, frame, flags)
        repeat(1_000) { push(it * 1_024L) }
        // the index goes back, so what was recorded there before is out of date
        push(0)
        push(1_024)
        push(2_048, flags = ProofFlags.LEFT_OUT)
        push(3_072)
        push(4_096, epoch = 2)
        push(5_120, epoch = 2, song = 2)
        push(6_144, epoch = 2, song = 2)
        ring.note(0, 1_024, 2, 2, ProofFlags.LEFT_OUT)
        assertFalse(ring.takeBroken())
        val into = room()
        fun notes() = records(into, ring.read(into)).filter { it.header.bytes == 0 }.map { with(it.header) { listOf<Any>(frame, epoch, song, flags) } }
        assertEquals(listOf(listOf<Any>(15_360L, 1, 1, 0), listOf<Any>(0L, 1, 1, 0), listOf<Any>(2_048L, 1, 1, ProofFlags.LEFT_OUT), listOf<Any>(3_072L, 1, 1, 0),
            listOf<Any>(4_096L, 2, 1, 0), listOf<Any>(5_120L, 2, 2, 0), listOf<Any>(0L, 2, 2, ProofFlags.LEFT_OUT)), notes())
        // after a block that fits it is told again
        repeat(20) { push(7_168 + it * 1_024L, epoch = 2, song = 2) }
        assertEquals(listOf(listOf<Any>(7_168 + 15 * 1_024L, 2, 2, 0)), notes())
    }

    @Test fun nothingIsMixedUpBetweenTwoThreads() {
        val ring = ProofRing(0)
        val total = 2_000_000
        val writer = thread {
            val samples = DoubleArray(3_000)
            var frame = 0
            var turn = 0
            while (frame < total) {
                val count = 1 + turn++ * 7 % 1_500
                for (i in 0 until count * 2) samples[i] = (frame * 2 + i) / FULL_SCALE
                ring.push(samples, count, 2, 1, 1, frame.toLong())
                frame += count
            }
            ring.close()
        }
        val into = room()
        var next = 0L
        var heard = 0L
        while (true) {
            val over = ring.closed
            val size = ring.read(into)
            for (record in records(into, size)) {
                assertTrue(record.header.frame >= next)
                next = record.header.end
                for (i in record.samples.indices) if (record.samples[i] != record.header.frame.toInt() * 2 + i) throw AssertionError("frame ${record.header.frame}")
                if (record.header.bytes > 0) heard += record.header.frames
            }
            if (over && size == 0) break
        }
        writer.join()
        assertTrue("$heard", heard > 0)
        assertTrue(next <= total + 1_500)
    }
}
