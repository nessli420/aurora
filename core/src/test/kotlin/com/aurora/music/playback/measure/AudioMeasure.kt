package com.aurora.music.playback.measure

import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.applySettings
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.PcmEncoding
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// measures audio without using any engine code, so a fault in the engine can't hide itself
object AudioMeasure {
    const val FRAMES = 32_768
    const val FLOOR_DB = -180.0

    fun db(ratio: Double): Double = max(FLOOR_DB, 20 * log10(max(ratio, 1e-300)))
    fun ratio(db: Double): Double = 10.0.pow(db / 20)
    fun peak(x: DoubleArray): Double = x.maxOf(::abs)
    fun rms(x: DoubleArray): Double = sqrt(x.sumOf { it * it } / x.size)
    fun left(stereo: DoubleArray): DoubleArray = DoubleArray(stereo.size / 2) { stereo[it * 2] }
    fun stereo(mono: DoubleArray, right: DoubleArray = mono): DoubleArray = DoubleArray(mono.size * 2) { if (it % 2 == 0) mono[it / 2] else right[it / 2] }

    /** the nearest frequency that fits a whole number of times in [FRAMES], so no window is needed. */
    fun fitting(frequency: Double, rate: Int): Double = (frequency * FRAMES / rate).roundToInt().coerceAtLeast(1) * rate.toDouble() / FRAMES

    fun tone(frequency: Double, rate: Int, frames: Int, amplitude: Double, phase: Double = 0.0): DoubleArray =
        DoubleArray(frames) { amplitude * sin(2 * PI * ((frequency * it / rate) % 1.0) + phase) }

    /** what is in the settled end of a signal that holds one [frequency] made by [fitting]. */
    fun analyze(signal: DoubleArray, frequency: Double, rate: Int): Tone {
        val levels = spectrum(signal.copyOfRange(signal.size - FRAMES, signal.size))
        val bin = (frequency * FRAMES / rate).roundToInt()
        val harmonics = (1..FRAMES).asSequence().map { it * bin }.takeWhile { it <= FRAMES / 2 }.toSet()
        var residual = 0.0; var alias = 0.0
        for (i in 1..FRAMES / 2) {
            if (i != bin) residual += levels[i] * levels[i]
            if (i !in harmonics) alias = max(alias, levels[i])
        }
        return Tone(levels[bin], sqrt(residual) / levels[bin], alias / levels[bin], levels[0])
    }

    class Tone(val amplitude: Double, val thdN: Double, val alias: Double, val dc: Double)

    /** amplitude of every bin of a block whose length is a power of two. */
    fun spectrum(block: DoubleArray): DoubleArray {
        val re = block.copyOf(); val im = DoubleArray(block.size)
        fft(re, im)
        return DoubleArray(block.size / 2 + 1) { hypot(re[it], im[it]) * (if (it == 0 || it == block.size / 2) 1.0 else 2.0) / block.size }
    }

    /** gain in dB at each frequency, read from an impulse response. */
    fun response(impulse: DoubleArray, frequencies: List<Double>, rate: Int): List<Double> = frequencies.map { frequency ->
        var re = 0.0; var im = 0.0
        for (i in impulse.indices) { val w = 2 * PI * ((frequency * i / rate) % 1.0); re += impulse[i] * cos(w); im -= impulse[i] * sin(w) }
        db(hypot(re, im))
    }

    fun sweep(from: Double, to: Double, points: Int = 200): List<Double> = List(points) { from * (to / from).pow(it / (points - 1.0)) }

    /** the highest point of the wave between the samples, from a long kaiser sinc and a parabola through each top. */
    fun truePeak(x: DoubleArray, rate: Int): Double {
        val factor = if (rate <= 50_000) 16 else if (rate <= 100_000) 8 else 4
        val half = 48
        val phases = Array(factor) { phase ->
            DoubleArray(half * 2) { tap ->
                val t = tap - half + 1 - phase.toDouble() / factor
                val edge = t / half
                (if (abs(t) < 1e-12) 1.0 else sin(PI * t) / (PI * t)) * if (abs(edge) >= 1) 0.0 else bessel(9.0 * sqrt(1 - edge * edge)) / bessel(9.0)
            }
        }
        var before = 0.0; var last = 0.0; var top = 0.0
        for (i in -half until x.size + half) for (phase in 0 until factor) {
            var value = 0.0
            val taps = phases[phase]
            for (tap in max(0, half - 1 - i) until minOf(half * 2, x.size + half - 1 - i)) value += taps[tap] * x[i + tap - half + 1]
            if (abs(last) >= abs(before) && abs(last) >= abs(value)) {
                val curve = before - 2 * last + value; val slope = value - before
                top = max(top, abs(if (curve == 0.0) last else last - slope * slope / (8 * curve)))
            }
            before = last; last = value
        }
        return top
    }

    /** rms after the a curve of iec 61672. */
    fun aWeighted(noise: DoubleArray, rate: Int): Double {
        val levels = spectrum(noise)
        return sqrt((1..levels.size - 2).sumOf { i ->
            val f2 = (i * rate.toDouble() / noise.size).pow(2)
            val a = 1.2589 * 148_693_636.0 * f2 * f2 / ((f2 + 424.36) * sqrt((f2 + 11_599.29) * (f2 + 544_496.41)) * (f2 + 148_693_636.0))
            levels[i] * levels[i] / 2 * a * a
        })
    }

    private val heardAt = listOf(20.0 to 78.5, 50.0 to 44.0, 100.0 to 26.5, 200.0 to 14.4, 400.0 to 6.2, 800.0 to 2.2, 1_000.0 to 2.4, 1_600.0 to 1.7, 2_500.0 to -4.2,
        3_150.0 to -6.0, 4_000.0 to -5.4, 5_000.0 to -1.5, 6_300.0 to 6.0, 8_000.0 to 12.6, 10_000.0 to 13.9, 12_500.0 to 12.3, 14_000.0 to 18.4, 16_000.0 to 40.2, 18_000.0 to 70.4, 20_000.0 to 100.0)

    /** rms of noise too quiet to follow the a curve, weighted by the threshold of hearing of iso 226 and 389-7 against 1 kHz. */
    fun hearingWeighted(noise: DoubleArray, rate: Int): Double {
        val levels = spectrum(noise)
        return sqrt((1..levels.size - 2).sumOf { i ->
            val f = i * rate.toDouble() / noise.size
            val next = heardAt.indexOfFirst { it.first >= f }
            if (next <= 0) 0.0 else {
                val (low, from) = heardAt[next - 1]; val (high, to) = heardAt[next]
                levels[i] * levels[i] / 2 * ratio(2.4 - from - (to - from) * log10(f / low) / log10(high / low)).pow(2)
            }
        })
    }

    private fun bessel(x: Double): Double {
        var term = 1.0; var sum = 1.0
        for (k in 1..60) { term *= (x / (2 * k)).pow(2); sum += term }
        return sum
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        require(n > 1 && n and (n - 1) == 0)
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m }
        }
        var size = 2
        while (size <= n) {
            for (k in 0 until size / 2) {
                val c = cos(2 * PI * k / size); val s = -sin(2 * PI * k / size)
                for (start in k until n step size) {
                    val other = start + size / 2
                    val r = re[other] * c - im[other] * s; val m = re[other] * s + im[other] * c
                    re[other] = re[start] - r; im[other] = im[start] - m
                    re[start] += r; im[start] += m
                }
            }
            size *= 2
        }
    }
}

/** plays stereo samples through the same chain as the players, up to the point where they become pcm. */
class ChainRender(private val settings: DspChainSettings, private val sourceRate: Int, private val outputRate: Int = sourceRate,
    private val impulse: ImpulseResponse? = null, private val policy: OutputRatePolicy = OutputRatePolicy()) {
    var latencyFrames = 0; private set
    var bitExact = false; private set

    fun render(input: DoubleArray, inputBlock: Int = 256, outputBlock: Int = 1024): DoubleArray {
        val chain = DspChain()
        chain.engine.applySettings(settings)
        impulse?.let { chain.engine.setImpulse(it, settings.audio.dspConvMakeupDb) }
        chain.configure(ChainFormat(sourceRate, outputRate, PcmEncoding.FLOAT_64_LE, policy = policy))
        val deadline = System.nanoTime() + 60_000_000_000L
        while (chain.engine.preparationState == ConvolutionPreparationState.PREPARING) { check(System.nanoTime() < deadline); Thread.sleep(1) }
        check(chain.engine.preparationState != ConvolutionPreparationState.FAILED) { chain.engine.preparationFailure ?: "" }
        var output = DoubleArray(input.size * 2 + 65_536); var size = 0
        val part = DoubleArray(outputBlock * 2)
        fun drain() {
            while (true) {
                val count = chain.readOutput(part, 0, outputBlock)
                if (count == 0) return
                if (size + count * 2 > output.size) output = output.copyOf(output.size * 2)
                part.copyInto(output, size, 0, count * 2); size += count * 2
            }
        }
        var position = 0
        while (position < input.size / 2) {
            val taken = chain.queueInput(input, position, minOf(inputBlock, input.size / 2 - position))
            position += taken
            drain()
            check(taken > 0 || System.nanoTime() < deadline) { "The chain takes no more input" }
        }
        val report = chain.report()
        latencyFrames = report.latencyFrames; bitExact = report.bitExact
        chain.queueEndOfStream()
        while (!chain.isEnded) { drain(); check(System.nanoTime() < deadline) { "The chain never ends" } }
        return output.copyOf(size)
    }
}
