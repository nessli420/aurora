package com.aurora.music.playback.engine

import com.aurora.music.data.RackLoudness
import kotlin.math.*

/** ISO 226:2003, equation 1 with the values of its table 1. */
object EqualLoudness {
    /** the music counts as this loud at the reference volume. */
    const val REFERENCE_PHON = 80.0
    /** how far music at -18 LUFS, where ReplayGain puts it, stays under a full scale sine. */
    const val PROGRAM_DB = 15.0
    /** the contours start at 20 phon. */
    internal const val STEPS = 61

    val frequencies: List<Double> = listOf(20.0, 25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0, 200.0, 250.0, 315.0, 400.0, 500.0, 630.0,
        800.0, 1000.0, 1250.0, 1600.0, 2000.0, 2500.0, 3150.0, 4000.0, 5000.0, 6300.0, 8000.0, 10000.0, 12500.0)
    private val exponents = doubleArrayOf(.532, .506, .480, .455, .432, .409, .387, .367, .349, .330, .315, .301, .288, .276, .267, .259,
        .253, .250, .246, .244, .243, .243, .243, .242, .242, .245, .254, .271, .301)
    private val transfer = doubleArrayOf(-31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5, -3.1, -2.0, -1.1, -.4, 0.0, .3,
        .5, 0.0, -2.7, -4.1, -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1)
    private val threshold = doubleArrayOf(78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9, 14.4, 11.4, 8.6, 6.2, 4.4, 3.0,
        2.2, 2.4, 3.5, 1.7, -1.3, -4.2, -6.0, -5.4, -1.5, 6.0, 12.6, 13.9, 12.3)
    private val one = frequencies.indexOf(1000.0)

    /** the sound pressure level in dB of a tone at [frequencies] [index] that sounds as loud as [phon]. */
    fun levelDb(index: Int, phon: Double): Double {
        val a = exponents[index]
        val loudness = 4.47e-3 * (10.0.pow(.025 * phon) - 1.15) + (.4 * 10.0.pow((threshold[index] + transfer[index]) / 10 - 9)).pow(a)
        return 10 / a * log10(loudness) - transfer[index] + 94
    }

    /** what each of [frequencies] is short of when the music plays [belowDb] under the reference, up to the caps. */
    fun boostDb(settings: RackLoudness, belowDb: Double): DoubleArray {
        val phon = REFERENCE_PHON - belowDb
        val middle = levelDb(one, phon) - levelDb(one, REFERENCE_PHON)
        return DoubleArray(frequencies.size) {
            min((levelDb(it, phon) - levelDb(it, REFERENCE_PHON) - middle) * settings.strength, if (it < one) settings.bassCapDb else settings.trebleCapDb)
        }
    }

    fun bassBoostDb(settings: RackLoudness, belowDb: Double): Double = boostDb(settings, belowDb).take(one).max()

    private class Section(val type: Int, val hz: Double, val q: Double)
    private val sections = listOf(Section(1, 45.0, .41), Section(1, 144.0, .7), Section(1, 291.0, .58), Section(0, 1835.0, 1.0), Section(0, 4641.0, .77), Section(2, 10233.0, .74))

    /** filters for every dB under the reference, their gains come from a least squares fit. */
    internal fun bank(settings: RackLoudness, rate: Int): Array<Array<BiquadCoefficients>> {
        val spots = frequencies.indices.filter { frequencies[it] < rate * .45 }
        val used = sections.filter { it.hz < rate * .45 }
        val n = used.size
        val cos1 = DoubleArray(spots.size) { cos(2 * PI * frequencies[spots[it]] / rate) }; val sin1 = DoubleArray(spots.size) { -sin(2 * PI * frequencies[spots[it]] / rate) }
        val cos2 = DoubleArray(spots.size) { cos(4 * PI * frequencies[spots[it]] / rate) }; val sin2 = DoubleArray(spots.size) { -sin(4 * PI * frequencies[spots[it]] / rate) }
        fun filter(section: Section, gain: Double) = PrecisionDspCoeffBuilder.band(section.type, section.hz, gain, section.q, rate)
        fun level(c: BiquadCoefficients, i: Int): Double {
            val nr = c.b0 + c.b1 * cos1[i] + c.b2 * cos2[i]; val ni = c.b1 * sin1[i] + c.b2 * sin2[i]
            val dr = 1 + c.a1 * cos1[i] + c.a2 * cos2[i]; val di = c.a1 * sin1[i] + c.a2 * sin2[i]
            return 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
        }
        val gains = DoubleArray(n)
        return Array(STEPS) { step ->
            val target = boostDb(settings, step.toDouble())
            repeat(if (step == 0) 0 else 4) {
                val left = DoubleArray(spots.size) { target[spots[it]] }
                val slopes = Array(n) { s ->
                    val now = filter(used[s], gains[s]); val more = filter(used[s], gains[s] + .5)
                    DoubleArray(spots.size) { i -> val level = level(now, i); left[i] -= level; (level(more, i) - level) / .5 }
                }
                val matrix = Array(n) { row -> DoubleArray(n + 1) { column ->
                    if (column < n) spots.indices.sumOf { slopes[row][it] * slopes[column][it] } + if (row == column) RESTRAINT else 0.0
                    else spots.indices.sumOf { slopes[row][it] * left[it] } - RESTRAINT * gains[row]
                } }
                val change = solve(matrix)
                for (s in 0 until n) gains[s] += change[s]
            }
            Array(n) { filter(used[it], gains[it]) }
        }
    }

    // keeps two shelves from pulling against each other
    private const val RESTRAINT = 1e-3

    private fun solve(m: Array<DoubleArray>): DoubleArray {
        val n = m.size
        for (i in 0 until n) {
            val pivot = (i until n).maxBy { abs(m[it][i]) }
            val row = m[pivot]; m[pivot] = m[i]; m[i] = row
            for (other in 0 until n) if (other != i) {
                val factor = m[other][i] / row[i]
                for (column in i..n) m[other][column] -= factor * row[column]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}

internal class EqualLoudnessKernel(private val settings: RackLoudness, rate: Int) : AdvancedRackKernel {
    private val bank = EqualLoudness.bank(settings, rate)
    private val states = Array(bank[0].size) { RackFilter(BiquadCoefficients.IDENTITY) }
    private val bass = DoubleArray(bank.size) { EqualLoudness.bassBoostDb(settings, it.toDouble()) }
    private val smoothing = exp(-1.0 / (.2 * rate))
    // not known before the first block
    private var below = -1.0
    private var target = 0.0
    override var fullScaleDb = Double.NaN
    override val reductionDb: Double get() = bass[max(0.0, below).toInt()]
    override fun process(block: AudioBlock, volume: Double) {
        if (fullScaleDb.isFinite()) target = EqualLoudness.REFERENCE_PHON + EqualLoudness.PROGRAM_DB - fullScaleDb
        else if (volume > 0) target = 20 * log10(settings.referenceVolume / volume)
        target = target.coerceIn(0.0, bank.lastIndex.toDouble())
        if (below < 0) below = target
        var i = 0
        while (i < block.sampleCount) {
            below = settled(target + smoothing * (below - target))
            val first = below.toInt(); val second = min(bank.lastIndex, first + 1); val mix = below - first
            val a = bank[first]; val b = bank[second]
            var section = 0
            while (section < states.size) {
                val state = states[section]
                block.samples[i] = state.tickInterpolated(block.samples[i], 0, a[section], b[section], mix)
                block.samples[i + 1] = state.tickInterpolated(block.samples[i + 1], 1, a[section], b[section], mix)
                section++
            }
            i += 2
        }
    }
    override fun reset() { below = -1.0; states.forEach { it.reset() } }
    override fun copyStateFrom(previous: AdvancedRackKernel) {
        if (previous !is EqualLoudnessKernel || previous.states.size != states.size) return
        below = previous.below; target = previous.target
        for (i in states.indices) states[i].copyStateFrom(previous.states[i])
    }
}
