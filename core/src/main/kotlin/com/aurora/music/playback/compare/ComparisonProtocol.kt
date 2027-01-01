package com.aurora.music.playback.compare

import com.aurora.music.playback.loudness.LoudnessMeter
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ComparisonSelection { A, B, X }

enum class ComparisonMethod { LOUDNESS, RMS }

/** Why there is nothing to compare, or not any more. Both apps have a text for each. */
enum class ComparisonProblem {
    SHORT, SOURCE_FORMAT, SOURCE, SILENT, LEVEL, IMPULSE, SETTINGS, SYSTEM_EFFECTS, BYPASSED, SLOW, SAME,
    BUSY, CONNECTING, OTHER_OUTPUT, UNCONFIRMED_OUTPUT, OUTPUT, OUTPUT_CHANGED, FOCUS, VOLUME_CHANGED, PLAYBACK_CHANGED, CHANGED,
}

class ComparisonException(val problem: ComparisonProblem, cause: Throwable? = null) : Exception(problem.name, cause)

internal fun expect(met: Boolean, problem: ComparisonProblem) { if (!met) throw ComparisonException(problem) }

/** The levels after matching, in LUFS or as RMS in dBFS, as [method] says. */
data class ComparisonLevels(val gainA: Double, val gainB: Double, val levelA: Double,
    val levelB: Double, val peak: Double, val method: ComparisonMethod) {
    val residualDb: Double get() = levelA - levelB
}

data class ComparisonAudio(val rate: Int, val a: FloatArray, val b: FloatArray,
    val levels: ComparisonLevels, val latencyA: Int = 0, val latencyB: Int = 0) {
    init {
        require(rate in 8_000..768_000 && a.size == b.size && a.size % 2 == 0 && a.size >= rate * 2)
        require(a.all { it.isFinite() } && b.all { it.isFinite() })
    }
    val frames: Int get() = a.size / 2
    /** what is left between them is 120 dB below the music, which nobody can hear. */
    val same: Boolean = a.indices.all { abs(a[it] - b[it]) <= levels.peak * 1e-6 }
}

object ComparisonMatching {
    fun match(rate: Int, a: DoubleArray, b: DoubleArray, latencyA: Int = 0,
        latencyB: Int = 0, warmupFrames: Int = 0): ComparisonAudio {
        require(a.size % 2 == 0 && b.size % 2 == 0 && latencyA >= 0 && latencyB >= 0 && warmupFrames >= 0)
        expect(a.all { it.isFinite() } && b.all { it.isFinite() }, ComparisonProblem.LEVEL)
        val startA = latencyA + warmupFrames
        val startB = latencyB + warmupFrames
        val frames = min(a.size / 2 - startA, b.size / 2 - startB)
        expect(frames >= rate, ComparisonProblem.SHORT)
        val rmsA = rms(frames) { a[startA * 2 + it] }; val rmsB = rms(frames) { b[startB * 2 + it] }
        expect(rmsA > 1e-9 && rmsB > 1e-9, ComparisonProblem.SILENT)
        expect(rmsA.isFinite() && rmsB.isFinite(), ComparisonProblem.LEVEL)
        val loudA = loudness(rate, frames) { a[startA * 2 + it] }; val loudB = loudness(rate, frames) { b[startB * 2 + it] }
        // near the gate of the standard hardly any of the music would count
        val method = if (loudA != null && loudB != null && min(loudA, loudB) > QUIETEST_LUFS) ComparisonMethod.LOUDNESS else ComparisonMethod.RMS
        val levelA = if (method == ComparisonMethod.LOUDNESS) checkNotNull(loudA) else 20 * log10(rmsA)
        val levelB = if (method == ComparisonMethod.LOUDNESS) checkNotNull(loudB) else 20 * log10(rmsB)
        val target = min(levelA, levelB)
        var gainA = 10.0.pow((target - levelA) / 20); var gainB = 10.0.pow((target - levelB) / 20)
        var peak = 0.0
        for (i in 0 until frames * 2) peak = max(peak,
            max(abs(a[startA * 2 + i] * gainA), abs(b[startB * 2 + i] * gainB)))
        val headroom = min(1.0, 10.0.pow(-1.0 / 20) / max(peak, 1e-30))
        gainA *= headroom; gainB *= headroom
        val outA = FloatArray(frames * 2) { (a[startA * 2 + it] * gainA).toFloat() }
        val outB = FloatArray(frames * 2) { (b[startB * 2 + it] * gainB).toFloat() }
        fun measured(out: FloatArray) = if (method == ComparisonMethod.RMS) 20 * log10(rms(frames) { out[it].toDouble() })
            else loudness(rate, frames) { out[it].toDouble() } ?: throw ComparisonException(ComparisonProblem.SILENT)
        val levels = ComparisonLevels(gainA, gainB, measured(outA), measured(outB), peak * headroom, method)
        expect(abs(levels.residualDb) <= .1, ComparisonProblem.LEVEL)
        return ComparisonAudio(rate, outA, outB, levels, latencyA, latencyB)
    }

    private const val QUIETEST_LUFS = -60.0

    // in small parts, a second copy of a long render is too much for a phone
    private inline fun loudness(rate: Int, frames: Int, sample: (Int) -> Double): Double? {
        val meter = LoudnessMeter(rate, 2); val part = DoubleArray(4_096 * 2); var at = 0
        while (at < frames) {
            val count = min(4_096, frames - at)
            for (i in 0 until count * 2) part[i] = sample(at * 2 + i)
            meter.add(part, count); at += count
        }
        return meter.integrated
    }

    private inline fun rms(frames: Int, sample: (Int) -> Double): Double {
        var sum = 0.0
        for (i in 0 until frames * 2) { val value = sample(i); sum += value * value }
        return sqrt(sum / (frames * 2))
    }
}

data class AbxAnswer(val number: Int, val guessA: Boolean, val xIsA: Boolean)
data class AbxResult(val planned: Int, val answered: Int, val correct: Int, val interrupted: Boolean,
    val probability: Double?, val trials: List<AbxAnswer> = emptyList()) {
    val passMark: Int get() = AbxTrial.passMark(planned)
    /** a finished test with enough right answers. */
    val heard: Boolean get() = probability != null && correct >= passMark
    /** one in how many tests gets this far by guessing, only said for a test that passed. */
    val oneIn: Int? get() = probability?.takeIf { heard }?.let { (1 / it).roundToInt() }
    /** how likely guessing gets this far at least once in [tests] tests. */
    fun chanceIn(tests: Int): Double? = probability?.let { 1 - (1 - it).pow(tests) }
}

class AbxTrial(assignments: BooleanArray = BooleanArray(TRIALS) { SecureRandomHolder.random.nextBoolean() }) {
    private val assignments = assignments.copyOf()
    init { require(assignments.size in 8..32) }
    private val answers = mutableListOf<Boolean>()
    private var interrupted = false
    val planned: Int get() = assignments.size
    val answered: Int get() = answers.size
    val complete: Boolean get() = answers.size == planned
    val active: Boolean get() = !complete && !interrupted
    fun xIsA(): Boolean { check(active); return assignments[answers.size] }
    fun guess(a: Boolean) { check(active); answers += a }
    fun interrupt() { if (!complete) interrupted = true }
    fun result(): AbxResult {
        check(!active) { "Finish or stop the test before revealing results." }
        val correct = answers.indices.count { answers[it] == assignments[it] }
        return AbxResult(planned, answered, correct, interrupted,
            if (complete && !interrupted) chanceProbability(planned, correct) else null,
            answers.indices.map { AbxAnswer(it + 1, answers[it], assignments[it]) })
    }

    companion object {
        const val TRIALS = 16

        /** the fewest right answers that guessing reaches in no more than one of 20 tests. */
        fun passMark(trials: Int): Int = (0..trials).first { chanceProbability(trials, it) <= .05 }

        fun chanceProbability(trials: Int, correct: Int): Double {
            require(trials in 1..32 && correct in 0..trials)
            var combination = 1.0; var sum = 0.0
            for (k in 0..trials) {
                if (k >= correct) sum += combination
                if (k < trials) combination *= (trials - k).toDouble() / (k + 1)
            }
            return (sum / 2.0.pow(trials)).coerceIn(0.0, 1.0)
        }
    }
}

private object SecureRandomHolder { val random = SecureRandom() }

class ComparisonMixer(private val audio: ComparisonAudio) {
    private val transitionFrames = max(1, audio.rate / 50)
    private val edgeFrames = min(audio.rate / 100, audio.frames / 4)
    private var selectedA = true
    private var targetA = true
    private var currentGain = 1.0
    private var fromGain = 1.0
    private var transition = transitionFrames
    private var cursor = 0

    fun select(a: Boolean) {
        fromGain = currentGain
        targetA = a
        transition = 0
    }

    fun render(destination: FloatArray, frames: Int) {
        require(frames >= 0 && frames * 2 <= destination.size)
        for (frame in 0 until frames) {
            if (transition < transitionFrames) {
                transition++
                val middle = transitionFrames / 2
                if (transition <= middle) currentGain = fromGain * (1 - transition.toDouble() / middle)
                else {
                    selectedA = targetA
                    currentGain = (transition - middle).toDouble() / (transitionFrames - middle)
                }
            }
            val envelope = min(1.0, min(cursor.toDouble(), (audio.frames - 1 - cursor).toDouble()) / max(1, edgeFrames))
            for (channel in 0..1) {
                val index = cursor * 2 + channel
                destination[frame * 2 + channel] = ((if (selectedA) audio.a[index] else audio.b[index]) * currentGain * envelope).toFloat()
            }
            cursor = (cursor + 1) % audio.frames
        }
    }
}
