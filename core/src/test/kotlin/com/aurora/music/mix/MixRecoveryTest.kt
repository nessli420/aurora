package com.aurora.music.mix

import com.aurora.music.model.Song
import org.junit.Assert.*
import org.junit.Test

class MixRecoveryTest {
    private fun clip(startSec: Float, seconds: Int = 100) = MixClip(song = Song("s$startSec", "At $startSec", "", "", "", seconds), startSec = startSec)
    private val a = clip(0f)
    private val b = clip(90f)
    private val c = clip(180f)
    private val timeline = MixTimeline(MixProject(clips = listOf(a, b, c)))
    private val recovery = MixRecovery()

    @Test fun aClipThatFailsAheadOfItsTurnLeavesTheOthersPlaying() {
        recovery.fail(b.id)
        assertEquals(setOf(b.id), recovery.failed)
        recovery.heard(a.id, 90_000)
        // still to come, then under the end of the clip before it
        for (position in listOf(80f, 95f, 99.9f)) assertNull(recovery.step(timeline, position, loop = false))
        assertEquals(MixRecovery.Step.Skip(b, c), recovery.step(timeline, 100f, loop = false))
        // the next one is already in the overlap
        assertNull(recovery.step(timeline, 185f, loop = false))
    }

    @Test fun silenceThatWasPlannedIsKept() {
        val late = clip(150f)
        val gap = MixTimeline(MixProject(clips = listOf(a, late)))
        recovery.fail(late.id)
        assertNull(recovery.step(gap, 120f, loop = false))
        assertEquals(MixRecovery.Step.Stop(late), recovery.step(gap, 150f, loop = false))
    }

    @Test fun aClipThatBreaksPartWayIsTriedOnceMore() {
        repeat(300) { recovery.heard(b.id, 21) }
        recovery.fail(b.id)
        assertNull(recovery.step(timeline, 130f, loop = false))
        assertTrue("open it again", recovery.failed.isEmpty())
        recovery.fail(b.id)
        assertEquals(MixRecovery.Step.Skip(b, c), recovery.step(timeline, 130f, loop = false))
    }

    @Test fun theMixStopsAtItsEndOrWhenNothingWillPlay() {
        recovery.fail(c.id)
        assertEquals(MixRecovery.Step.Stop(c), recovery.step(timeline, 200f, loop = false))
        recovery.reset()
        recovery.fail(c.id)
        assertEquals(MixRecovery.Step.Skip(c, a), recovery.step(timeline, 200f, loop = true))
        listOf(a, b).forEach { recovery.fail(it.id) }
        assertEquals(MixRecovery.Step.Stop(a), recovery.step(timeline, 0f, loop = true))
    }

    // offline, a mix of thousands of streams must not run through all of them
    @Test fun aRowOfFailuresEndsTheMix() {
        val clips = List(1_000) { clip(it * 100f) }
        val long = MixTimeline(MixProject(clips = clips))
        var position = 0f
        var skips = 0
        while (true) {
            recovery.fail(long.between(position, position).single().id)
            val step = checkNotNull(recovery.step(long, position, loop = false))
            if (step !is MixRecovery.Step.Skip) break
            skips++
            position = step.next.startSec
        }
        assertEquals(5, skips)
        // pressing play is a fresh start
        recovery.reset()
        assertTrue(recovery.failed.isEmpty())
        recovery.fail(clips[5].id)
        assertEquals(MixRecovery.Step.Skip(clips[5], clips[6]), recovery.step(long, position, loop = false))
    }

    @Test fun inALoopAClipIsTriedAgainEachTimeRound() {
        recovery.fail(b.id)
        recovery.forgetOutside(timeline.between(80f, 95f))
        assertEquals(setOf(b.id), recovery.failed)
        recovery.forgetOutside(timeline.between(200f, 215f))
        assertTrue(recovery.failed.isEmpty())
    }

    @Test fun aChangedClipGetsAnotherChance() {
        recovery.fail(b.id); recovery.fail(c.id)
        recovery.retry(b.id)
        assertEquals(setOf(c.id), recovery.failed)
    }
}
