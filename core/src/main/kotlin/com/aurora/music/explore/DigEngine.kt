package com.aurora.music.explore

import com.aurora.music.foryou.MixBuilder
import com.aurora.music.model.Song
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// what earlier digs taught, by song and by artist
class DigPast(val songs: Set<String> = emptySet(), val liked: Map<String, Int> = emptyMap(), val disliked: Map<String, Int> = emptyMap())

// one walk through the radios around a song, or around a few that stand for a playlist. only computes; [Dig] asks the sources and calls it from one thread at a time
class DigEngine(
    seeds: List<Song>,
    private val knows: (String) -> Boolean = { false },
    private val past: DigPast = DigPast(),
    // heard, liked, hidden or in the playlist already; they still lead to others
    private val leaveOut: (Find) -> Boolean = { false },
    // who the album or the artist's page it starts from is by
    lead: String? = null,
) {
    constructor(seed: Song, knows: (String) -> Boolean = { false }, past: DigPast = DigPast(), leaveOut: (Find) -> Boolean = { false }) : this(listOf(seed), knows, past, leaveOut)

    class Find(val key: String, val song: Song, val artist: String) {
        val styles: Set<String> by lazy { MixBuilder.styles(song.genre).keys }
        // the same recording on other sources, by source
        val copies = ConcurrentHashMap<String, Song>()
        // where it stood in each radio that played it, from 0 at the top to 1
        internal val places = LinkedHashMap<String, Double>()
        var plays: Long? = null
        // the plays are worked out from those of a small service
        var guessed = false
        // where the song itself doesn't say
        var seconds = song.durationSec
        var sound: SoundTraits? = null
        var counted = false
        var heard = false
        // looked for a better known version, and whether that one is somebody else's
        var compared = false
        var borrowed = false
        val tune: String by lazy { Versions.tune(song.title) }
        // a draw of its own, so equals don't come in the order of the alphabet
        internal val luck = 0.94 + (key.hashCode().toLong() and 0xFFFF) / 65535.0 * 0.12
        val popularity: Int? get() = plays?.let(DigScale::popularity)
        val bpm: Int? get() = sound?.bpm
    }

    class Verdict(val find: Find, val liked: Boolean)
    private class Step(val child: Find, val worth: Double)
    private class Reached(val worth: Double, val steps: Int, val from: Find?, val origin: Find)

    var dials = DigDials()
    // sound can't be measured now, so nothing waits for it
    var deaf = false
    // nobody says how often songs are played now, so one without a count is no worse
    var countless = false
    val finds = LinkedHashMap<String, Find>()
    private val radios = HashMap<String, List<Step>>()
    private val asked = HashSet<String>()
    private val verdicts = ArrayList<Verdict>()
    private var chart: Map<String, Reached>? = null
    var shown: Find? = null
        private set
    val origins: List<Find> = seeds.distinctBy(ExploreEngine::trackKey).map { Find(ExploreEngine.trackKey(it), it, ExploreEngine.artistKey(it.artist)) }
    // who is left out because the dig is meant to lead away from them; a playlist has no such artist
    val home: String? = lead ?: origins.singleOrNull()?.artist
    // a playlist is looked at from more of its songs the longer it goes on
    val roots: List<Find> get() = origins.take(ROOTS + verdicts.size / 2)
    val judged: List<Verdict> get() = verdicts
    // from a live take one may lead to another
    private val anyTake = origins.count { Versions.isMarked(it.song) } * 2 > origins.size
    // a dial this low is easily fooled by a cover few people played
    val asksFew: Boolean get() = (dials.popularity ?: 100) < MANY
    // a song without a count is mostly a hit of a source that gives none
    private fun isUnknown(find: Find) = asksFew && !countless && find.plays == null
    // for a low dial it has to be counted and compared, however long that takes
    fun isSure(find: Find) = !asksFew || find.counted && find.compared

    init { origins.forEach { finds[it.key] = it } }

    // the radio of [from]: [trust] is how much its source's idea of similar says, [top] how far down the first song counts. true when it brought anything new
    fun hear(from: Find, songs: List<Song>, source: String, trust: Double, top: Int = 0): Boolean {
        val before = finds.size
        val steps = ArrayList<Step>()
        val played = songs.filter { ExploreEngine.introduces(it) && !Versions.isCopy(it) && (anyTake || !Versions.isMarked(it)) }.distinctBy(ExploreEngine::trackKey)
        played.forEachIndexed { rank, song ->
            val key = ExploreEngine.trackKey(song)
            if (key == from.key) return@forEachIndexed
            val find = finds.getOrPut(key) { Find(key, song, ExploreEngine.artistKey(song.artist)) }
            find.copies.putIfAbsent(source, song)
            val place = min(1.0, (rank + top) / RADIO)
            find.places.merge(from.key, place) { a, b -> min(a, b) }
            steps += Step(find, (NEXT - DOWN * place) * (0.7 + 0.3 * trust))
        }
        radios.merge(from.key, steps) { a, b -> a + b }
        chart = null
        return finds.size > before
    }

    // true the first time
    fun ask(find: Find, source: String) = asked.add(find.key + "\u0000" + source)

    fun show(find: Find?) { shown = find }

    fun judge(find: Find, liked: Boolean) {
        verdicts += Verdict(find, liked)
        if (shown === find) shown = null
        chart = null
    }

    fun takeBack(): Verdict? = verdicts.removeLastOrNull()?.also { chart = null }

    // how close everything is to the seed and to what was liked since: the best chain of radios, where every step costs
    private fun chart(): Map<String, Reached> = chart ?: chartFrom(verdicts).also { chart = it }

    private fun chartFrom(verdicts: List<Verdict>): Map<String, Reached> {
        val out = HashMap<String, Reached>()
        val queue = PriorityQueue<Pair<Find, Reached>>(compareByDescending { it.second.worth })
        origins.forEach { queue += it to Reached(1.0, 0, null, it) }
        verdicts.filter { it.liked }.forEach { queue += it.find to Reached(LIKED, 0, null, it.find) }
        while (queue.isNotEmpty()) {
            val (find, reached) = queue.poll()
            if ((out[find.key]?.worth ?: -1.0) >= reached.worth) continue
            out[find.key] = reached
            for (step in radios[find.key].orEmpty()) {
                val worth = reached.worth * step.worth
                if ((out[step.child.key]?.worth ?: -1.0) < worth) queue += step.child to Reached(worth, reached.steps + 1, find, reached.origin)
            }
        }
        return out
    }

    // the song of yours a find goes back to, and how many radios lie between them
    fun cameFrom(find: Find): Pair<Song, Int> = chart()[find.key]?.let { it.origin.song to it.steps.coerceAtLeast(1) } ?: (origins.first().song to 1)

    private fun closeness(find: Find, chart: Map<String, Reached>, verdicts: List<Verdict>): Double {
        val reached = chart[find.key] ?: return 0.0
        // radios that agree say more than one
        val near = min(0.97, reached.worth + AGREED * (find.places.size - 1).coerceIn(0, 3))
        val own = find.sound ?: return near
        val alike = (verdicts.filter { it.liked }.map { it.find } + origins).mapNotNull { it.sound }.maxOfOrNull { sonicLikeness(own.print, it.print) } ?: return near
        return near * (1 - BY_EAR) + (0.5 + alike / 2).coerceIn(0.0, 1.0) * BY_EAR
    }

    fun similarity(find: Find): Int = ((closeness(find, chart(), verdicts) - FARTHEST) / (CLOSEST - FARTHEST) * 99 + 1).roundToInt().coerceIn(1, 100)

    fun traits(find: Find) = DigTraits(if (find in origins) 100 else similarity(find), find.popularity, find.sound?.energy, find.sound?.vocals, find.bpm, find.plays.takeIf { !find.guessed })

    // how much two finds are the same kind of thing, from 0 to 1
    internal fun kin(a: Find, b: Find): Double {
        if (a === b || a.artist == b.artist) return 1.0
        var apart = 1.0
        fun also(share: Double) { apart *= 1 - share.coerceIn(0.0, 0.95) }
        val next = listOfNotNull(b.places[a.key], a.places[b.key]).minOrNull()
        if (next != null) also(0.62 - 0.3 * next)
        for ((radio, place) in a.places) {
            val other = b.places[radio] ?: continue
            // everything starts next to the seed, so that says little
            also((if (origins.none { it.key == radio }) 0.32 else if (origins.size == 1) 0.1 else 0.2) * (1 - abs(place - other)))
        }
        val one = radios[a.key]
        val two = radios[b.key]
        if (one != null && two != null) {
            val mine = one.mapTo(HashSet()) { it.child.key }
            val shared = two.count { it.child.key in mine }
            also(1.6 * shared / (mine.size + two.size - shared).coerceAtLeast(1))
        }
        val x = a.sound
        val y = b.sound
        if (x != null && y != null) also(((sonicLikeness(x.print, y.print) - 0.25) / 0.75).coerceIn(0.0, 1.0) * 0.8)
        if (a.styles.isNotEmpty() && a.styles.any(b.styles::contains)) also(0.2)
        return 1 - apart
    }

    // what the answers so far say about a find: above 0 is more of what was liked, below more of what was not
    private fun heading(find: Find, verdicts: List<Verdict>): Double {
        var sum = 0.0
        for (i in verdicts.indices.reversed().take(REMEMBERED)) {
            val verdict = verdicts[i]
            val weight = FADE.pow(verdicts.lastIndex - i)
            val kin = kin(find, verdict.find)
            sum += if (verdict.liked) kin * weight * TOWARDS else -kin * weight * AWAY
        }
        return sum.coerceIn(-5.0, 2.2)
    }

    private fun isOut(find: Find, verdicts: List<Verdict>): Boolean {
        if (find in origins || find === shown || find.borrowed || find.counted && isUnknown(find) || find.key in past.songs || find.artist == home || leaveOut(find)) return true
        // the same song again, by whoever
        if (find.tune.isNotEmpty() && (origins.any { it.tune == find.tune } || find.tune == shown?.tune || verdicts.any { it.find.tune == find.tune })) return true
        val recent = verdicts.takeLast(APART) + listOfNotNull(shown?.let { Verdict(it, true) })
        if (recent.any { it.find.artist == find.artist }) return true
        var times = 0
        var loved = false
        for (verdict in verdicts) {
            if (verdict.find === find) return true
            if (verdict.find.artist == find.artist) { times++; loved = loved || verdict.liked }
        }
        if (times >= if (loved) 3 else 1) return true
        return verdicts.takeLast(REMEMBERED).any { !it.liked && kin(find, it.find) >= SAME_KIND }
    }

    private fun wanted(value: Int?, dial: Int?, width: Double, unknown: Double, low: Int = 20, high: Int = 80): Double {
        if (dial == null) return 1.0
        if (value == null) return unknown
        // at the ends of a dial, further is nearly as good
        if (value < dial && dial <= low || value > dial && dial >= high) return 1 - 0.3 * abs(value - dial) / 40
        val off = (value - dial) / width
        return exp(-off * off / 2)
    }

    // a radio plays songs about as well known as the one it starts from
    private fun expected(find: Find): Int? = find.places.keys.mapNotNull { finds[it]?.popularity }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

    // the fit with the dials alone
    private fun fit(find: Find): Double {
        val d = dials
        val tempo = find.bpm?.let { bpm ->
            // twice or half as fast can be the same beat, counted another way
            d.tempo?.let { dial -> maxOf(wanted(DigScale.tempo(bpm), dial, 11.0, 0.0), 0.7 * wanted(DigScale.tempo(bpm * 2), dial, 11.0, 0.0, 0, 101), 0.7 * wanted(DigScale.tempo(bpm / 2), dial, 11.0, 0.0, 0, 101)) }
        }
        val unknown = if (find.counted) 0.3 else 0.1 + 0.4 * wanted(expected(find), d.popularity, 30.0, 1.0)
        return wanted(find.popularity, d.popularity, 14.0, unknown, low = 40, high = MANY) *
            wanted(find.sound?.energy, d.energy, 16.0, if (find.heard) 0.35 else 0.6) *
            // no lyrics anywhere is mostly a song without a voice
            wanted(find.sound?.vocals, d.vocals, 24.0, if (find.sound == null) 0.5 else if ((d.vocals ?: 0) <= 40) 0.85 else 0.3) *
            (if (d.tempo == null) 1.0 else tempo ?: if (find.heard) 0.3 else 0.6)
    }

    private fun likeness(closeness: Double, verdicts: List<Verdict>): Double {
        // every no in a row looks a little further away
        val noes = verdicts.reversed().takeWhile { !it.liked }.size
        val target = FARTHEST + (CLOSEST - FARTHEST) * dials.similarity / 100.0 - WANDER * min(noes, 4)
        if (closeness > target && dials.similarity >= 85) return 1.0
        val off = (closeness - target) / if (closeness > target) 0.2 else 0.15
        return exp(-off * off / 2)
    }

    private fun personal(find: Find): Double {
        val known = if (knows(find.artist)) 0.4 else 1.0
        val yes = past.liked[find.artist] ?: 0
        val no = past.disliked[find.artist] ?: 0
        return known * if (yes > no) 1.1 else if (no >= 2) 0.3 else if (no == 1) 0.7 else 1.0
    }

    private fun score(find: Find, chart: Map<String, Reached>, verdicts: List<Verdict>): Double {
        var score = fit(find) * likeness(closeness(find, chart, verdicts), verdicts) * personal(find) * find.luck * exp(heading(find, verdicts))
        // right after a no comes something else entirely
        verdicts.lastOrNull()?.takeIf { !it.liked }?.let { score *= (1 - kin(find, it.find)).pow(2) }
        return score
    }

    class Ranked(val find: Find, val score: Double)

    private fun rank(verdicts: List<Verdict>, count: Int): List<Ranked> {
        val chart = if (verdicts === this.verdicts) chart() else chartFrom(verdicts)
        // the full look is for those that could make it
        return finds.values.filter { it.key in chart }.map { it to fit(it) * likeness(closeness(it, chart, verdicts), verdicts) }.sortedByDescending { it.second }
            .asSequence().map { it.first }.filterNot { isOut(it, verdicts) }.take(LOOKED_AT).map { Ranked(it, score(it, chart, verdicts)) }
            .sortedByDescending { it.score }.take(count).toList()
    }

    fun best(count: Int = 1): List<Ranked> = rank(verdicts, count)

    // what would come after this answer to the song on the table
    fun after(liked: Boolean, count: Int = 1): List<Ranked> {
        val now = shown ?: return best(count)
        shown = null
        return try { rank(verdicts + Verdict(now, liked), count) } finally { shown = now }
    }

    // [radios] in the order they are worth asking, with [must] of them wanted even when there is [enough] to go on with
    class Plan(val radios: List<Find>, val must: Int, val counts: List<Find>, val versions: List<Find>, val sounds: List<Find>, val enough: Boolean)

    fun plan(): Plan {
        val chart = chart()
        // both answers get their turn, or everything goes to the one that promises more
        val all = if (shown == null) listOf(best(LOOKED_AT)) else listOf(after(true, LOOKED_AT), after(false, LOOKED_AT))
        val sides = all.map { it.take(PLANNED) }
        val ranked = (0 until PLANNED).flatMap { i -> sides.mapNotNull { it.getOrNull(i) } }.distinctBy { it.find }
        val uncompared = if (!asksFew) emptyList() else all.map { side -> side.filter { it.score >= FAIR && it.find.counted && !it.find.compared }.take(PLANNED) }
        val enough = shown != null && sides.all { side -> side.count { it.score >= FAIR && it.score >= side.first().score / 2 && ready(it.find) } >= STOCK }
        val first = roots + verdicts.filter { it.liked }.map { it.find }.reversed() + listOfNotNull(shown)
        val must = first.filter { it.key !in radios }
        val frontier = finds.values.asSequence().filter { it.key !in radios && it !in must && it !in origins && it.key in chart && it.artist != home && !refused(it) }
            .map { find ->
                val near = likeness(closeness(find, chart, verdicts), verdicts)
                // so the way down goes through the lesser known
                val down = dials.popularity?.let { dial -> (find.popularity ?: expected(find))?.let { exp(-(it - dial).coerceAtLeast(0) / 14.0) } ?: 0.25 } ?: 0.6
                find to near * down * exp(heading(find, verdicts)) * find.luck
            }.sortedByDescending { it.second }.take(8).map { it.first }.toList()
        return Plan(must + frontier, must.size, ranked.map { it.find }.filter { !it.counted },
            (0 until PLANNED).flatMap { i -> uncompared.mapNotNull { it.getOrNull(i)?.find } }.distinct(), ranked.map { it.find }.filter { !it.heard }, enough)
    }

    private fun refused(find: Find) = verdicts.any { !it.liked && (it.find === find || kin(find, it.find) >= SAME_KIND) }

    // measured as far as the dials ask for it
    fun ready(find: Find) = (dials.popularity == null || find.counted) && isSure(find) && (!dials.asksSound || find.heard || deaf)

    companion object {
        const val GOOD = 0.3
        const val FAIR = 0.02
        const val MANY = 70
        private const val RADIO = 40.0
        private const val NEXT = 0.93
        private const val DOWN = 0.3
        private const val LIKED = 0.97
        private const val AGREED = 0.035
        private const val BY_EAR = 0.35
        private const val FARTHEST = 0.3
        private const val CLOSEST = 0.95
        private const val WANDER = 0.045
        private const val FADE = 0.88
        private const val TOWARDS = 1.1
        private const val AWAY = 1.9
        private const val SAME_KIND = 0.7
        private const val REMEMBERED = 40
        private const val APART = 4
        private const val LOOKED_AT = 160
        private const val PLANNED = 14
        private const val STOCK = 3
        private const val ROOTS = 4
    }
}
