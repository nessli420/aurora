package com.aurora.music.mix

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How fast a song goes, and where its first and last beats fall in seconds. [bpm] is 0 where no steady beat is heard. */
data class Tempo(val bpm: Float, val confidence: Float, val firstBeat: Float = 0f, val lastBeat: Float = 0f)

/** Finds the beat of a song from how loud it is in short, even slices. */
object TempoMeter {
    private const val SLOWEST = 55.0
    private const val FASTEST = 190.0
    private const val WINDOW_SEC = 12.0
    private const val HOP_SEC = 3.0

    /** The pace at which a song of [bpm] goes along with one of [other], beat on beat or with every second beat. */
    fun pace(bpm: Float, other: Float): Float = (other / bpm).let { same -> listOf(same, same / 2, same * 2).minBy { abs(ln(it)) } }

    fun measure(loudness: List<Float>, sliceSec: Double): Tempo {
        if (loudness.size * sliceSec < 10) return Tempo(0f, 0f)
        val mean = loudness.average().coerceAtLeast(1e-9)
        // the louder it is the less any more of it counts, or a song's few loudest hits would decide
        val echo = Echo(rises(DoubleArray(loudness.size) { ln(1 + loudness[it] / mean / 2) }), (1 / sliceSec).toInt())
        val shortest = (60 / FASTEST / sliceSec).toInt()
        val likeness = DoubleArray(min(loudness.size - 1, (4 * 60 / SLOWEST / sliceSec).toInt() + 8)) { if (it < shortest) 0.0 else echo.at(it) }
        fun comesBack(period: Double) = (1..4).map { likeness.between(period * it) }.average()

        // the beat comes back after one, two, three and four of itself, which other steady patterns do not. twice as fast
        // fits a song nearly as well, so what goes much over 120 has to fit clearly better
        var period = generateSequence(60 / FASTEST / sliceSec) { it + 0.25 }.takeWhile { it < 60 / SLOWEST / sliceSec }.maxBy {
            val octaves = ln(60 / (it * sliceSec) / 115) / ln(2.0)
            val unusual = octaves / if (octaves < 0) 1.2 else 0.5
            comesBack(it) * exp(-unusual * unusual / 2)
        }
        val confidence = comesBack(period) - likeness.copyOfRange(shortest, likeness.size).median()
        // also where broken samples made it no number at all
        if (!(confidence >= 0.1)) return Tempo(0f, 0f)
        period = echo.refine(period)

        val hits = rises(DoubleArray(loudness.size) { loudness[it].toDouble() })
        var beats = beatsAt(hits, period, sliceSec)
        // with a loud bass between the beats one and a half of them can fit better than one. then every third is as strong,
        // and in a song in triplets it is a little weaker
        if (beats.thirds > 0.9 && 90 / (period * sliceSec) < FASTEST) {
            period *= 2 / 3.0
            beats = beatsAt(hits, period, sliceSec)
        }
        // what comes halfway between two beats and is as strong as they are is a beat too
        if (beats.between > 0.85 && 120 / (period * sliceSec) < FASTEST) {
            period /= 2
            beats = beatsAt(hits, period, sliceSec)
        }
        return Tempo((60 / (period * sliceSec)).toFloat(), confidence.toFloat().coerceAtMost(1f), (beats.first * sliceSec).toFloat(), (beats.last * sliceSec).toFloat())
    }

    /** The first and the last beat in slices, and how strong next to them the sound is halfway to the next one and at both thirds of the way. */
    private class Beats(val first: Double, val last: Double, val between: Double, val thirds: Double)

    /** How much louder it gets with each slice, slightly smoothed as a hit can fall on the edge of two. */
    private fun rises(level: DoubleArray): DoubleArray {
        val rise = DoubleArray(level.size) { if (it == 0) 0.0 else max(0.0, level[it] - level[it - 1]) }
        return DoubleArray(rise.size) { (rise[it] * 2 + (rise.getOrNull(it - 1) ?: 0.0) + (rise.getOrNull(it + 1) ?: 0.0)) / 4 }
    }

    /**
     * How alike a song is to itself some slices later: 1 for the same, 0 for nothing in common. What swells over more
     * than [sway] slices is left out, or a slow pad would seem to repeat.
     */
    private class Echo(rises: DoubleArray, sway: Int) {
        private val x = sums(rises).let { sum -> DoubleArray(rises.size) {
            val from = max(0, it - sway)
            val until = min(rises.size, it + sway + 1)
            rises[it] - (sum[until] - sum[from]) / (until - from)
        } }
        private val power = sums(DoubleArray(x.size) { x[it] * x[it] })

        fun at(lag: Int): Double {
            var dot = 0.0
            for (i in lag until x.size) dot += x[i] * x[i - lag]
            return dot / sqrt((power[x.size] - power[lag]) * power[x.size - lag]).coerceAtLeast(1e-12)
        }

        /** Sixty-four beats further on, an error in the length of one has grown sixty-four times as large. */
        fun refine(rough: Double): Double {
            var period = rough
            var clear = 0.0
            var beats = 4
            while (beats <= 64 && beats * period < x.size / 2) {
                val reach = if (beats == 4) 4 else 3
                val from = (beats * period).roundToInt() - reach
                val near = DoubleArray(reach * 2 + 1) { at(from + it) }
                val top = (1 until near.size - 1).maxBy { near[it] }
                if (beats == 4) clear = near[top]
                if (near[top] >= clear / 2 && near[top] >= max(near[top - 1], near[top + 1])) period = (from + top + near.peak(top)) / beats
                else if (beats > 4) break
                beats *= 2
            }
            return period
        }
    }

    /**
     * The song is folded onto one beat, twelve seconds at a time, and the beat is followed from one part to the next: it
     * can wander with a drummer, but not jump to the off-beat where the drums rest.
     */
    private fun beatsAt(rises: DoubleArray, period: Double, sliceSec: Double): Beats {
        val window = min(rises.size, (WINDOW_SEC / sliceSec).toInt())
        val end = rises.size - window
        val starts = (0..end step (HOP_SEC / sliceSec).toInt()).toList().let { if (it.last() == end) it else it + end }
        val steps = period.roundToInt() * 2
        val parts = starts.map { fold(rises, it, it + window, period, steps) }
        // where the pulse is two beats long, the one in between tells the beat from the off-beat
        val strength = parts.map { part -> DoubleArray(steps) { part[it] + part[(it + steps / 2) % steps] / 2 }.let { s -> s.average().let { mean -> DoubleArray(steps) { s[it] - mean } } } }
        val reach = (steps * 0.12).roundToInt().coerceAtLeast(1)
        val cost = strength.map { it.max() }.toDoubleArray().median() * 0.3
        var best = strength.first()
        val came = strength.drop(1).map { part ->
            val from = IntArray(steps) { at -> (-reach..reach).maxBy { best[(at + it + steps) % steps] - cost * abs(it) }.let { (at + it + steps) % steps } }
            val before = best
            best = DoubleArray(steps) { at -> part[at] + before[from[at]] - cost * abs(from[at] - at).let { min(it, steps - it) } }
            from
        }
        val path = came.asReversed().runningFold(best.indices.maxBy { best[it] }) { at, from -> from[at] }.asReversed()
        fun slices(part: DoubleArray, at: Int) = ((at + part.peak(at) + steps) % steps) / steps * period
        val beat = slices(parts.last(), path.last())
        fun strongAt(vararg ways: Double) = DoubleArray(parts.size) { n ->
            ways.minOf { parts[n][(path[n] + (it * steps).roundToInt()) % steps] } / parts[n][path[n]].coerceAtLeast(1e-12)
        }.median()
        return Beats(slices(parts.first(), path.first()), beat + ((rises.size - 1 - beat) / period).toInt() * period, strongAt(0.5), strongAt(1 / 3.0, 2 / 3.0))
    }

    private fun fold(rises: DoubleArray, from: Int, until: Int, period: Double, steps: Int): DoubleArray {
        val folded = DoubleArray(steps)
        for (i in from until until) {
            val at = i % period / period * steps
            val step = at.toInt()
            folded[step % steps] += rises[i] * (1 - (at - step))
            folded[(step + 1) % steps] += rises[i] * (at - step)
        }
        val bell = DoubleArray(13) { exp(-(it - 6) * (it - 6) / 8.0) }
        return DoubleArray(steps) { at -> bell.indices.sumOf { bell[it] * folded[(at + it - 6 + steps * 6) % steps] } / bell.sum() }
    }

    private fun DoubleArray.median() = sortedArray()[size / 2]

    private fun sums(values: DoubleArray) = DoubleArray(values.size + 1).also { for (i in values.indices) it[i + 1] = it[i] + values[i] }

    private fun DoubleArray.between(at: Double): Double {
        val i = at.toInt()
        if (i + 1 >= size) return last()
        return this[i] + (this[i + 1] - this[i]) * (at - i)
    }

    /** Where between its neighbours the top at [at] really is, from the curve through all three. */
    private fun DoubleArray.peak(at: Int): Double {
        val before = this[(at - 1 + size) % size]
        val after = this[(at + 1) % size]
        val bend = before - 2 * this[at] + after
        return if (bend >= 0) 0.0 else ((before - after) / 2 / bend).coerceIn(-0.5, 0.5)
    }
}
