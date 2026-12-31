package com.aurora.music.lights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.abs

class LightsCurtainTest {
    private val prefs = LightsPrefs()
    private fun resting(place: Float = .4f, song: Int = 3) = LightsClock(song).apply { rest(place) }
    private fun sky(clock: LightsClock = resting(), prefs: LightsPrefs = this.prefs, width: Float = 824f, tall: Float = 380f, unit: Float = 2f) =
        LightsRays().also { LightsCurtain.sky(it, width, 308f, tall, unit, 14, prefs, clock, true) }
    private fun seek(place: Float = .4f, prefs: LightsPrefs = this.prefs, width: Float = 364f, tall: Float = 176f) =
        LightsRays().also { LightsCurtain.seek(it, LightsSong(3), 24f, width, 162f, tall, 30f, 3.6f, 1f, prefs, resting(place), true) }
    private fun LightsRays.all() = listOf(x, hem, topX, top, width, light, second).map { it.take(count) } + listOf(lineX.take(lineCount), lineY.take(lineCount))

    private fun sound(name: String, r: LightsRays) {
        r.all().flatten().forEach { assertTrue("$name has $it", it.isFinite()) }
        assertTrue(name, r.light.take(r.count).all { it in 0f..1f } && r.second.take(r.count).all { it in 0f..1f } && r.count <= LightsCurtain.MOST_RAYS)
        assertTrue(name, r.played in 0..maxOf(0, r.lineCount - 1))
    }

    @Test fun noSizeOrSettingBreaksAFrame() {
        val extremes = listOf(prefs, LightsPrefs(brightness = 1.5f, height = 1.5f, movement = 2f), LightsPrefs(brightness = .4f, height = .5f, movement = 0f),
            LightsPrefs(brightness = Float.NaN, height = Float.POSITIVE_INFINITY, movement = Float.NaN, shape = 99))
        for (p in extremes) for (shape in 0..2) for (size in listOf(0f, 1f, 2f, 140f, 5000f, -4f, Float.NaN, Float.POSITIVE_INFINITY)) for (place in listOf(0f, 1f, .5f, Float.NaN)) {
            val q = if (p.shape == 99) p else p.copy(shape = shape)
            val clock = LightsClock(3)
            repeat(3) { clock.step(if (it == 1) Float.NaN else 9f, true, place, q, Float.NaN) }
            val r = LightsRays()
            LightsCurtain.sky(r, size, size, size, 2f, 14, q, clock, true); sound("sky $size $q", r)
            LightsCurtain.reflect(LightsRays(), r, 400f, 2f, clock)
            LightsCurtain.seek(r, LightsSong(Int.MIN_VALUE), 0f, size, 10f, size, 8f, 3f, 2f, q, clock, false, place); sound("seek $size $q", r)
            for (landscape in 0..2) LightsLand().apply {
                shape(size, 100f, 200f, 2f, 5, landscape); stars(size, 0f, size, 2f, 5)
                (x.take(count) + mountains.take(count) + snow.take(count) + glintX.take(glints) + glintY.take(glints) + starX.take(stars) + starY.take(stars)).forEach { assertTrue(it.isFinite()) }
            }
        }
        assertEquals(0, sky(width = 0f).count)
        assertEquals(0, sky(unit = 0f).count)
    }

    @Test fun theSameMomentLooksTheSame() {
        assertEquals(sky().all(), sky().all())
        assertEquals(seek().all(), seek().all())
        assertNotEquals("another song folds elsewhere", sky(resting(song = 3)).second.toList(), sky(resting(song = 4)).second.toList())
    }

    @Test fun theMainColourLeadsOverManySongs() {
        val shares = (0 until 200).map { song -> sky(resting(song = song)).let { r -> r.second.take(r.count).average() } }
        assertTrue("${shares.average()}", shares.average() in .25..(.42))
        assertTrue("${shares.max()}", shares.max() < .65)
    }

    @Test fun moreWidthHasMoreRaysUpToACap() {
        val phone = sky().count
        assertTrue("$phone", phone in 400..800)
        assertTrue(sky(width = 2096f).count > phone)
        assertTrue(sky(width = 20_000f).count <= LightsCurtain.MOST_RAYS)
    }

    @Test fun everyShapeIsItsOwn() {
        val folds = sky(); val veil = sky(prefs = LightsPrefs(shape = LightsShape.VEIL)); val pillars = sky(prefs = LightsPrefs(shape = LightsShape.PILLARS))
        assertTrue("folds turn back", (1 until folds.lineCount).any { folds.lineX[it] < folds.lineX[it - 1] })
        for (r in listOf(veil, pillars)) assertTrue((1 until r.lineCount).all { r.lineX[it] > r.lineX[it - 1] })
        val gaps = pillars.x.take(pillars.count).sorted().zipWithNext { a, b -> b - a }.count { it > 8 }
        assertTrue("dark between the beams: $gaps", gaps >= 3)
    }

    @Test fun brightnessAndHeightDoWhatTheySay() {
        fun light(b: Float) = sky(prefs = LightsPrefs(brightness = b)).let { it.light.take(it.count).sum() }
        assertTrue(light(.4f) < light(1f) && light(1f) < light(1.5f))
        fun tall(h: Float) = sky(prefs = LightsPrefs(height = h)).let { r -> (0 until r.count).maxOf { r.hem[it] - r.top[it] } }
        assertEquals(1.5f, tall(1.5f) / tall(1f), .01f)
    }

    @Test fun whatHasPlayedIsBrightAndTheRestAQuarter() {
        fun light(r: LightsRays, from: Float, to: Float) = (0 until r.count - 2).filter { r.x[it] in from..to }.sumOf { r.light[it].toDouble() }
        val all = seek(1f); val none = seek(0f); val half = seek(.5f)
        val middle = half.lineX[half.played]
        assertEquals("far ahead", .25, light(none, 200f, 340f) / light(all, 200f, 340f), .01)
        assertEquals("behind is as if all had played", light(all, 40f, 100f), light(half, 40f, 100f), .5)
        assertEquals("ahead is as if none had", light(none, 330f, 380f), light(half, 330f, 380f), .1)
        assertTrue("a little spills ahead", light(half, middle + 4, middle + 24) > light(none, middle + 4, middle + 24) * 1.1)
    }

    @Test fun theLineIsSplitWhereTheSongIs() {
        val song = LightsSong(3)
        for (place in listOf(0f, .001f, .37f, .5f, .999f, 1f)) seek(place).let { r ->
            assertEquals(24 + 364 * song.x(place), r.lineX[r.played], .01f)
            assertEquals(162 + 30 * song.dip(place), r.lineY[r.played], .01f)
            assertEquals(24f, r.lineX[0], .01f); assertEquals(388f, r.lineX[r.lineCount - 1], .01f)
        }
        for (u in listOf(0f, .1f, .5f, .93f, 1f)) assertEquals(u, song.find(song.x(u)), .002f)
    }

    @Test fun aSongKeepsItsShapeAndCanHaveARealOne() {
        assertEquals(LightsSong(5).loudness(.3f), LightsSong(5).loudness(.3f), 0f)
        assertNotEquals(LightsSong(5).loudness(.3f), LightsSong(6).loudness(.3f), 0f)
        val real = LightsSong(5, FloatArray(100) { if (it < 50) .1f else 1f })
        assertTrue(real.loudness(.2f) < .2f && real.loudness(.8f) > .9f)
        assertTrue(LightsSong.seed("some id") in 0..996)
        assertEquals(LightsSong.seed("some id"), LightsSong.seed("some id"))
    }

    @Test fun thePhaseRunsOnWithoutAJump() {
        val clock = LightsClock()
        var last = clock.phase
        for (i in 0 until 900) {
            val playing = i !in 300..600
            val p = LightsPrefs(movement = if (i > 700) 2f else 1f)
            clock.step(if (i == 450) 60f else 1 / 30f, playing, i / 900f, p, .5f)
            assertTrue("frame $i", clock.phase - last in 0.0..0.31)
            last = clock.phase
        }
    }

    @Test fun itComesToRestWhenPausedAndNeverMovesWhenStill() {
        val clock = LightsClock()
        repeat(60) { clock.step(1 / 30f, true, .2f, prefs, .6f) }
        assertFalse(clock.still)
        var frames = 0
        while (!clock.still && frames < 400) { clock.step(1 / 30f, false, .2f, prefs); frames++ }
        assertTrue("$frames", frames in 30..200)
        val phase = clock.phase
        clock.step(1 / 30f, false, .2f, prefs)
        assertEquals(phase, clock.phase, 0.0)
        val fixed = LightsClock().apply { rest(.2f) }
        fixed.step(1 / 30f, true, .2f, LightsPrefs(movement = 0f), 1f)
        assertTrue(fixed.still); assertEquals(40.0, fixed.phase, 0.0)
    }

    @Test fun musicOnlyMovesItWhenItMay() {
        fun levels(p: LightsPrefs, level: Float) = LightsClock().also { c -> repeat(200) { c.step(1 / 30f, true, 0f, p, level) } }.levels.toList()
        assertNotEquals(levels(prefs, .1f), levels(prefs, 1f))
        assertEquals(levels(LightsPrefs(withMusic = false), .1f), levels(LightsPrefs(withMusic = false), 1f))
        val bands = LightsClock().also { c -> repeat(200) { c.step(1 / 30f, true, 0f, prefs, bands = floatArrayOf(1f, 0f, 0f, 0f, 0f, .5f)) } }.levels
        assertEquals(1f, bands[0], .01f); assertEquals(0f, bands[1], .01f); assertEquals(.5f, bands[5], .01f)
    }

    @Test fun anotherSongMovesTheFoldsSoftly() {
        val clock = resting(song = 3)
        clock.song(4)
        val out = LightsRays()
        var before = FloatArray(0)
        repeat(30) {
            LightsCurtain.seek(out, LightsSong(3), 24f, 364f, 162f, 176f, 30f, 3.6f, 1f, prefs, clock, true, 0f)
            val now = out.second.copyOf(400)
            if (before.isNotEmpty()) assertTrue(now.indices.all { abs(now[it] - before[it]) < .06f })
            before = now
            clock.step(1 / 60f, false, 0f, prefs)
        }
    }

    @Test fun songsSkippedInARowMoveTheFoldsSoftlyToo() {
        fun folds(clock: LightsClock) = List(200) { clock.second(it * 2.0) }
        for (wait in 0..20) {
            val clock = resting(song = 3)
            var before = folds(clock)
            for (song in listOf(4, 5, 6)) {
                clock.song(song)
                repeat(if (song == 6) 60 else wait) {
                    val now = folds(clock)
                    val jump = now.indices.maxOf { abs(now[it] - before[it]) }
                    assertTrue("$jump after $wait frames, song $song", jump < .06f)
                    before = now
                    clock.step(1 / 30f, false, 0f, prefs)
                }
            }
            assertEquals("the last one stays", folds(resting(0f, 6)), folds(clock))
        }
        val still = resting(song = 3).apply { song(4); step(.1f, false, 0f, prefs); song(5); rest() }
        assertEquals("a still picture has the last one at once", folds(resting(0f, 5)), folds(still))
    }

    @Test fun waterMirrorsTheLightsBelowTheShore() {
        val sky = sky(); val water = LightsRays()
        LightsCurtain.reflect(water, sky, 536f, 2f, resting())
        assertTrue(water.count in 1..sky.count)
        assertTrue((0 until water.count).all { water.hem[it] >= 536f && water.top[it] > water.hem[it] })
        assertTrue(water.light.take(water.count).max() <= .3f)
    }

    @Test fun landAndStarsStayInThePicture() {
        val land = LightsLand()
        land.shape(824f, 536f, 744f, 2f, 3, LightsLandscape.MOUNTAINS)
        assertEquals(0f, land.x[0], 0f); assertEquals(824f, land.x[land.count - 1], .01f)
        assertTrue(land.mountains.take(land.count).min() < 520f); assertEquals(0, land.glints)
        land.shape(824f, 536f, 744f, 2f, 3, LightsLandscape.SEA)
        assertTrue(land.snow.take(land.count).all { it == 536f } && land.glints > 0 && land.glintY.take(land.glints).all { it in 536f..744f })
        land.shape(824f, 536f, 744f, 2f, 3, LightsLandscape.NONE)
        assertEquals(0, land.count + land.glints)
        land.stars(824f, 0f, 350f, 2f, 3)
        assertTrue(land.stars in 5..30 && land.starX.take(land.stars).all { it in 0f..824f } && land.starY.take(land.stars).all { it in 0f..350f })
    }

    @Test fun framesReuseTheirArrays() {
        val clock = LightsClock(3); val song = LightsSong(3); val curtain = LightsRays(); val bar = LightsRays(); val water = LightsRays()
        fun frame() {
            clock.step(1 / 30f, true, .3f, prefs, .5f)
            LightsCurtain.sky(curtain, 824f, 308f, 380f, 2f, 14, prefs, clock, true)
            LightsCurtain.reflect(water, curtain, 536f, 2f, clock)
            LightsCurtain.seek(bar, song, 48f, 728f, 324f, 352f, 60f, 7f, 2f, prefs, clock, true)
        }
        repeat(3000) { frame() }
        val kept = curtain.x
        val memory = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val me = Thread.currentThread().id
        val before = memory.getThreadAllocatedBytes(me)
        val start = System.nanoTime()
        repeat(500) { frame() }
        val each = (System.nanoTime() - start) / 500 / 1000
        val bytes = (memory.getThreadAllocatedBytes(me) - before) / 500
        println("a frame of sky, water and seek bar on a phone: $each us, $bytes bytes")
        assertSame(kept, curtain.x)
        assertTrue("$bytes bytes a frame", bytes < 32)
        assertTrue("$each us a frame", each < 5000)
    }
}
