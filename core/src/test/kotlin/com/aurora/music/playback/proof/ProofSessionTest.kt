package com.aurora.music.playback.proof

import com.aurora.music.playback.loudness.LoudnessWatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProofSessionTest {
    private class Stream(override val queuedFrames: Long = 9_600) : ProofSource {
        val rig = ProofRig()
        var opened = 0
        var stopped = 0
        override val point = ProofPoint.WASAPI
        override val rate = 48_000
        override val channels = 2
        override fun song(number: Int) = ProofSong(24)
        override fun open(plan: ProofPlan): ProofTaps {
            opened++
            return ProofTaps(rig.reference, rig.output) { stopped++ }
        }
        fun play(frames: Int) { rig.decode(frames); rig.hand(frames) }
    }

    private fun TestScope.session(watch: LoudnessWatch, target: MutableStateFlow<ProofTarget>): ProofSession {
        val session = ProofSession(watch, target, ProofPlan.DESKTOP_LIMIT, StandardTestDispatcher(testScheduler))
        backgroundScope.launch { session.run() }
        runCurrent()
        return session
    }

    private fun TestScope.play(stream: Stream, rounds: Int = 50) = repeat(rounds) { stream.play(1_920); advanceTimeBy(40) }

    @Test fun itRunsOnlyWhileSomebodyLooks() = runTest {
        val watch = LoudnessWatch()
        val stream = Stream()
        val session = session(watch, MutableStateFlow(stream))
        advanceTimeBy(5_000)
        assertNull(session.report.value)
        assertEquals(0, stream.opened)
        val look = backgroundScope.launch { watch.look() }
        runCurrent()
        assertEquals(ProofState.WAITING, session.report.value?.state)
        play(stream)
        assertEquals(ProofState.SAME, session.report.value?.state)
        look.cancel()
        advanceTimeBy(LoudnessWatch.LINGER_MS + 100)
        assertNull(session.report.value)
        assertEquals(1, stream.opened)
        assertEquals(1, stream.stopped)
    }

    @Test fun itSaysWhyThereIsNothingToCompare() = runTest {
        val watch = LoudnessWatch()
        val target = MutableStateFlow<ProofTarget>(NoProof(ProofReason.SHARED))
        val session = session(watch, target)
        backgroundScope.launch { watch.look() }
        runCurrent()
        assertEquals(ProofReport(ProofState.UNAVAILABLE, ProofReason.SHARED), session.report.value)
        val long = Stream(queuedFrames = 20_000_000)
        target.value = long
        runCurrent()
        assertEquals(ProofState.UNAVAILABLE, session.report.value?.state)
        assertEquals(ProofReason.BUFFER_TOO_LONG, session.report.value?.reason)
        assertEquals(0, long.opened)
    }

    @Test fun aDifferenceGoesToTheNextStreamOnlyWithItsSong() = runTest {
        val watch = LoudnessWatch()
        val first = Stream()
        val target = MutableStateFlow<ProofTarget>(first)
        val session = session(watch, target)
        backgroundScope.launch { watch.look() }
        first.rig.change = { frame, _, value -> if (frame == 100L) value xor 256 else value }
        play(first)
        assertEquals(2L, session.report.value?.differentSamples)
        val second = Stream()
        target.value = second
        play(second)
        assertEquals(1, first.stopped)
        assertEquals(ProofState.DIFFERENT, session.report.value?.state)
        watch.startOver()
        play(second)
        assertEquals(ProofState.SAME, session.report.value?.state)
        val third = Stream().apply { rig.song = 2 }
        target.value = third
        play(third, 20)
        assertEquals(ProofState.WAITING, session.report.value?.state)
        play(third, 20)
        assertEquals(ProofState.SAME, session.report.value?.state)
    }

    @Test fun whatAClosedStreamLeftIsStillCompared() = runTest {
        val watch = LoudnessWatch()
        val stream = Stream()
        val session = session(watch, MutableStateFlow(stream))
        backgroundScope.launch { watch.look() }
        runCurrent()
        repeat(30) { stream.play(1_920) }
        stream.rig.output.close()
        advanceTimeBy(1_000)
        assertEquals(57_600L, session.report.value?.comparedFrames)
        assertEquals(ProofState.SAME, session.report.value?.state)
        assertEquals(1, stream.stopped)
    }
}
