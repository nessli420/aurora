package com.aurora.music.playback.measure

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ParamBand
import com.aurora.music.data.PlaybackPathKind
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqChannel
import com.aurora.music.data.RackEqPhase
import com.aurora.music.data.RackModulation
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.RackSpace
import com.aurora.music.data.RackTone
import com.aurora.music.data.RackUtility
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalFormat
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalPathFacts
import com.aurora.music.data.SignalStage
import com.aurora.music.data.buildSignalPath
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.engine.DitherChoice
import com.aurora.music.playback.engine.OutputRateMode
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.measure.AudioMeasure.ratio
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sin

class SoundSelfTestTest {
    private val off = AudioPrefs(dspMode = DspMode.OFF)
    private val plain = AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = false)

    // the limit is far away, a busy build machine must not leave numbers out
    private fun test(setup: SoundTestSetup) = runBlocking { SoundSelfTest.run(setup, 600.0) }
    private fun setup(audio: AudioPrefs = plain, rack: ProcessingRack? = null, rate: Int = 44_100) = SoundTestSetup(DspChainSettings(audio, rack = rack), rate)
    private fun stage(kind: RackNodeKind, change: ProcessingRackNode.() -> ProcessingRackNode = { this }) =
        ProcessingRack(enabled = true, nodes = listOf(ProcessingRackNode(UUID(0, 1).toString(), kind.name, kind).change()))
    private fun <T> Measured<T>.value(): T = (this as Measured.Value).value
    private fun Measured<*>.why() = (this as? Measured.Missing)?.why
    private fun analogBell(at: Double, f: Double, gain: Double, q: Double): Double {
        val a = ratio(gain / 2); val x = at / f
        return 20 * log10(hypot(1 - x * x, x * a / q) / hypot(1 - x * x, x / (a * q)))
    }

    @Test fun anEqualizerBandShowsUpWhereItIs() {
        for (rate in listOf(44_100, 192_000)) {
            val result = test(setup(plain.copy(dspPreampDb = -6f, dspParametric = listOf(ParamBand(100f, 6f, 1f), ParamBand(1_000f, -3f, 4f))), rate = rate))
            val curve = result.response.value(); val gain = result.gain.value()
            val at1k = analogBell(1_000.0, 100.0, 6.0, 1.0) - 3
            assertEquals(at1k - 6, gain.leftDb, .01); assertEquals(gain.leftDb, gain.rightDb, 1e-9)
            for (i in curve.frequencies.indices) if (curve.frequencies[i] < 4_000) {
                val f = curve.frequencies[i]
                assertEquals("$rate, $f Hz", analogBell(f, 100.0, 6.0, 1.0) + analogBell(f, 1_000.0, -3.0, 4.0) - at1k, curve.left!![i], .05)
            }
            assertTrue(curve.alike)
        }
    }

    @Test fun eachSideHasItsOwnCurve() {
        val band = ProcessingRackNode(UUID(0, 1).toString(), "EQ", RackNodeKind.EQ, audio = AudioPrefs(dspParametric = listOf(ParamBand(3_000f, 5f, 1f))), eqChannel = RackEqChannel.LEFT)
        val trim = ProcessingRackNode(UUID(0, 2).toString(), "Balance", RackNodeKind.STEREO, audio = AudioPrefs(dspTrimRightDb = -4f))
        val result = test(setup(rack = ProcessingRack(enabled = true, nodes = listOf(band, trim))))
        val gain = result.gain.value(); val curve = result.response.value()
        assertEquals(-4.0, gain.rightDb, 1e-6)
        assertFalse(curve.alike)
        assertEquals(0.0, curve.right!!.maxOf(::abs), .01)
        assertEquals(5 - analogBell(1_000.0, 3_000.0, 5.0, 1.0), curve.left!!.max(), .05)
        val alone = test(setup(plain.copy(dspBalance = 1f)))
        assertNull(alone.response.value().left); assertEquals(0.0, alone.response.value().right!!.maxOf(::abs), .01)
    }

    // rings for seconds, but neither side is in the other
    @Test fun aBandThatRingsIsNotAMix() {
        for ((at, q) in listOf(20f to 8f, 20f to 10f, 25f to 10f)) {
            val curve = test(setup(plain.copy(dspParametric = listOf(ParamBand(at, 6f, q))))).response.value()
            for (i in curve.frequencies.indices) if (curve.frequencies[i] < 1_000)
                assertEquals("$at $q, ${curve.frequencies[i]} Hz", analogBell(curve.frequencies[i], at.toDouble(), 6.0, q.toDouble()), curve.left!![i], .05)
            assertTrue(curve.alike)
        }
    }

    // the player draws the same random numbers for both roundings, so the first noise, boosted by 6 dB, and the second add up to 3 times one
    @Test fun theSixteenBitPathRoundsTwice() {
        val one = 20 * log10(.5 / 32_768) + 10 * log10(19_980.0 / 22_050)
        val base = setup(plain.copy(dspPreampDb = 6.0206f)).copy(sourcePrecision = SamplePrecision.PCM_SIGNED_24, encoding = PcmEncoding.SIGNED_16_LE)
        assertEquals(one, test(base).noise.value().rmsDb, .3)
        assertEquals(one + 10 * log10(5.0), test(base.copy(sixteenBit = true)).noise.value().rmsDb, .3)
        // a song of 16 bits is not rounded before the effects, and nothing is rounded again behind none
        assertEquals(one, test(base.copy(sixteenBit = true, sourcePrecision = SamplePrecision.PCM_SIGNED_16)).noise.value().rmsDb, .3)
        val bare = test(setup(off).copy(sourcePrecision = SamplePrecision.PCM_SIGNED_24, encoding = PcmEncoding.SIGNED_16_LE, sixteenBit = true))
        assertEquals(one, bare.noise.value().rmsDb, .3); assertNull(bare.loudTone.value().distortionDb)
        assertEquals(listOf(SoundChange.DEPTH), bare.exact.value().changes)
    }

    @Test fun nothingOnIsExactSilentAndFlat() {
        for ((precision, encoding) in listOf(SamplePrecision.PCM_SIGNED_16 to PcmEncoding.SIGNED_16_LE, SamplePrecision.PCM_SIGNED_24 to PcmEncoding.SIGNED_24_LE,
            SamplePrecision.PCM_SIGNED_24 to PcmEncoding.FLOAT_32_LE, SamplePrecision.FLOAT_32 to PcmEncoding.FLOAT_32_LE)) {
            val result = test(setup(off).copy(sourcePrecision = precision, encoding = encoding, policy = OutputRatePolicy(dither = DitherChoice.TPDF)))
            assertTrue("$precision to $encoding", result.exact.value().same)
            assertTrue(result.exact.value().changes.isEmpty())
            assertTrue(result.noise.value().silent)
            assertTrue(result.response.value().highestDb < 1e-6 && result.response.value().lowestDb > -1e-6)
            assertEquals(0.0, result.gain.value().leftDb, 1e-6)
            assertEquals(-.1, result.peak.value().db, .02); assertFalse(result.peak.value().over)
            assertEquals(LeftOut.SAME_RATE, result.rate.why())
            assertEquals(0.0, result.delayMs, 0.0)
        }
    }

    @Test fun anyChangeEndsTheClaimOfExactSamples() {
        val base = setup(off).copy(encoding = PcmEncoding.SIGNED_16_LE)
        fun changes(setup: SoundTestSetup) = test(setup).exact.value().also { assertFalse(it.same) }.changes
        assertEquals(listOf(SoundChange.DEPTH), changes(base.copy(sourcePrecision = SamplePrecision.PCM_SIGNED_24)))
        assertEquals(listOf(SoundChange.VOLUME), changes(base.copy(volume = .5)))
        assertEquals(listOf(SoundChange.VOLUME), changes(base.copy(volume = .999, encoding = PcmEncoding.FLOAT_32_LE)))
        assertEquals(listOf(SoundChange.RATE), changes(base.copy(outputRate = 48_000)))
        assertEquals(listOf(SoundChange.EFFECTS), changes(base.copy(sound = DspChainSettings(plain.copy(dspPreampDb = -1f)))))
        assertEquals(LeftOut.REPLAY_GAIN, test(base.copy(sound = DspChainSettings(off, level = GainPolicy(GainPolicy.TRACK)))).exact.why())
        assertEquals(LeftOut.SILENT, test(base.copy(volume = 0.0)).exact.why())
    }

    // half a step of 16 bits is the rms of tpdf dither together with the rounding, spread evenly up to 22.05 kHz
    @Test fun ditherIsHeardInTheNoiseAndTheTones() {
        val result = test(setup(off).copy(sourcePrecision = SamplePrecision.PCM_SIGNED_24, encoding = PcmEncoding.SIGNED_16_LE))
        val expected = 20 * log10(.5 / 32_768) + 10 * log10(19_980.0 / 22_050)
        assertEquals(expected, result.noise.value().rmsDb, .3)
        assertEquals(expected + 1 + 3.01, result.loudTone.value().residueDb, .3)
        assertEquals(expected + 20 + 3.01, result.quietTone.value().residueDb, .3)
        assertEquals(-1.0, result.loudTone.value().levelDb, .01)
        assertTrue(test(setup(off)).loudTone.value().residueDb < -140)
    }

    @Test fun boostsThatClipAreReportedAndALimiterStopsThem() {
        val loud = plain.copy(dspPreampDb = 6f)
        val clipped = test(setup(loud)).peak.value()
        assertTrue(clipped.over); assertEquals(5.9, clipped.db, .02)
        val limited = test(setup(loud.copy(dspLimiterEnabled = true, dspLimiterCeilingDb = -1f)))
        assertFalse(limited.peak.value().over); assertEquals(-1.0, limited.peak.value().db, .1)
        // a narrow boost only shows with a tone that gets there
        assertEquals(5.9, test(setup(plain.copy(dspParametric = listOf(ParamBand(5_000f, 6f, 6f))))).peak.value().db, .3)
        assertTrue(test(setup(loud).copy(encoding = PcmEncoding.SIGNED_16_LE)).loudTone.value().residueDb > -20)
    }

    // twice the difference of both sides, or 1.5 against -0.5, is 6 dB more for sound that is upside down on the right
    @Test fun aBoostOfTheDifferenceIsReportedToo() {
        val wide = test(setup(plain.copy(dspWidth = 2f))).peak.value()
        assertTrue(wide.over); assertEquals(-.1 + 20 * log10(2.0), wide.db, .02)
        val matrix = test(setup(rack = stage(RackNodeKind.UTILITY) { copy(utility = RackUtility(ll = 1.0, lr = -.5, rl = -.5, rr = 1.0)) })).peak.value()
        assertEquals(-.1 + 20 * log10(1.5), matrix.db, .02)
        // on the left only
        val left = test(setup(rack = stage(RackNodeKind.UTILITY) { copy(utility = RackUtility(ll = 1.0, lr = -1.0)) })).peak.value()
        assertEquals(-.1 + 20 * log10(2.0), left.db, .02)
    }

    @Test fun thePeakIsTheOneBehindTheVolume() {
        val base = setup(plain.copy(dspPreampDb = 3f)).copy(encoding = PcmEncoding.SIGNED_24_LE)
        val quiet = test(base.copy(volume = .5)).peak.value()
        assertEquals(2.9 + 20 * log10(.5), quiet.db, .02); assertFalse(quiet.over)
        assertEquals(2.9, quiet.fullDb!!, .02); assertTrue(quiet.overAtFull)
        assertTrue(test(base.copy(volume = .9)).peak.value().over)
        // a loudness stage boosts less at full volume, so the boost of now says nothing about it
        val loudness = setup(rack = stage(RackNodeKind.LOUDNESS)).copy(encoding = PcmEncoding.SIGNED_24_LE)
        val low = test(loudness.copy(volume = .1, listening = ListeningVolume(.1))).peak.value()
        assertFalse(low.over); assertNull(low.fullDb)
    }

    // the noise of the output stays, however quiet the music is
    @Test fun noiseIsNotTakenForDistortion() {
        val base = setup(off).copy(encoding = PcmEncoding.SIGNED_16_LE)
        for (gain in listOf(.1, .01, .001)) {
            val tone = test(base.copy(volume = gain)).loudTone.value()
            assertEquals("$gain", 20 * log10(.5 / 32_768) + 10 * log10(19_980.0 / 22_050) + 3.01 - tone.levelDb, tone.residueDb, .3)
            assertNull("$gain", tone.distortionDb)
        }
        // without dither the steps themselves distort
        assertNotNull(test(base.copy(volume = .001, policy = OutputRatePolicy(dither = DitherChoice.OFF))).loudTone.value().distortionDb)
        // a sine of twice full scale: the fundamental and the whole power of what is left between -1 and 1
        val clipped = test(setup(plain.copy(dspPreampDb = 7.0206f)).copy(encoding = PcmEncoding.SIGNED_16_LE)).loudTone.value()
        val angle = asin(.5); val first = 4 / PI * (angle - sin(2 * angle) / 2 + cos(angle))
        val power = 2 / PI * (angle - sin(2 * angle) + PI / 2)
        assertEquals(20 * log10(first), clipped.levelDb, .02)
        assertEquals(10 * log10(power / (first * first / 2) - 1), clipped.distortionDb!!, .1)
    }

    @Test fun aLimiterThatAlwaysWorksHasNoCurve() {
        val result = test(setup(plain.copy(dspPreampDb = 24f, dspLimiterEnabled = true, dspLimiterCeilingDb = -6f)))
        assertEquals(LeftOut.FOLLOWS_LEVEL, result.response.why()); assertEquals(LeftOut.FOLLOWS_LEVEL, result.gain.why())
    }

    @Test fun theResamplerShowsWhatItLeaves() {
        val down = test(setup(off, rate = 96_000).copy(outputRate = 44_100)).rate.value()
        assertTrue(down.down); assertTrue("${down.leftDb}", down.leftDb in -170.0..-60.0)
        val up = test(setup(off).copy(outputRate = 96_000)).rate.value()
        assertFalse(up.down); assertTrue("${up.leftDb}", up.leftDb in -200.0..-100.0)
    }

    @Test fun theDelayIsWhatTheChainKeepsBack() {
        val bands = AudioPrefs(dspParametric = listOf(ParamBand(105f, 6f, .7f)))
        val rack = stage(RackNodeKind.EQ) { copy(audio = bands, eqPhase = RackEqPhase.LINEAR) }
        val chain = ChainRender(DspChainSettings(plain, rack = rack), 44_100).also { it.render(DoubleArray(20_000)) }
        val result = test(setup(rack = rack))
        assertTrue(chain.latencyFrames > 1_000)
        assertEquals(chain.latencyFrames / 44.1, result.delayMs, 1_024 / 44.1)
        assertEquals(6 - analogBell(1_000.0, 105.0, 6.0, .7), result.response.value().highestDb, .1)
    }

    @Test fun whatHasNoOneNumberSaysWhy() {
        fun check(why: LeftOut, setup: SoundTestSetup, tones: Boolean) {
            val result = test(setup)
            assertEquals("$why", why, result.response.why()); assertEquals("$why", why, result.gain.why())
            assertEquals("$why", why.takeUnless { tones }, result.loudTone.why()); assertEquals("$why", why.takeUnless { tones }, result.quietTone.why())
            assertNotNull(result.peak.orNull); assertNotNull(result.noise.orNull)
        }
        check(LeftOut.FOLLOWS_LEVEL, setup(plain.copy(dspCompEnabled = true)), false)
        check(LeftOut.ADDS_SOUND, setup(plain.copy(dspSaturation = .4f)), false)
        check(LeftOut.MIXES_SIDES, setup(plain.copy(dspCrossfeed = .4f)), true)
        check(LeftOut.MIXES_SIDES, setup(off).let { it.copy(sound = it.sound.copy(mono = true)) }, true)
        check(LeftOut.RINGS, setup(off).copy(reverb = ReverbPrefs(enabled = true)), false)
        check(LeftOut.FOLLOWS_VOLUME, setup(rack = stage(RackNodeKind.LOUDNESS)), true)
        check(LeftOut.RINGS, setup(rack = stage(RackNodeKind.SPACE) { copy(space = RackSpace()) }), false)
        check(LeftOut.MOVES, setup(rack = stage(RackNodeKind.MODULATION) { copy(modulation = RackModulation()) }), false)
        check(LeftOut.ADDS_SOUND, setup(rack = stage(RackNodeKind.TONE) { copy(tone = RackTone()) }), false)
        val system = test(setup(off).copy(systemEffects = true))
        for (number in listOf(system.response, system.gain, system.loudTone, system.quietTone, system.noise, system.peak, system.exact)) assertEquals(LeftOut.SYSTEM_EFFECTS, number.why())
    }

    // nothing in the settings tells how an impulse sounds, only the measurement does
    @Test fun anImpulseIsJudgedByWhatItDoes() {
        val audio = off.copy(dspConvEnabled = true)
        fun impulse(taps: FloatArray) = ImpulseResponse(taps, taps, 44_100)
        val short = test(setup(audio).copy(impulse = impulse(FloatArray(64).also { it[0] = 1f; it[1] = 1f })))
        // one plus the same a sample later is a cosine
        val curve = short.response.value().left!!; val f = short.response.value().frequencies
        fun cosine(at: Double) = 20 * log10(kotlin.math.cos(Math.PI * at / 44_100))
        for (i in f.indices) assertEquals("${f[i]}", cosine(f[i]) - cosine(1_000.0), curve[i], .02)
        val random = java.util.Random(3)
        assertEquals(LeftOut.RINGS, test(setup(audio).copy(impulse = impulse(FloatArray(88_200) { (random.nextGaussian() * .01).toFloat() }))).response.why())
    }

    @Test fun cancellingStopsSoon() = runBlocking {
        val going = CompletableDeferred<Unit>()
        var ended = false
        val job = launch(Dispatchers.Default) {
            SoundSelfTest.run(setup(plain.copy(dspParametric = listOf(ParamBand(100f, 3f, 1f))), rate = 192_000), 600.0) { going.complete(Unit) }
            ended = true
        }
        going.await()
        val asked = System.nanoTime()
        job.cancelAndJoin()
        assertTrue((System.nanoTime() - asked) / 1e9 < 1.5)
        assertFalse(ended)
    }

    @Test fun itStopsMeasuringWhenTheTimeIsUp() = runBlocking {
        val shares = ArrayList<Float>()
        val result = SoundSelfTest.run(setup(), 0.0) { shares += it }
        assertEquals(LeftOut.NO_TIME, result.response.why()); assertEquals(LeftOut.NO_TIME, result.peak.why()); assertEquals(LeftOut.NO_TIME, result.exact.why())
        assertEquals(1f, shares.last(), .001f); assertEquals(shares.sorted(), shares)
    }

    @Test fun theSetupKnowsWhetherSomethingPlays() = runBlocking {
        val directory = Files.createTempDirectory("aurora-sound-test-").toFile(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "settings.preferences_pb") }, directory, directory)
            store.setOutputRatePolicy(OutputRatePolicy(OutputRateMode.FIXED, 96_000)).getOrThrow()
            val idle = store.soundTestSetup(SignalPath())
            assertTrue(idle.assumed && !idle.unknown); assertEquals(96_000, idle.outputRate); assertEquals(PcmEncoding.FLOAT_32_LE, idle.encoding)
            val mix = store.soundTestSetup(buildSignalPath(SignalPathFacts(PlaybackPathKind.MIX)))
            assertTrue(!mix.assumed && mix.unknown)
            // the 16-bit path of android keeps the rate of the song
            val sixteen = store.soundTestSetup(SignalPath(), sixteenBit = true)
            assertEquals(44_100, sixteen.outputRate); assertEquals(PcmEncoding.SIGNED_16_LE, sixteen.encoding); assertTrue(sixteen.sixteenBit)
        } finally { scope.cancel(); directory.deleteRecursively() }
    }

    @Test fun theFormatComesFromWhatIsOpen() {
        fun path(source: SignalFormat, decoded: SignalFormat, out: SignalFormat) = SignalPath(active = true, source = SignalStage("", format = source),
            decoder = SignalStage("", format = decoded), outputStage = SignalStage("", format = out))
        val doubles = SignalFormat(96_000, 64, 2, "float PCM"); val shared = SignalFormat(48_000, 32, 2, "float PCM")
        assertNull(soundTestFormat(SignalPath())); assertNull(soundTestFormat(path(SignalFormat(), doubles, shared).copy(active = false)))
        val file = soundTestFormat(path(SignalFormat(96_000, 24, 2, "integer PCM"), doubles, shared))!!
        assertEquals(listOf(96_000, SamplePrecision.PCM_SIGNED_24, 48_000, PcmEncoding.FLOAT_32_LE), listOf(file.sourceRate, file.sourcePrecision, file.outputRate, file.encoding))
        // halved in the decoder and folded from six channels, both no longer have the depth of the file
        assertEquals(SamplePrecision.FLOAT_64, soundTestFormat(path(SignalFormat(192_000, 24, 2, "integer PCM"), doubles, shared))!!.sourcePrecision)
        assertEquals(SamplePrecision.FLOAT_64, soundTestFormat(path(SignalFormat(96_000, 24, 6, "integer PCM"), doubles, shared))!!.sourcePrecision)
        assertEquals(SamplePrecision.FLOAT_32, soundTestFormat(path(SignalFormat(96_000, null, 2, "lossy"), doubles, shared))!!.sourcePrecision)
        assertEquals(PcmEncoding.SIGNED_24_LE, soundTestFormat(path(SignalFormat(96_000, 24, 2, "integer PCM"), doubles, SignalFormat(96_000, 24, 2, "integer PCM")))!!.encoding)
    }
}
