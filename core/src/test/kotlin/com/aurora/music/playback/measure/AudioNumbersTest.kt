package com.aurora.music.playback.measure

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackMultiband
import com.aurora.music.data.RackNodeKind
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.dsd.DsdContainer
import com.aurora.music.playback.dsd.DsdFormat
import com.aurora.music.playback.dsd.DsdPcmDecoder
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.NoiseShapedDither
import com.aurora.music.playback.engine.PcmBoundary
import com.aurora.music.playback.engine.PcmDither
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.TpdfDither
import com.aurora.music.playback.measure.AudioMeasure.FRAMES
import com.aurora.music.playback.measure.AudioMeasure.db
import com.aurora.music.playback.measure.AudioMeasure.ratio
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max

// every number is an error in dB, so lower is better. AURORA_WRITE_NUMBERS=1 writes the measured ones down
class AudioNumbersTest {
    private val rates = listOf(44_100, 96_000, 384_000)
    private val file = File("src/test/resources/audio-numbers.txt")
    private val measured = LinkedHashMap<String, Double>()
    private val plain = AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = false)

    @Test fun noNumberGetsWorse() {
        for (rate in rates) { bypass(rate); wholeChain(rate); equalizer(rate); saturation(rate); limiter(rate) }
        crossfeed(); multiband(); resampler(); dither(); dsd()
        val lines = measured.map { (name, value) -> String.format(Locale.ROOT, "%.2f\t%s", value, name) }
        File("build/reports").mkdirs()
        File("build/reports/audio-numbers.txt").writeText(lines.joinToString("\n", postfix = "\n"))
        if (System.getenv("AURORA_WRITE_NUMBERS") == "1") { file.writeText(lines.joinToString("\n", postfix = "\n")); return }
        val written = file.readLines().filter { it.isNotBlank() }.associate { it.substringAfter('\t') to it.substringBefore('\t').toDouble() }
        assertEquals("AURORA_WRITE_NUMBERS=1 writes down new or removed numbers", written.keys, measured.keys)
        val worse = measured.filter { (name, value) -> value > written.getValue(name) + slack(written.getValue(name)) }
        assertTrue(worse.entries.joinToString("\n", "Worse than written down:\n") { (name, value) ->
            String.format(Locale.ROOT, "%s: %.2f dB, was %.2f dB", name, value, written.getValue(name)) }, worse.isEmpty())
    }

    private fun slack(value: Double) = max(.05, abs(value) * .005)
    private fun put(name: String, value: Double) { assertTrue(name, value.isFinite()); check(measured.put(name, value) == null) { name } }
    private fun name(rate: Int) = "${rate / 1000.0}k".replace(".0k", "k")

    private fun play(audio: AudioPrefs, rate: Int, input: DoubleArray, outputRate: Int = rate, rack: ProcessingRack? = null) =
        AudioMeasure.left(ChainRender(DspChainSettings(audio, rack = rack), rate, outputRate).render(input))

    private fun tone(audio: AudioPrefs, rate: Int, frequency: Double, level: Double, outputRate: Int = rate, rack: ProcessingRack? = null): AudioMeasure.Tone {
        val f = AudioMeasure.fitting(frequency, outputRate)
        val x = AudioMeasure.tone(f, rate, ((FRAMES * 1.25 / outputRate + .8) * rate).toInt(), ratio(level))
        // the end is left out, a filter runs into silence there
        val y = play(audio, rate, AudioMeasure.stereo(x), outputRate, rack)
        return AudioMeasure.analyze(y.copyOf((x.size.toLong() * outputRate / rate).toInt() - FRAMES / 8), f, outputRate)
    }

    private fun bypass(rate: Int) {
        val input = AudioMeasure.stereo(AudioMeasure.tone(997.0, rate, 9_001, .7), AudioMeasure.tone(12_345.0, rate, 9_001, .3))
        val run = ChainRender(DspChainSettings(), rate)
        assertArrayEquals(input, run.render(input, 77, 131), 0.0)
        assertTrue(run.bitExact)
    }

    private fun wholeChain(rate: Int) {
        val full = plain.copy(dspPreampDb = -6f, dspGraphicBands = listOf(4f, 2f, 0f, -2f, -3f, 0f, 1f, 3f, 5f, 2f), dspWidth = 1.2f, dspCrossfeed = .3f,
            dspTrimLeftDb = -1f, dspDelayRightMs = .5f, dspLimiterEnabled = true, dspLimiterCeilingDb = -.3f)
        for (f in listOf(60.0, 1_000.0, 10_000.0)) put("${name(rate)} whole chain, thd+n of a ${f.toInt()} Hz tone at -12 dB", db(tone(full, rate, f, -12.0).thdN))
        val quiet = play(full, rate, DoubleArray(rate)).let(AudioMeasure::rms)
        put("${name(rate)} whole chain, noise with silence going in", db(quiet))
    }

    private fun equalizer(rate: Int) {
        val spots = AudioMeasure.sweep(20.0, 20_000.0)
        val impulse = DoubleArray(rate / 8).also { it[0] = 1.0 }
        fun sweep(audio: AudioPrefs) = AudioMeasure.response(play(audio, rate, AudioMeasure.stereo(impulse)), spots, rate)
        put("${name(rate)} flat chain, worst error 20 Hz-20 kHz", sweep(plain).maxOf(::abs))
        for ((f, gain, q) in listOf(Triple(1_000.0, 6.0, 1.0), Triple(16_000.0, 6.0, 1.0))) {
            val heard = sweep(plain.copy(dspParametric = listOf(ParamBand(f.toFloat(), gain.toFloat(), q.toFloat()))))
            put("${name(rate)} +6 dB bell at ${f.toInt()} Hz, worst error against the analog curve", spots.indices.maxOf { abs(heard[it] - analogBell(spots[it], f, gain, q)) })
        }
    }

    private fun analogBell(at: Double, f: Double, gain: Double, q: Double): Double {
        val a = ratio(gain / 2); val x = at / f
        return 20 * log10(hypot(1 - x * x, x * a / q) / hypot(1 - x * x, x / (a * q)))
    }

    private fun saturation(rate: Int) {
        val quiet = play(plain.copy(dspSaturation = .5f), rate, DoubleArray(rate / 2)).maxOf(::abs)
        put("${name(rate)} saturation at half, what silence turns into", db(quiet))
        put("${name(rate)} saturation at half, strongest alias of a 7 kHz tone at -6 dB", db(tone(plain.copy(dspSaturation = .5f), rate, 7_000.0, -6.0).alias))
    }

    private fun limiter(rate: Int) {
        val audio = plain.copy(dspLimiterEnabled = true, dspLimiterCeilingDb = -.3f)
        fun over(x: DoubleArray) = db(AudioMeasure.truePeak(play(audio, rate, AudioMeasure.stereo(x)), rate)) + .3
        for (level in listOf(6.0, 12.0)) {
            val x = AudioMeasure.tone(1_000.0, rate, rate / 4, ratio(level)).also { it.fill(0.0, 0, rate / 20) }
            put("${name(rate)} limiter, true peak over its ceiling with a 1 kHz tone at +${level.toInt()} dB", over(x))
        }
        val between = AudioMeasure.tone(rate / 4.0, rate, rate / 4, ratio(2.6), PI / 4)
        put("${name(rate)} limiter, true peak over its ceiling with tops between the samples", over(between))
        put("${name(rate)} limiter, thd+n of a 60 Hz tone at +6 dB", db(tone(audio, rate, 60.0, 6.0).thdN))
    }

    private fun crossfeed() {
        val gain = db(tone(plain.copy(dspCrossfeed = 1f), 44_100, 30.0, -20.0).amplitude) + 20
        put("44.1k crossfeed at full, how much louder mono bass gets", gain)
    }

    private fun multiband() {
        for (wet in listOf(1f, .5f)) {
            val node = ProcessingRackNode(UUID(0, 1).toString(), "Multiband", RackNodeKind.MULTIBAND, wet = wet, multiband = RackMultiband())
            val worst = listOf(100.0, 200.0, 1_000.0, 2_500.0, 6_000.0).maxOf { f ->
                abs(db(tone(plain, 44_100, f, -60.0, rack = ProcessingRack(enabled = true, nodes = listOf(node))).amplitude) + 60)
            }
            put("44.1k multiband at rest and ${(wet * 100).toInt()}% wet, worst level error", worst)
        }
    }

    private fun resampler() {
        for ((from, to) in listOf(44_100 to 48_000, 96_000 to 48_000, 44_100 to 384_000)) {
            val label = "${name(from)} to ${name(to)}"
            put("$label, level error at 20 kHz", abs(db(tone(AudioPrefs(dspMode = DspMode.OFF), from, 20_000.0, 0.0, to).amplitude)))
            for (f in listOf(1_000.0, 15_000.0, 20_000.0)) put("$label, thd+n of a ${f.toInt()} Hz tone", db(tone(AudioPrefs(dspMode = DspMode.OFF), from, f, 0.0, to).thdN))
        }
        val above = AudioMeasure.tone(26_000.0, 96_000, 96_000, 1.0)
        val folded = play(AudioPrefs(dspMode = DspMode.OFF), 96_000, AudioMeasure.stereo(above), 48_000)
        put("96k to 48k, what is left of a 26 kHz tone", db(AudioMeasure.rms(folded.copyOfRange(8_192, 40_960)) / AudioMeasure.rms(above)))
    }

    private fun dither() {
        val frames = 1 shl 17
        for ((rate, encoding) in listOf(44_100 to PcmEncoding.SIGNED_16_LE, 96_000 to PcmEncoding.SIGNED_16_LE, 44_100 to PcmEncoding.SIGNED_24_LE)) {
            val format = AudioStreamFormat(rate, ChannelLayout.STEREO)
            val source = AudioMeasure.tone(1_000.0, rate, frames, ratio(-90.0))
            for ((label, dither) in listOf<Pair<String, PcmDither>>("tpdf" to TpdfDither(), "shaped" to NoiseShapedDither())) {
                val bytes = ByteBuffer.allocate(frames * 2 * encoding.bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)
                val back = DoubleArray(frames * 2)
                val block = AudioBlock(format, 1_024)
                for (start in 0 until frames step 1_024) {
                    block.begin(1_024)
                    for (i in 0 until 2_048) block.samples[i] = source[start + i / 2]
                    PcmBoundary.encode(block, encoding, bytes, dither)
                }
                bytes.flip()
                for (start in 0 until frames step 1_024) { block.begin(1_024); PcmBoundary.decode(bytes, encoding, block); block.samples.copyInto(back, start * 2) }
                val noise = AudioMeasure.left(back).let { x -> DoubleArray(frames) { x[it] - source[it] } }
                val which = "${name(rate)} ${encoding.integerBits} bit, $label dither"
                put("$which noise", db(AudioMeasure.rms(noise)))
                put("$which noise, a weighted", db(AudioMeasure.aWeighted(noise, rate)))
            }
        }
    }

    private fun dsd() {
        val rate = 2_822_400
        val taps = DsdPcmDecoder.coefficientsFor(DsdFormat(DsdContainer.DSF, rate, 2, rate * 8L, 0, rate * 2L))
        val levels = AudioMeasure.response(taps, listOf(20_000.0, 30_000.0, 88_200.0, 156_400.0), rate)
        put("dsd64 filter, level error at 20 kHz", abs(levels[0])); put("dsd64 filter, level error at 30 kHz", abs(levels[1]))
        put("dsd64 filter, what is left at 88.2 kHz", levels[2]); put("dsd64 filter, what is left at 156.4 kHz", levels[3])
    }
}
