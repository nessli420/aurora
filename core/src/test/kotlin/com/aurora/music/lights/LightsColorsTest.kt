package com.aurora.music.lights

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class LightsColorsTest {
    private fun hex(c: Int) = "%06x".format(c and 0xFFFFFF)
    private fun argb(hex: String) = (0xFF000000 or hex.toLong(16)).toInt()

    // what the mockup paints in a browser, one step of rounding apart at most
    private fun same(name: String, expected: String, actual: Int) {
        val e = argb(expected)
        assertTrue("$name should be $expected, is ${hex(actual)}", listOf(16, 8, 0).all { abs((e shr it and 255) - (actual shr it and 255)) <= 1 })
    }

    private fun ramp(name: String, expected: String, ray: IntArray) = expected.split(" ").forEach { val (i, c) = it.split(":"); same("$name $i", c, ray[i.toInt()]) }

    @Test fun theDefaultNightIsTheMockups() = LightsColors.palette(LightsPalette.AURORA, true).run {
        ramp("main", "0:ffcfeb 4:ffaacd 10:ff6aa2 22:ff629f 43:ff589b 76:f74795 128:cb3b9c 158:b3339f 191:98389f 230:79399f 255:65389f", main)
        ramp("second", "0:ffcdf1 4:ffa7d4 10:ff84b1 22:6cf2b2 43:5ce9ae 76:3edca7 128:00a3c0 158:6f7db9 191:9249b1 230:7640a3 255:643b9a", second)
        for ((n, e, a) in listOf(Triple("sky", "0d0919", skyTop), Triple("sky middle", "1a0c1f", skyMiddle), Triple("horizon", "411733", horizon), Triple("ground", "160d17", ground),
            Triple("raised", "221623", containerLow), Triple("pressed", "342333", pressed), Triple("line", "3b2a3a", line), Triple("far", "402943", mountainTop), Triple("foot", "261426", mountainFoot),
            Triple("snow", "371f34", snow), Triple("ink", "f9eff3", ink), Triple("soft", "c5b1ba", inkSoft), Triple("knob", "fff7fb", knob), Triple("ring", "1e101f", knobRing),
            Triple("played", "ffd9ea", hemPlayed), Triple("rest", "f9eff3", hemRest), Triple("glow", "fb5c99", glow), Triple("veil", "00111b", veil), Triple("star", "e0f2f6", star))) same(n, e, a)
        assertEquals("ff2e7e 1c0714 ff4d8d", "${hex(accent)} ${hex(onAccent)} ${hex(accentText)}")
    }

    @Test fun theDefaultMorningIsTheMockups() = LightsColors.palette(LightsPalette.AURORA, false).run {
        ramp("main", "0:e1286e 4:e33073 10:e73b79 22:ed4e86 43:f26497 76:f47bab 128:f498c7 158:efa0d0 191:eaaadb 230:e3b5e7 255:dfbbef", main)
        ramp("second", "0:dc3174 4:da4681 10:d65e96 22:9a9492 43:3db78d 76:5ec7a4 128:8bd1cd 158:a2cee7 191:b8cbf7 230:cfc9f2 255:ddc7ef", second)
        for ((n, e, a) in listOf(Triple("sky", "b9c8ee", skyTop), Triple("sky middle", "ecd2f0", skyMiddle), Triple("sky bottom", "ffe0eb", skyBottom), Triple("horizon", "ffe6e6", horizon),
            Triple("ground", "fbf2f5", ground), Triple("raised", "fffcfd", containerLow), Triple("pressed", "f4e0e7", pressed), Triple("line", "e7d3da", line), Triple("far", "d6c2e3", mountainTop),
            Triple("foot", "f3e0ee", mountainFoot), Triple("snow", "fff7f7", snow), Triple("ink", "2e1624", ink), Triple("knob", "3d1c30", knob), Triple("ring", "f5e4eb", knobRing),
            Triple("played", "c82462", hemPlayed), Triple("rest", "7e5e70", hemRest), Triple("glow", "f275a0", glow), Triple("veil", "b3d7ee", veil))) same(n, e, a)
        assertEquals("c7245c ffffff c7245c", "${hex(accent)} ${hex(onAccent)} ${hex(accentText)}")
    }

    @Test fun aRayFadesInAtTheHemAndOutAtTheTop() {
        val ray = LightsColors.palette(LightsPalette.AURORA, true).main
        assertEquals(LightsScheme.RAY_STEPS, ray.size)
        assertEquals(0, ray.first() ushr 24)
        assertEquals(0, ray.last() ushr 24)
        assertEquals(5, ray.indices.maxByOrNull { ray[it] ushr 24 })
    }

    private fun readable(name: String, s: LightsScheme) {
        fun check(role: String, c: Int, grounds: List<Int>, least: Double = 4.5) = grounds.forEach { assertTrue("$name: $role ${hex(c)} on ${hex(it)} is ${contrast(c, it)}", contrast(c, it) >= least) }
        val rooms = listOf(s.ground, s.snow, s.containerLow, s.container, s.containerHigh)
        val sky = s.sky.toList() + s.veil
        check("ink", s.ink, rooms + sky + s.pressed + s.mountainTop)
        check("soft ink", s.inkSoft, rooms + sky + s.pressed + s.mountainTop)
        check("accent text", s.accentText, rooms + s.horizon)
        check("accent on the sky", s.accentOnSky, rooms + sky)
        check("on the accent", s.onAccent, listOf(s.accent))
        check("on the accent container", s.onAccentContainer, listOf(s.accentContainer))
        check("accent", s.accent, listOf(s.ground), 3.0)
        check("outline", s.outline, rooms, 3.0)
    }

    private val modes = listOf(true to false, false to false, true to true)

    @Test fun everyPaletteCanBeRead() = modes.forEach { (dark, amoled) -> LightsPalette.ALL.forEach { readable("palette $it $dark $amoled", LightsColors.palette(it, dark, amoled)) } }

    @Test fun everyCoverAndEveryOwnColourCanBeRead() {
        val random = Random(7)
        val odd = listOf(intArrayOf(-1), intArrayOf(255 shl 24), intArrayOf(argb("808080")), intArrayOf(argb("ffff00")), intArrayOf(argb("0000ff"), argb("ffff00")))
        val covers = odd + List(400) { IntArray(random.nextInt(1, 9)) { random.nextInt() } }
        for ((dark, amoled) in modes) covers.forEach { c ->
            readable("cover ${c.map(::hex)} $dark $amoled", LightsColors.cover(c, null, dark, amoled))
            readable("own ${hex(c[0])} ${hex(c.last())} $dark $amoled", LightsColors.own(c[0], c.last(), dark, amoled))
        }
    }

    // the rays may be golden for who picks gold, the sky and the glow in the air never are
    @Test fun noSkyAndNoGlowIsYellow() {
        val warm = listOf("ffd000", "ffff00", "f5c542", "c8a200", "ffe000", "fc8c36").map(::argb)
        val all = modes.flatMap { (dark, amoled) ->
            LightsPalette.ALL.map { "palette $it $dark $amoled" to LightsColors.palette(it, dark, amoled) } +
                warm.map { "own ${hex(it)} $dark $amoled" to LightsColors.own(it, it, dark, amoled) } +
                warm.map { "cover ${hex(it)} $dark $amoled" to LightsColors.cover(intArrayOf(it), null, dark, amoled) }
        }
        val yellow = all.flatMap { (name, s) -> (s.sky.toList() + s.glow).filter { c -> Tone.of(c).let { it.c >= .02 && hueGap(it.h, 95.0) <= 35 } }.map { "$name ${hex(it)}" } }
        assertEquals(emptyList<String>(), yellow)
    }

    @Test fun blackGroundKeepsTheLights() = LightsPalette.ALL.forEach {
        val black = LightsColors.palette(it, dark = true, amoled = true)
        assertEquals("000000", hex(black.ground))
        assertArrayEquals(LightsColors.palette(it, true).main, black.main)
        assertEquals("only at night", LightsColors.palette(it, false), LightsColors.palette(it, dark = false, amoled = true))
    }

    @Test fun oneToneOfACoverIsEnoughAndNoneTakesThePalette() {
        val prefs = LightsPrefs(colorSource = LightsColorSource.COVER, palette = LightsPalette.ICE)
        assertEquals(LightsColors.palette(LightsPalette.ICE, true), LightsColors.scheme(prefs, true))
        val one = LightsColors.scheme(prefs, true, cover = intArrayOf(argb("d5442e")))
        assertNotEquals(LightsColors.palette(LightsPalette.ICE, true), one)
        assertTrue(hueGap(Tone.of(one.accent).h, Tone.of(argb("d5442e")).h) < 8)
        assertNotEquals("two kinds of rays", one.main.toList(), one.second.toList())
    }

    @Test fun aCoversHuesFollowTheMockup() {
        // bodies, crowns and chromas worked out with huesOf from curtain.js
        val vivid = LightsColors.huesOf(listOf("f2e9da", "1a72b2", "232229", "fc8c36").map(::argb).toIntArray())
        assertEquals(Tone.of(argb("fc8c36")).h, vivid.body, .01)
        assertEquals(Tone.of(argb("1a72b2")).h, vivid.crown, .01)
        val grey = LightsColors.huesOf(intArrayOf(argb("808080")))
        assertEquals(162.64, grey.body, .01)
        assertEquals(.1, grey.c, .0001)
        val byWeight = LightsColors.huesOf(intArrayOf(argb("1a72b2"), argb("1a9950")), floatArrayOf(.01f, .9f))
        assertEquals(LightsColors.huesOf(intArrayOf(argb("1a9950"), argb("1a72b2"))).body, byWeight.body, .0)
    }

    @Test fun anOwnColourIsTheButton() = assertEquals("ff2e7e", hex(LightsColors.own(argb("ff2e7e"), argb("3ddca7"), true).accent))

    @Test fun aFadeEndsAtTheOtherScheme() {
        val a = LightsColors.palette(0, true); val b = LightsColors.palette(1, true)
        assertEquals(a, a.toward(b, 0f)); assertEquals(b, a.toward(b, 1f)); assertEquals(a, a.toward(b, Float.NaN))
        assertNotEquals(a, a.toward(b, .5f)); assertNotEquals(b, a.toward(b, .5f))
    }

    @Test fun coverTonesComeByShareAndKeepARareBrightOne() {
        val blue = argb("2040a0"); val white = argb("f0f0f0"); val red = argb("e03020")
        val tones = coverTones(IntArray(10_000) { if (it < 6000) blue else if (it < 9900) white else red })
        assertEquals(listOf("2040a0", "f0f0f0", "e03020"), tones.map(::hex))
        assertEquals(0, coverTones(IntArray(0)).size)
        assertEquals("what can't be seen has no colour", 0, coverTones(IntArray(50) { 0x00FF0000 }).size)
        val noise = Random(3).let { r -> IntArray(25_600) { r.nextInt() or (255 shl 24) } }
        assertTrue(coverTones(noise).size in 1..8)
        assertArrayEquals(coverTones(noise), coverTones(noise))
    }
}
