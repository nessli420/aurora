package com.aurora.music.mix

import com.aurora.music.model.Song
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max
import kotlin.random.Random

class MixTimelineTest {
    private val random = Random(7)
    private fun song(seconds: Int) = Song("song", "Song", "", "", "", seconds)

    private fun clip(startSec: Float, seconds: Int = 20, solo: Boolean = false, muted: Boolean = false) = MixClip(song = song(seconds),
        startSec = startSec, fadeInSec = random.nextInt(0, 6).toFloat(), fadeOutSec = random.nextInt(0, 6).toFloat(),
        curve = FadeCurve.entries.random(random), gainDb = -random.nextInt(0, 12).toFloat(), speed = 0.8f + random.nextFloat() * 0.5f,
        solo = solo, muted = muted)

    /** The definition: every clip of the project, however far away. */
    private fun plain(project: MixProject, positionSec: Float): List<Float> {
        val solo = project.clips.any { it.solo }
        val raw = project.clips.map { if (solo && !it.solo) 0f else MixMath.envelope(it, positionSec) }
        val divisor = if (project.protectPeaks) max(1f, raw.sum()) else 1f
        return raw.map { it / divisor * MixMath.amplitude(project.masterDb) }
    }

    @Test fun levelsAreThoseOfTheWholeProject() {
        val clips = List(60) { clip(startSec = random.nextInt(0, 600).toFloat(), seconds = random.nextInt(2, 90), muted = it % 9 == 0) }
        val projects = listOf(MixProject(clips = clips), MixProject(clips = clips, protectPeaks = false, masterDb = -7f),
            MixProject(clips = clips.mapIndexed { i, c -> c.copy(solo = i % 11 == 0) }))
        for (project in projects) {
            val timeline = MixTimeline(project)
            assertEquals(project.durationSec, timeline.durationSec, 0f)
            for (step in -10..7_000) {
                val position = step / 10f
                val levels = timeline.levels(position)
                plain(project, position).forEachIndexed { i, level ->
                    assertEquals("clip $i at $position", level, levels[project.clips[i].id] ?: 0f, 0.000001f)
                }
            }
        }
    }

    @Test fun aClipThatIsLeftOutTakesNothingFromTheOthers() {
        val (a, b) = List(2) { MixClip(song = song(100), fadeOutSec = 0f) }
        val timeline = MixTimeline(MixProject(clips = listOf(a, b), masterDb = 0f))
        assertEquals(mapOf(a.id to 0.5f, b.id to 0.5f), timeline.levels(50f))
        assertEquals(mapOf(a.id to 1f), timeline.levels(50f, without = setOf(b.id)))
    }

    @Test fun aWindowHoldsTheClipsThatPlayInItInTheirOrder() {
        val clips = List(200) { clip(startSec = random.nextInt(0, 2_000) / 2f, seconds = random.nextInt(1, 300)) }
        val timeline = MixTimeline(MixProject(clips = clips))
        for (step in 0..1_300) {
            val from = step.toFloat()
            val expected = clips.filter { it.endSec > from && it.startSec <= from + 15f }.sortedBy { it.startSec }
            assertEquals(expected, timeline.between(from, from + 15f))
        }
        assertTrue(MixTimeline(MixProject()).between(0f, 100f).isEmpty())
    }

    @Test fun aLevelIsStillOnlyAwayFromFadesAndEdges() {
        val timeline = MixTimeline(MixProject(clips = listOf(
            MixClip(song = song(100), fadeInSec = 0f, fadeOutSec = 10f),
            MixClip(song = song(100), startSec = 90f, fadeInSec = 10f, fadeOutSec = 0f))))
        for (still in listOf(1f, 50f, 89f, 101f, 189f)) assertFalse("$still", timeline.changing(still, 0.5f))
        for (moving in listOf(0f, 0.4f, 89.6f, 90f, 95f, 100f, 100.4f, 189.6f, 190.4f)) assertTrue("$moving", timeline.changing(moving, 0.5f))
        // nothing of a window may be missed between two looks at the position
        var position = 0f
        while (position < 190f) {
            if (!timeline.changing(position, 0.5f)) {
                val before = timeline.levels(position)
                assertEquals("at $position", before, timeline.levels(position + 0.4f))
            }
            position += 0.1f
        }
    }

    @Test fun theNextClipIsTheFirstThatCanPlay() {
        val (a, b, c) = listOf(0f, 90f, 180f).map { MixClip(song = song(100), startSec = it) }
        val timeline = MixTimeline(MixProject(clips = listOf(c, a, b)))
        assertEquals(b, timeline.next(10f, emptySet(), loop = false))
        assertEquals(c, timeline.next(10f, setOf(b.id), loop = false))
        assertNull(timeline.next(10f, setOf(b.id, c.id), loop = false))
        assertEquals(a, timeline.next(10f, setOf(b.id, c.id), loop = true))
        assertNull(timeline.next(10f, setOf(a.id, b.id, c.id), loop = true))
    }
}
