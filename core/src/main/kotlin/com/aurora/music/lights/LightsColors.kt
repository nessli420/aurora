package com.aurora.music.lights

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object LightsColors {
    // cover: the cover's colours by share, one is enough; without any the palette stands in
    fun scheme(prefs: LightsPrefs, dark: Boolean, amoled: Boolean = false, cover: IntArray = NO_TONES, weights: FloatArray? = null): LightsScheme = when {
        prefs.colorSource == LightsColorSource.OWN -> own(prefs.ownMain, prefs.ownSecond, dark, amoled)
        prefs.colorSource == LightsColorSource.COVER && cover.isNotEmpty() -> cover(cover, weights, dark, amoled)
        else -> palette(prefs.palette, dark, amoled)
    }

    fun palette(id: Int, dark: Boolean, amoled: Boolean = false): LightsScheme = (PALETTES[id] ?: PALETTES.getValue(LightsPalette.AURORA)).let { p ->
        val air = air(if (dark) p.night else p.day, p.veil, dark, p.calm)
        // the look the others are made from was approved as a browser shows it
        val cut = id == LightsPalette.AURORA || id !in PALETTES
        build(dark, amoled, air, rays(p, dark), if (cut) null else accents(p.accent, 1.0, dark), cut)
    }

    fun own(main: Int, second: Int, dark: Boolean, amoled: Boolean = false): LightsScheme {
        val a = Tone.of(main); val b = Tone.of(second)
        // grey has no hue of its own, it only takes the colour out
        val h = if (a.c < .02) ROSE_HUE else a.h
        val p = Palette(h, min(a.c, .24), if (b.c < .02) h else b.h, min(b.c, .17), night = awayFromYellow(h))
        val c = (a.c / .18).coerceIn(.1, 1.0)
        // a button has the very colour that was picked, as long as it can be read
        return build(dark, amoled, air(p.night, null, dark, (a.c / .1).coerceIn(.35, 1.0)), rays(p, dark), accents(h, c, dark).with(a.copy(h = if (dark) h else inkHue(h))))
    }

    fun cover(tones: IntArray, weights: FloatArray? = null, dark: Boolean, amoled: Boolean = false): LightsScheme {
        val hues = huesOf(tones, weights)
        val lean = Lean.of(hues, dark)
        val c = hues.c
        val h = if (dark) hues.body else hues.ink
        val accent = if (dark) Accent(Tone(.87, min(.12, c), h), Tone(.86, min(.12, c), h), Tone(.95, .06, h), Tone(.74, c, h))
            else Accent(Tone(.49, min(.15, c), h), Tone(.46, min(.135, c), h), Tone(.52, .12, h), Tone(.72, c, hues.body))
        return build(dark, amoled, coverAir(dark).leaning(lean), coverRays(hues, dark), accent)
    }

    internal class Hues(val body: Double, val crown: Double, val fringe: Double, val c: Double) {
        val ink: Double get() = inkHue(body)
    }

    // body, crown and fringe hue of a cover; quiet covers lean to the green of a real aurora
    internal fun huesOf(tones: IntArray, weights: FloatArray? = null): Hues {
        val order = tones.indices.sortedByDescending { weights?.getOrNull(it)?.takeIf(Float::isFinite) ?: 0f }
        val ranked = order.map { Tone.of(tones[it]) }.withIndex().filter { it.value.c > .02 }.sortedByDescending { it.value.c / (1 + it.index * .15) }.map { it.value }
        val a = ranked.firstOrNull() ?: Tone(.5, .02, 170.0)
        val b = ranked.firstOrNull { hueGap(a.h, it.h) > 48 }
        var body = turn(a.h + arc(a.h, 162.0) * ((.09 - a.c) / .05).coerceIn(0.0, 1.0) * .92)
        if (body > 82 && body < 142) body = if (body < 105) 80.0 else 150.0
        val c = (a.c * .8 + .055).coerceIn(.1, .17)
        if (b == null) return Hues(body, body + if (body < 100 || body > 330) -52 else 60, body + 24, c)
        if (a.c >= .09) return Hues(body, b.h, b.h, c)
        val aIsCool = hueGap(a.h, 240.0) < hueGap(b.h, 240.0)
        return Hues(body, if (aIsCool) a.h else b.h, if (aIsCool) b.h else a.h, c)
    }

    // a dark yellow turns olive, so by day it becomes copper
    private fun inkHue(h: Double) = if (h > 58 && h < 100) 62.0 else h

    // yellow lights stand in a violet sky and glow, never in a brown one; the way there and back has no jump
    private fun awayFromYellow(h: Double): Double = when {
        h <= 33 || h >= 143 -> h
        h < 70 -> turn(mix(33.0, -25.0, (h - 33) / 37))
        h < 105 -> 335.0
        else -> turn(mix(-25.0, -217.0, (h - 105) / 38))
    }

    // the main hue with its chroma, the second one, and the hues the air and the accent are made from; calm: how colourful the air is
    private class Palette(val main: Double, val mainC: Double, val second: Double, val secondC: Double, val night: Double, val day: Double = night, val accent: Double = main,
        val veil: Double? = null, val calm: Double = 1.0, val sweep: Double = arc(main, 300.0).coerceIn(-110.0, 110.0))

    private val PALETTES = mapOf(
        LightsPalette.AURORA to Palette(358.0, .22, 160.0, .15, 358.0, veil = 230.0),
        LightsPalette.BOREALIS to Palette(156.0, .19, 352.0, .18, 172.0, day = 212.0, accent = 352.0, calm = .8),
        LightsPalette.VIOLET to Palette(304.0, .22, 238.0, .14, 312.0, sweep = -46.0),
        LightsPalette.EMBER to Palette(30.0, .21, 62.0, .17, 12.0, sweep = -72.0),
        LightsPalette.ICE to Palette(232.0, .15, 316.0, .13, 246.0, calm = .85),
        LightsPalette.GOLD to Palette(76.0, .17, 12.0, .16, 330.0, day = 340.0, sweep = -66.0),
    )

    private class Stop(val at: Double, val l: Double, val c: Double, val h: Double)

    private fun rays(p: Palette, dark: Boolean): Array<IntArray> {
        val h = if (dark) p.main else inkHue(p.main)
        val g = if (dark) p.second else inkHue(p.second)
        val c = p.mainC / .22
        val d = p.secondC / .15
        val turn = p.sweep / -58
        val lift = brightest(h) - brightest(358.0)
        val rise = brightest(g) - brightest(160.0)
        val far = arc(g, h - 43 * turn)
        val main = if (dark) listOf(Stop(0.0, .93, .09 * c, h - 3), Stop(.04, .75 + lift * .8, .21 * c, h + 5), Stop(.3, .67 + lift, .22 * c, h),
            Stop(.62, .55 + lift * .5, .2 * c, h - 23 * turn), Stop(1.0, .45, .16 * c, h - 58 * turn))
        else listOf(Stop(0.0, .6 + lift * .4, .22 * c, h + 7), Stop(.12, .68 + lift * .4, .19 * c, h + 4), Stop(.45, .78, .13 * c, h - 8 * turn), Stop(1.0, .84, .08 * c, h - 43 * turn))
        val second = if (dark) listOf(Stop(0.0, .93, .1 * c, h - 8), Stop(.035, .76 + lift * .8, .19 * c, h), Stop(.085, .87 + rise, .15 * d, g), Stop(.3, .8 + rise, .15 * d, g + far * 6 / 155),
            Stop(.5, .66 + rise * .5, .12 * d, g + far * 55 / 155), Stop(.75, .54, .17 * c, h - 43 * turn), Stop(1.0, .45, .15 * c, h - 58 * turn))
        else listOf(Stop(0.0, .6 + lift * .4, .21 * c, h + 5), Stop(.05, .66 + lift * .4, .15 * c, h - 8), Stop(.12, .68 + rise * .4, .13 * d, g + far * 5 / 155), Stop(.4, .8 + rise * .3, .1 * d, g + far * 12 / 155),
            Stop(.7, .84, .07 * d, g + far * 100 / 155), Stop(1.0, .86, .06 * c, h - 48 * turn))
        val cut = p === PALETTES[LightsPalette.AURORA]
        return arrayOf(ray { sample(main, it, cut) }, ray { sample(second, it, cut) })
    }

    // the lightness at which a hue shines the most
    private fun brightest(h: Double): Double {
        val x = turn(h)
        val i = SHINE.indexOfLast { it.first <= x }
        val (from, a) = SHINE[i]
        val (to, b) = SHINE[i + 1]
        return mix(a, b, (x - from) / (to - from))
    }

    private val SHINE = listOf(0.0 to .67, 30.0 to .7, 75.0 to .8, 110.0 to .83, 150.0 to .8, 200.0 to .78, 250.0 to .71, 290.0 to .64, 330.0 to .65, 358.0 to .67, 361.0 to .67)

    private fun coverRays(hues: Hues, dark: Boolean): Array<IntArray> = arrayOf(hues.body to hues.crown, hues.crown to hues.body).map { (body, crown) ->
        ray { t ->
            val at = body + arc(body, crown) * ease(.12, .8, t)
            val h = at + arc(at, hues.fringe) * (1 - ease(.012, .06, t)) * if (dark) .8 else .18
            (if (dark) Tone(mix(.84, .62, ease(0.0, .8, t)), hues.c * 1.05, h) else Tone(mix(.64, .8, ease(0.0, .5, t)), hues.c * 1.15, h)).argb()
        }
    }.toTypedArray()

    private fun ray(color: (Double) -> Int) = IntArray(LightsScheme.RAY_STEPS) { i ->
        val t = i / (LightsScheme.RAY_STEPS - 1.0)
        val a = ease(0.0, .018, t) * (.42 * exp(-t * 14) + .58 * exp(-t * 2.3)) * (1 - ease(.55, 1.0, t))
        color(t).faded(a)
    }

    private fun sample(stops: List<Stop>, t: Double, cut: Boolean): Int {
        var k = 0
        while (k < stops.size - 2 && t > stops[k + 1].at) k++
        val a = stops[k]; val b = stops[k + 1]
        val from = Tone(a.l, a.c, a.h); val to = Tone(b.l, b.c, b.h)
        val e = ((t - a.at) / (b.at - a.at)).coerceIn(0.0, 1.0)
        return oklab(mix(a.l, b.l, e), mix(from.a, to.a, e), mix(from.b, to.b, e), cut)
    }

    private fun Int.faded(a: Double) = (this and 0xFFFFFF) or ((a.coerceIn(0.0, 1.0) * 255 + .5).toInt() shl 24)

    // text: the accent as text, hem: the played line, glow: the light in the air
    private class Accent(val fill: Tone, val text: Tone, val hem: Tone, val glow: Tone) {
        fun with(fill: Tone) = Accent(fill, text, hem, glow)
    }

    private const val ROSE_HUE = 358.0

    private fun accents(hue: Double, c: Double, dark: Boolean): Accent {
        val h = if (dark) hue else inkHue(hue)
        val l = brightest(h)
        return if (dark) Accent(Tone(l + .02, .2 * c, h), Tone(l + .06, .17 * c, h), Tone(.93, .055 * c, h - 3), Tone(l + .03, .2 * c, h + 2))
        else Accent(Tone(.55, .19 * c, h), Tone(.55, .19 * c, h), Tone(.55, .2 * c, h + 7), Tone(.72, .16 * c, h + 2))
    }

    private class Air(val sky: List<Tone>, val veil: Tone, val farTop: Tone, val farFoot: Tone, val snow: Tone, val ground: Tone, val raised: Tone, val pressed: Tone,
        val line: Tone, val ink: Tone, val soft: Tone, val rest: Tone, val knob: Tone, val ring: Tone) {
        fun leaning(n: Lean) = Air(sky.mapIndexed { i, it -> n.pull(it, .1 + .25 * i / (sky.size - 1)) }, veil, n.pull(farTop, .3), n.pull(farFoot, .4), n.pull(snow, .55),
            n.pull(ground, .55), n.pull(raised, .55), n.pull(pressed, .55), n.pull(line, .55), ink, soft, rest, knob, n.pull(ring, .5))

        // a black ground; what lies on it steps up from there
        fun black() = Air(sky.zip(listOf(0.0, .1, .2)) { it, l -> it.copy(l = l, c = it.c * .7 * min(1.0, l * 10)) }, Tone(0.0, 0.0, 0.0), farTop.copy(l = .2, c = .035), farFoot.copy(l = .11, c = .02),
            snow.copy(l = .12, c = .018), Tone(0.0, 0.0, 0.0), raised.copy(l = .165, c = .018), pressed.copy(l = .24, c = .028), line.copy(l = .28, c = .028), ink, soft, rest, knob, Tone(0.0, 0.0, 0.0))
    }

    // both lean from their hue toward indigo, and every morning starts blue
    private fun air(h: Double, veil: Double?, dark: Boolean, c: Double = 1.0): Air {
        val n = arc(h, 285.0) / -73
        return if (dark) nightAir(h - 66 * n, h - 40 * n, h - 16 * n, h - 36 * n, veil ?: (h - 66 * n), c)
        else dayAir(268.0, 268 + arc(268.0, h) * .6, h, h + 20, h - 6, 236.0, h - 46 * n, c, c)
    }

    private fun coverAir(dark: Boolean) = if (dark) nightAir(230.0, 220.0, 200.0, 220.0, 230.0, 1.0) else dayAir(238.0, 226.0, 320.0, 345.0, 225.0, 236.0, 240.0, 1.0, .8)

    private fun nightAir(top: Double, middle: Double, bottom: Double, room: Double, veil: Double, c: Double) = Air(
        listOf(Tone(.155, .034 * c, top), Tone(.185, .043 * c, middle), Tone(.28, .075 * c, bottom)), Tone(.168, .034 * c, veil),
        Tone(.32, .055 * c, room), Tone(.225, .042 * c, room + 3), Tone(.28, .05 * c, room + 10), Tone(.176, .026 * c, room), Tone(.222, .031 * c, room + 2), Tone(.285, .037 * c, room + 6),
        Tone(.31, .037 * c, room + 6), Tone(.96, .012 * c, room + 28), Tone(.78, .026 * c, room + 26), Tone(.96, .012 * c, room + 28), Tone(.985, .01 * c, room + 28), Tone(.2, .035 * c, room + 3))

    private fun dayAir(top: Double, middle: Double, bottom: Double, horizon: Double, room: Double, veil: Double, far: Double, c: Double, low: Double) = Air(
        listOf(Tone(.835, .055, top), Tone(.895, .048 * c, middle), Tone(.94, .042 * low, bottom), Tone(.952, .036 * low, horizon)), Tone(.86, .05, veil),
        Tone(.84, .05 * c, far), Tone(.925, .028 * c, far + 23), Tone(.985, .012 * low, horizon + 2), Tone(.968, .011 * low, room), Tone(.993, .004 * low, room), Tone(.925, .024 * low, room + 2),
        Tone(.885, .024 * low, room + 2), Tone(.24, .045 * c, room - 7), Tone(.45, .045 * c, room - 4), Tone(.52, .05 * c, room - 7), Tone(.28, .06 * c, room - 7), Tone(.935, .02 * low, room - 2))

    // how far the ground leans to the song: a little, more under a warm cover
    private class Lean(val x: Double, val y: Double, val k: Double) {
        fun pull(t: Tone, amount: Double): Tone {
            val q = amount * k
            val to = (t.c * .6 + .014) * q
            return Tone.lab(t.l, t.a * (1 - q) + to * x, t.b * (1 - q) + to * y)
        }

        companion object {
            fun of(hues: Hues, dark: Boolean) = (hues.ink * PI / 180).let { Lean(cos(it), sin(it), mix(if (dark) .25 else .5, 1.0, ease(80.0, 45.0, hueGap(60.0, hues.body)))) }
        }
    }

    // without an accent it is the app's own rose
    private fun build(dark: Boolean, amoled: Boolean, from: Air, rays: Array<IntArray>, accent: Accent?, cut: Boolean = false): LightsScheme {
        val black = dark && amoled
        val air = if (black) from.black() else from
        fun Tone.out() = argb(cut)
        val tones = air.sky.map { it.out() }
        // the night has three colours, the fourth lies on the way to the last
        val sky = if (tones.size == 4) tones.toIntArray() else intArrayOf(tones[0], tones[1], blend(tones[1], tones[2], .64), tones[2])
        val ground = air.ground.out(); val snow = air.snow.out(); val low = air.raised.out(); val pressed = air.pressed.out()
        val high = if (dark) pressed else air.pressed.copy(l = .94, c = air.pressed.c * .8).out()
        val middle = if (dark) blend(low, high, .5) else air.pressed.copy(l = .954, c = air.pressed.c * .65).out()
        val rooms = intArrayOf(ground, snow, low, middle, high)
        val everywhere = rooms + sky + pressed + air.farTop.out() + air.veil.out()
        val near = rooms + sky[3]
        val fill: Int; val onFill: Int; val text: Int; val hem: Int; val glow: Int; val tint: Tone
        if (accent == null) {
            fill = (if (dark) 0xFFFF2E7E else 0xFFC7245C).toInt(); onFill = if (dark) 0xFF1C0714.toInt() else -1
            tint = Tone.of((if (dark) 0xFFFF4D8D else 0xFFC7245C).toInt()); text = tint.readable(dark, near)
            hem = (if (dark) Tone(.93, .055, 355.0) else Tone(.55, .2, 5.0)).argb(true); glow = (if (dark) Tone(.7, .2, 0.0) else Tone(.72, .16, 0.0)).argb(true)
        } else {
            onFill = if (dark) Tone(.18, .04, accent.fill.h).argb() else -1
            fill = accent.fill.readable(dark, intArrayOf(onFill)); tint = accent.text; text = tint.readable(dark, near)
            hem = accent.hem.argb(); glow = accent.glow.copy(h = awayFromYellow(accent.glow.h)).argb()
        }
        val container = Tone(if (black) .28 else if (dark) .34 else .9, min(tint.c, if (dark) .1 else .05), tint.h).argb()
        return LightsScheme(dark, rays[0], rays[1], intArrayOf(
            sky[0], sky[1], sky[2], sky[3], air.veil.out(), air.farTop.out(), air.farFoot.out(), snow, ground, low, middle, high, pressed, air.line.out(),
            air.line.copy(l = if (dark) .5 else .66).readable(dark, rooms, 3.0), air.ink.readable(dark, everywhere, cut = cut), air.soft.readable(dark, everywhere, cut = cut),
            fill, onFill, text, tint.readable(dark, everywhere), container, tint.copy(l = if (dark) .88 else .4).readable(dark, intArrayOf(container)),
            hem, air.rest.out().faded(if (dark) .48 else .6), air.knob.out(), air.ring.out(), glow.faded(if (dark) .16 else .09), Tone(.95, .02, 210.0).out(),
        ))
    }

    private val NO_TONES = IntArray(0)
}

// up to 8 tones of a small picture, the widest spread first; a few vivid ones stay even where they are rare
fun coverTones(pixels: IntArray): IntArray {
    val count = IntArray(4096); val red = LongArray(4096); val green = LongArray(4096); val blue = LongArray(4096)
    var seen = 0
    for (p in pixels) {
        if (p ushr 24 < 128) continue
        val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
        val i = (r shr 4 shl 8) or (g shr 4 shl 4) or (b shr 4)
        count[i]++; red[i] += r.toLong(); green[i] += g.toLong(); blue[i] += b.toLong(); seen++
    }
    if (seen == 0) return IntArray(0)
    val found = ArrayList<Spot>()
    for (i in count.indices.filter { count[it] > 0 }.sortedByDescending { count[it] }) {
        val n = count[i]
        val tone = Tone.of((255 shl 24) or ((red[i] / n).toInt() shl 16) or ((green[i] / n).toInt() shl 8) or (blue[i] / n).toInt())
        val near = found.minByOrNull { it.distance(tone) }
        if (near != null && (near.distance(tone) < .075 || found.size >= 48)) near.add(tone, n) else found += Spot().apply { add(tone, n) }
    }
    val wide = found.sortedByDescending { it.n }
    val vivid = wide.drop(5).filter { it.n >= seen * .004 }.sortedByDescending { it.tone.c * sqrt(it.n.toDouble()) }.take(3)
    return (wide.take(5) + vivid).sortedByDescending { it.n }.map { it.tone.argb() }.toIntArray()
}

private class Spot {
    var n = 0; private set
    private var l = 0.0; private var a = 0.0; private var b = 0.0
    val tone: Tone get() = Tone.lab(l, a, b)
    fun distance(t: Tone): Double { val x = l - t.l; val y = a - t.a; val z = b - t.b; return sqrt(x * x + 2 * (y * y + z * z)) }
    fun add(t: Tone, count: Int) { n += count; val k = count.toDouble() / n; l = mix(l, t.l, k); a = mix(a, t.a, k); b = mix(b, t.b, k) }
}
