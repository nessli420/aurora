package com.aurora.music.playback.proof

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.pow
import kotlin.math.roundToLong

class ProofCheckerTest {
    private fun ProofRig.same(frames: Long = handed) {
        assertEquals(ProofReport(ProofState.SAME, point = ProofPoint.WASAPI, rate = rate, bits = report.bits, bitsUsed = report.bitsUsed, fileBits = report.fileBits,
            comparedFrames = frames, comparedSamples = frames * 2), report)
    }

    private fun ProofRig.different(frame: Long, channel: Int = 0) {
        assertEquals(ProofState.DIFFERENT, report.state)
        assertTrue(wrong > 0)
        assertEquals(wrong, report.differentSamples)
        assertEquals(frame, report.first!!.frame)
        assertEquals(channel, report.first!!.channel)
        assertEquals(0, report.unseenFrames)
    }

    // the smallest step of 24 bits
    private val step = 1 shl 8

    @Test fun theSameSamplesAreTheSameInEveryContainer() {
        for (bits in listOf(16, 24, 32)) for (signal in listOf(pattern(bits), music(bits), noise(bits)))
            for (from in ProofEncoding.entries.filter { it.bits >= bits }) for (to in ProofEncoding.entries.filter { it.bits >= bits }) {
                val rig = ProofRig(8_000, 1_600, from = from, to = to, signal = signal, info = { ProofSong(bits) })
                rig.play(10_000)
                rig.same()
                assertEquals("$from to $to", bits, rig.report.bitsUsed)
                assertEquals(to.bits, rig.report.bits)
            }
    }

    @Test fun neitherTheSizeOfTheBlocksNorTheRateMatters() {
        for (block in listOf(1, 89, 96, 256, 1_024, 65_535)) ProofRig(44_100, block = block).apply { play(70_000); same() }
        for (rate in listOf(705_600, 768_000)) for (block in listOf(1_024, 65_535))
            ProofRig(rate, rate / 10, block, ProofEncoding.S32, ProofEncoding.S32, signal = pattern(32), info = { ProofSong(32) }).apply { play(rate + 1_000); same() }
    }

    @Test fun oneChannelIsComparedWithBothSides() {
        val rig = ProofRig(inChannels = 1)
        rig.play(50_000)
        rig.same()
        rig.change = { frame, channel, value -> if (frame == 60_001L && channel == 1) value + step else value }
        rig.play(20_000)
        rig.different(60_001, 1)
    }

    @Test fun anAlbumWithoutGapsIsTheSameAndEverySongCountsAlone() {
        val rig = ProofRig()
        rig.play(50_001)
        // the first song ends in the middle of what is queued
        rig.decode(777)
        val join = rig.decoded
        rig.song = 2
        rig.signal = { frame, channel -> music(24)(frame - join, channel) }
        rig.play((join - rig.handed).toInt())
        rig.same(join)
        rig.play(50_000)
        rig.same(50_000)
    }

    @Test fun aSeekTakesTheNewSamplesThoughTheOldOnesAreStillThere() {
        for (restarts in listOf(true, false)) for (read in listOf(true, false)) {
            val rig = ProofRig()
            rig.play(60_000)
            // the old ones for the same indices were read already or wait in the ring
            rig.decode(3_000)
            if (read) rig.checker.step()
            rig.seek({ frame, channel -> pattern(24)(frame + 1_000_003, channel) }, index = if (restarts) 0 else rig.handed)
            rig.play(60_000, ProofFlags.STARTS)
            rig.same(120_000)
        }
    }

    @Test fun aPauseWithItsRampsIsLeftOut() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.change = { _, _, value -> value / 2 }
        rig.play(384, ProofFlags.LEFT_OUT)
        rig.play(384, ProofFlags.LEFT_OUT)
        rig.change = { _, _, value -> value }
        rig.play(50_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(768, rig.report.leftOutFrames)
        assertEquals(100_000, rig.report.comparedFrames)
        assertEquals(0, rig.report.interruptions)
    }

    @Test fun framesThatGoOutAgainCountOnce() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.handed -= 480
        rig.play(10_000)
        rig.same(59_520)
        rig.handed -= 480
        rig.change = { frame, channel, value -> if (frame == 59_100L && channel == 0) value + step else value }
        rig.play(480)
        rig.different(59_100)
        assertEquals(59_520, rig.report.comparedFrames)
    }

    @Test fun oneBitIsFoundAfterAMillionGoodFrames() {
        for ((bit, size) in listOf(8 to (1L shl 8), 31 to (1L shl 31))) {
            val rig = ProofRig(signal = noise(24))
            rig.play(1_000_000)
            rig.same()
            rig.change = { frame, channel, value -> if (frame == 1_000_123L && channel == 1) value xor (1 shl bit) else value }
            rig.play(1_000)
            rig.different(1_000_123, 1)
            val expected = noise(24)(1_000_123, 1)
            assertEquals(ProofDifference(1_000_123, 1, expected, expected xor (1 shl bit), 1_000_123), rig.report.first)
            assertEquals(1, rig.report.differentSamples)
            assertEquals(size, rig.report.largest)
            assertEquals(1_001_000, rig.report.comparedFrames)
        }
    }

    @Test fun volumeDitherAndASecondResamplingAreFound() {
        val song = music(24)
        val quieter = 10.0.pow(-.1 / 20)
        val changes = listOf<Signal>(
            { frame, channel -> ((song(frame, channel) shr 8) * quieter).roundToLong().toInt() shl 8 },
            { frame, channel -> song(frame, channel) + ((frame * 7 + channel) % 3 - 1).toInt() * step },
            // 44.1 to 48 khz and back, between neighbours
            { frame, channel -> resampled(song, frame, channel) },
        )
        for (wrongly in changes) {
            val rig = ProofRig(44_100, signal = song)
            rig.change = { frame, channel, _ -> wrongly(frame, channel) }
            rig.play(60_000)
            val first = (0L until 60_000).first { f -> (0..1).any { wrongly(f, it) != song(f, it) } }
            rig.different(first, (0..1).first { wrongly(first, it) != song(first, it) })
            assertEquals(60_000, rig.report.comparedFrames)
        }
    }

    private fun resampled(signal: Signal, frame: Long, channel: Int): Int {
        fun between(position: Double, at: (Long) -> Double): Double {
            val before = position.toLong()
            return at(before) + (at(before + 1) - at(before)) * (position - before)
        }
        val up = { index: Long -> between(index * 44_100.0 / 48_000) { (signal(it, channel) shr 8).toDouble() } }
        return between(frame * 48_000.0 / 44_100, up).roundToLong().toInt() shl 8
    }

    @Test fun missingAndDoubledFramesAreFound() {
        val song = pattern(24)
        for (shift in listOf(1L, -1L, 1_024L)) {
            val rig = ProofRig()
            rig.play(50_000)
            rig.change = { frame, channel, value -> if (frame < 50_500) value else song(frame + shift, channel) }
            rig.play(5_000)
            rig.different(50_500)
            // it stays wrong from there on
            assertTrue(rig.report.differentSamples > 8_900)
        }
    }

    @Test fun aJoinThatIsOffByOneBelongsToTheNextSong() {
        for (shift in listOf(1L, -1L)) {
            val rig = ProofRig()
            rig.play(50_000)
            val join = rig.decoded
            rig.song = 2
            val next: Signal = { frame, channel -> noise(24)(frame - join, channel) }
            rig.signal = next
            rig.play((join - rig.handed).toInt())
            rig.same(join)
            rig.change = { frame, channel, _ -> next(frame + shift, channel) }
            rig.play(50_000)
            rig.different(join)
            assertEquals(50_000, rig.report.comparedFrames)
        }
    }

    @Test fun sidesPolarityDepthAndPaddingAreFound() {
        val song = noise(24)
        val cut = { _: Long, _: Int, value: Int -> value and -0x10000 }
        val wrongs = listOf<(Long, Int, Int) -> Int>({ frame, channel, _ -> song(frame, 1 - channel) }, { _, _, value -> -value }, cut)
        for (wrongly in wrongs) {
            val rig = ProofRig(signal = song, to = ProofEncoding.S24_IN_32)
            rig.change = wrongly
            rig.play(50_000)
            rig.different(0)
        }
        val padding = ProofRig(signal = song, to = ProofEncoding.S24_IN_32)
        padding.change = { frame, channel, value -> if (frame == 7L && channel == 0) value or 1 else value }
        padding.play(50_000)
        padding.different(7)
        assertEquals(1, padding.report.differentSamples)
        // the same cut in a real 16-bit output
        val rig = ProofRig(signal = song, to = ProofEncoding.S16)
        rig.change = cut
        rig.play(50_000)
        rig.different(0)
        assertEquals(16, rig.report.bits)
    }

    @Test fun anUnannouncedRampIsFound() {
        val rig = ProofRig(signal = music(24))
        rig.play(50_000)
        val start = rig.handed
        rig.change = { frame, _, value -> if (frame < start + 384) ((value shr 8) * (frame - start) / 384).toInt() shl 8 else value }
        rig.play(50_000)
        rig.different(start)
        assertTrue(rig.report.differentSamples in 700..768)
        assertEquals(100_000, rig.report.comparedFrames)
    }

    @Test fun silenceAloneNeverPasses() {
        for (quiet in listOf<Signal>({ _, _ -> 0 }, { _, _ -> 12_345_600 }, { frame, _ -> if (frame % 2 == 0L) 1 shl 16 else 0 })) {
            val rig = ProofRig(signal = quiet)
            rig.play(300_000)
            assertEquals(ProofState.WAITING, rig.report.state)
            assertEquals(300_000, rig.report.comparedFrames)
            // a tenth of a second of music is enough, and this is a little less
            val from = rig.decoded
            rig.signal = { frame, channel -> if (frame < from + 4_700) noise(24)(frame, channel) else 0 }
            rig.play(20_000)
            assertEquals(ProofState.WAITING, rig.report.state)
            rig.signal = noise(24)
            rig.play(20_000)
            assertEquals(ProofState.SAME, rig.report.state)
        }
    }

    @Test fun lessThanASecondIsNotEnough() {
        val rig = ProofRig()
        rig.play(47_999)
        assertEquals(ProofState.WAITING, rig.report.state)
        rig.play(1)
        rig.same()
    }

    @Test fun oneSideAloneSaysNothing() {
        val nothing = ProofReport(ProofState.WAITING, point = ProofPoint.WASAPI, rate = 48_000)
        val decoder = ProofRig()
        repeat(20) { decoder.decode(4_800); decoder.checker.step() }
        assertEquals(nothing, decoder.report)
        val output = ProofRig()
        repeat(50) { output.decode(2_048, recorded = false); output.hand(2_048); output.checker.step() }
        assertEquals(nothing, output.report)
    }

    @Test fun aCheckThatStartsInTheMiddleWaitsForWhatItSawDecoded() {
        val rig = ProofRig()
        rig.decode(9_600, recorded = false)
        rig.hand(5_000)
        rig.play(60_000)
        rig.same(65_000L - 9_600)
    }

    @Test fun aFullRingLeavesFramesUnseenButAccusesNobody() {
        val rig = ProofRig()
        rig.play(50_000)
        // nobody reads for so long that both rings are full
        val fits = rig.plan.outputBytes / 6
        repeat(3) { rig.decode(fits / 2); rig.hand(fits / 2) }
        rig.checker.step()
        rig.play(50_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertTrue("${rig.report}", rig.report.unseenFrames > fits / 4)
        assertEquals(rig.handed, rig.report.comparedFrames + rig.report.unseenFrames)
    }

    @Test fun aRingThatStaysFullForLongForgetsNoDropout() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.play(50_000, ProofFlags.GAP)
        repeat(50) { rig.decode(10_240); rig.hand(10_240) }
        rig.play(50_000)
        assertEquals(ProofState.INTERRUPTED, rig.report.state)
        assertEquals(1, rig.report.interruptions)
        assertEquals(rig.handed, rig.report.comparedFrames + rig.report.unseenFrames)
    }

    @Test fun aNoteThatComesWhileTheRingsAreReadIsNotMissed() {
        val rig = ProofRig(signal = music(24))
        var fades = false
        rig.attach(object : ProofReader by rig.output {
            private var dry = true
            // the player goes on whenever the output is looked at anew
            override fun read(into: ByteBuffer): Int {
                if (fades && dry) {
                    rig.decode(1_024)
                    rig.reference.note(rig.handed, 1_024, rig.epoch, rig.song, ProofFlags.LEFT_OUT)
                    rig.hand(1_024)
                }
                return rig.output.read(into).also { dry = it == 0 }
            }
        })
        rig.play(50_176)
        fades = true
        rig.change = { _, _, value -> value / 2 }
        repeat(20) { rig.checker.step() }
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(20_480, rig.report.leftOutFrames)
        assertEquals(50_176, rig.report.comparedFrames)
    }

    @Test fun aPlayerOnAnotherThreadIsNeverAccused() {
        val rig = ProofRig(block = 256, signal = music(24))
        val rounds = AtomicInteger()
        val player = thread(isDaemon = true) {
            rig.decode(9_728)
            repeat(6_000) {
                rig.decode(256)
                val faded = it % 3 == 0
                if (faded) rig.reference.note(rig.handed, 256, rig.epoch, rig.song, ProofFlags.LEFT_OUT)
                rig.change = { _, _, value -> if (faded) value / 2 else value }
                rig.hand(256)
                // no ring gets full this way
                if (it % 64 == 0) rounds.get().let { now -> while (rounds.get() == now) Thread.yield() }
            }
        }
        while (player.isAlive) { rig.checker.step(); rounds.incrementAndGet() }
        rig.checker.step()
        assertEquals(0, rig.report.differentSamples)
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(512_000, rig.report.leftOutFrames)
        assertEquals(1_024_000, rig.report.comparedFrames)
    }

    @Test fun decodedSamplesThatWereNotRecordedLeaveNoOldOnesBehind() {
        val rig = ProofRig()
        rig.play(50_000)
        // another deck goes on from here, and its first block did not fit
        rig.signal = noise(24)
        rig.decoded = rig.handed
        rig.reference.note(rig.handed, 1_024, rig.epoch, rig.song, 0)
        rig.decode(1_024, recorded = false)
        rig.play(50_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(1_024, rig.report.unseenFrames)
        assertEquals(98_976, rig.report.comparedFrames)
    }

    @Test fun aLostPacketAndADropoutAreInterruptions() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.play(480, ProofFlags.LOST)
        rig.play(50_000)
        assertEquals(ProofState.INTERRUPTED, rig.report.state)
        assertEquals(480, rig.report.lostFrames)
        assertEquals(100_000, rig.report.comparedFrames)
        val dry = ProofRig()
        dry.play(50_000)
        dry.play(50_000, ProofFlags.GAP)
        assertEquals(ProofState.INTERRUPTED, dry.report.state)
        assertEquals(1, dry.report.interruptions)
        assertEquals(0, dry.report.differentSamples)
    }

    @Test fun theEndAndAStartAreNoInterruptions() {
        val rig = ProofRig()
        rig.play(50_000)
        // silence after the last song, which nothing follows
        rig.output.note(rig.handed, 0, rig.epoch, 0, ProofFlags.GAP)
        rig.checker.step()
        rig.same()
        rig.seek(music(24))
        rig.play(50_000, ProofFlags.GAP or ProofFlags.STARTS)
        rig.same(100_000)
    }

    @Test fun aShortPauseDoesNotHideTheDropoutAfterIt() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.play(384, ProofFlags.LEFT_OUT)
        rig.play(384, ProofFlags.LEFT_OUT)
        rig.play(5_000)
        assertEquals(0, rig.report.interruptions)
        rig.play(50_000, ProofFlags.GAP)
        assertEquals(ProofState.INTERRUPTED, rig.report.state)
        assertEquals(1, rig.report.interruptions)
        // one right where a ramp begins counts as well
        rig.play(384, ProofFlags.LEFT_OUT or ProofFlags.GAP)
        assertEquals(2, rig.report.interruptions)
    }

    @Test fun aLossySongHasNothingToCompare() {
        for (from in listOf(ProofEncoding.S32, ProofEncoding.F64)) {
            val rig = ProofRig(signal = noise(32), from = from, info = { song -> ProofSong(if (song == 1) null else 24) })
            rig.change = { _, _, value -> value and -0x100 }
            rig.play(60_000)
            assertEquals(ProofState.UNAVAILABLE, rig.report.state)
            assertEquals(ProofReason.FRACTIONS, rig.report.reason)
            assertEquals(0, rig.report.comparedFrames)
            // the next song can be compared again
            rig.change = { _, _, value -> value }
            rig.seek(noise(24), song = 2)
            rig.play(60_000)
            rig.same(60_000)
        }
        val fractions = ProofRig(info = { ProofSong(32) })
        fractions.reference.push(DoubleArray(2_048) { .1 + it * 1e-12 }, 1_024, 2, 1, 1, 0)
        fractions.decode(1_024, recorded = false)
        fractions.hand(1_024)
        fractions.checker.step()
        assertEquals(ProofReason.FRACTIONS, fractions.report.reason)
    }

    @Test fun aLossySongThatBeginsWithSilenceIsNotAccused() {
        val dither = { frame: Long, channel: Int, value: Int -> value + ((frame + channel) % 2).toInt() * 65_536 }
        // the silence is longer than the queue
        val quiet: Signal = { frame, channel -> if (frame < 24_000) 0 else noise(32)(frame, channel) }
        val rig = ProofRig(signal = quiet, from = ProofEncoding.S32, to = ProofEncoding.S16, info = { ProofSong() })
        rig.change = dither
        rig.play(10_000)
        assertEquals(ProofState.WAITING, rig.report.state)
        rig.play(60_000)
        assertEquals(ProofReason.FRACTIONS, rig.report.reason)
        assertEquals(0, rig.report.comparedFrames)
        assertEquals(0, rig.report.differentSamples)
        // dithered silence of a lossless file is a difference, and so is music without values between the steps
        val lossless = ProofRig(signal = { _, _ -> 0 }, to = ProofEncoding.S16)
        lossless.change = dither
        lossless.play(10_000)
        lossless.different(0, 1)
        val whole = ProofRig(signal = music(16), from = ProofEncoding.S16, to = ProofEncoding.S16, info = { ProofSong() })
        whole.change = dither
        whole.play(10_000)
        whole.different(0, 1)
    }

    @Test fun aNewStreamHasToShowItForItself() {
        val first = ProofRig()
        first.play(60_000)
        first.same()
        first.play(1_000, ProofFlags.GAP)
        assertEquals(ProofState.INTERRUPTED, first.report.state)
        val second = ProofRig(to = ProofEncoding.S16, signal = { _, _ -> 0 }, checker = first.checker)
        second.play(60_000)
        assertEquals(ProofState.WAITING, second.report.state)
        assertEquals(60_000, second.report.comparedFrames)
        assertEquals(0, second.report.bitsUsed)
        second.signal = pattern(16)
        second.play(60_000)
        second.same()
        assertEquals(16, second.report.bitsUsed)
    }

    @Test fun aDifferenceStaysForItsSongOnly() {
        val rig = ProofRig()
        rig.change = { frame, channel, value -> if (frame == 500L && channel == 0) value + step else value }
        rig.play(200_000)
        rig.different(500)
        // after a seek it is still the same song, and in a new stream too
        rig.seek(music(24))
        rig.play(100_000)
        rig.different(500)
        rig.checker.detach()
        rig.attach()
        assertEquals(ProofState.WAITING, rig.report.state)
        rig.seek(music(24))
        rig.play(60_000)
        rig.different(500)
        // the next one in the same stream is not blamed for it
        rig.song = 2
        val join = rig.decoded
        rig.play(150_000)
        rig.same(rig.handed - join)
    }

    @Test fun startingOverForgetsTheDifferenceAndGoesOnAtOnce() {
        val rig = ProofRig()
        rig.change = { frame, _, value -> if (frame == 500L) value + step else value }
        rig.play(60_000)
        assertEquals(2, rig.report.differentSamples)
        rig.checker.startOver()
        rig.play(50_000)
        rig.same(50_000)
    }

    @Test fun aLostNoteStartsOverInsteadOfAccusing() {
        val rig = ProofRig(signal = music(24))
        rig.play(50_000)
        rig.same()
        // a fade goes out, and what would have told it finds no room
        rig.decode(9_600)
        rig.reference.fillUp()
        rig.reference.note(rig.handed, 1_024, rig.epoch, rig.song, ProofFlags.LEFT_OUT)
        rig.change = { _, _, value -> value / 2 }
        rig.hand(1_024)
        rig.change = { _, _, value -> value }
        rig.checker.step()
        assertEquals(ProofState.WAITING, rig.report.state)
        assertEquals(0, rig.report.comparedFrames)
        rig.play(70_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertTrue(rig.report.comparedFrames < 70_000)
        // what was found before one stays
        rig.change = { frame, channel, value -> if (frame == 130_000L && channel == 0) value + step else value }
        rig.play(20_000)
        rig.output.fillUp()
        rig.output.note(rig.handed, 0, rig.epoch, 0, ProofFlags.GAP)
        rig.play(20_000)
        assertEquals(ProofState.DIFFERENT, rig.report.state)
        assertEquals(1, rig.report.differentSamples)
    }

    private fun ProofRing.fillUp() { while (!takeBroken()) note(-1, 0, 0, 0, 0) }

    @Test fun aSeekOn16BitsLeavesOutTheWholeDitheredBlock() {
        for (marked in listOf(true, false)) {
            val rig = ProofRig(signal = music(16), from = ProofEncoding.S16, to = ProofEncoding.S16, info = { ProofSong(16) })
            rig.play(50_176)
            rig.seek({ frame, channel -> music(16)(frame + 5_000, channel) })
            rig.decode(9_600, ProofFlags.STARTS)
            // the fade takes 384 frames, but the block is dithered to its end
            val start = rig.handed
            if (marked) rig.reference.note(start, 1_024, rig.epoch, rig.song, ProofFlags.LEFT_OUT)
            rig.change = { frame, channel, value -> if (frame < start + 1_024) value + ((frame + channel) % 2).toInt() * 65_536 else value }
            rig.play(50_176)
            if (!marked) { rig.different(start, 1); continue }
            assertEquals(ProofState.SAME, rig.report.state)
            assertEquals(1_024, rig.report.leftOutFrames)
            assertEquals(99_328, rig.report.comparedFrames)
        }
    }

    @Test fun aCrossfadeIsLeftOutUntilTheGuardLetsGo() {
        val rig = ProofRig()
        rig.play(50_176)
        val start = rig.handed
        // the next song is decoded over what the last one had read ahead
        rig.decode(5_000)
        rig.song = 2
        rig.signal = noise(24)
        rig.decoded = start
        rig.change = { frame, _, value -> if (frame < start + 30_720) value / 2 else value }
        repeat(30) {
            rig.decode(1_024)
            rig.reference.note(rig.handed, 1_024, rig.epoch, rig.song, ProofFlags.LEFT_OUT)
            rig.hand(1_024)
            rig.checker.step()
        }
        assertEquals(30_720, rig.report.leftOutFrames)
        rig.play(50_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(50_000, rig.report.comparedFrames)
        assertEquals(30_720, rig.report.leftOutFrames)
        // one frame more that nobody marked is found
        val late = ProofRig()
        late.play(50_000)
        late.reference.note(late.handed, 1_024, late.epoch, late.song, ProofFlags.LEFT_OUT)
        val end = late.handed + 1_024
        late.change = { frame, _, value -> if (frame <= end) value xor step else value }
        late.play(5_000)
        assertEquals(2, late.report.differentSamples)
        assertEquals(end, late.report.first!!.frame)
    }

    @Test fun threeSecondsInTheQueueFit() {
        val queue = 16 * 32_768 / 4
        for (channels in listOf(2, 1)) {
            val rig = ProofRig(44_100, queue * 2 / channels, 8_192, ProofEncoding.S16, ProofEncoding.S24_IN_32, channels,
                signal = pattern(16), limit = ProofPlan.ANDROID_LIMIT, info = { ProofSong(16) })
            rig.decode(queue * 2 / channels)
            rig.play(300_000)
            rig.same()
        }
    }

    @Test fun fiveSecondsAt384KhzFitInOneBurst() {
        val rig = ProofRig(384_000, 5 * 384_000, 4_096, ProofEncoding.S32, ProofEncoding.S24_IN_32)
        rig.decode(5 * 384_000)
        rig.play(500_000)
        rig.same()
    }

    @Test fun aBufferThatIsTooLongIsRefusedBeforehand() {
        val desktop = ProofPlan.of(768_000, 2, 5 * 768_000L, ProofPlan.DESKTOP_LIMIT)!!
        assertTrue(desktop.windowFrames * 8L + desktop.referenceBytes <= ProofPlan.DESKTOP_LIMIT)
        assertTrue(desktop.windowFrames > 6 * 768_000)
        assertNull(ProofPlan.of(768_000, 2, 10 * 768_000L, ProofPlan.DESKTOP_LIMIT))
        val android = ProofPlan.of(768_000, 2, 16 * 32_768 / 8 + 61_440L, ProofPlan.ANDROID_LIMIT)!!
        assertTrue(android.windowFrames * 8L + android.referenceBytes <= ProofPlan.ANDROID_LIMIT)
        assertNull(ProofPlan.of(768_000, 2, 2 * 768_000L, ProofPlan.ANDROID_LIMIT))
    }

    @Test fun aChangedDelayLeavesOutWhatWasReadWithTheOldOne() {
        val rig = ProofRig()
        rig.play(50_000)
        // these come out 32 frames away from where they were recorded
        val song = rig.signal
        val from = rig.handed
        val ahead = rig.decoded - from
        rig.signal = { frame, channel -> song(frame + 32, channel) }
        rig.change = { frame, channel, _ -> song(frame + 32, channel) }
        rig.epoch++
        rig.play(60_000)
        assertEquals(ProofState.SAME, rig.report.state)
        assertEquals(ahead, rig.report.unseenFrames)
        assertEquals(110_000 - ahead, rig.report.comparedFrames)
    }

    @Test fun aRecordThatMakesNoSenseStartsOver() {
        val rig = ProofRig()
        rig.play(50_000)
        rig.reference.note(rig.decoded, -5, rig.epoch, rig.song, 0)
        rig.checker.step()
        assertEquals(ProofState.WAITING, rig.report.state)
        rig.play(70_000)
        assertEquals(ProofState.SAME, rig.report.state)
    }
}
