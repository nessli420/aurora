package com.aurora.music.playback.compare

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.ConcertPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackEqPhase
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.data.SignalStage
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.measure.ChainRender
import com.aurora.music.playback.measure.ChainStalled
import com.aurora.music.playback.measure.ListeningVolume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ComparisonRenderTest {
    private val custom = AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = false)
    private val bass = HeadphoneCorrection("Bass", ParsedEq(-3f, listOf(ParamBand(100f, 6f, 1f))), "test")

    private fun song(rate: Int = 48_000, seconds: Double = 3.0, warmup: Int = 0) = ComparisonSource(rate, DoubleArray((rate * seconds).toInt() * 2) { i ->
        val t = (i / 2).toDouble() / rate
        .2 * sin(2 * PI * (if (i % 2 == 0) 220 else 330) * t) + .1 * sin(2 * PI * 3_100 * t)
    }, warmup)
    private fun node(kind: RackNodeKind, audio: AudioPrefs = AudioPrefs(), change: ProcessingRackNode.() -> ProcessingRackNode = { this }) =
        ProcessingRackNode(UUID.randomUUID().toString(), kind.name, kind, audio = audio).change()
    private fun rack(vararg nodes: ProcessingRackNode) = ProcessingRack(enabled = true, nodes = nodes.toList())
    private fun side(audio: AudioPrefs = custom, rack: ProcessingRack? = null, resampler: ResamplerQuality = ResamplerQuality.HIGH) =
        ComparisonSide(DspChainSettings(audio, rack = rack), OutputRatePolicy(resampler = resampler))
    private fun preset(audio: AudioPrefs = custom, rack: ProcessingRack = ProcessingRack()) = ProcessingPreset(UUID.randomUUID().toString(), "Preset", createdAtMs = 1,
        audio = audio, playback = ProcessingPlaybackPrefs(), rack = rack)
    private fun problem(block: suspend () -> Unit): ComparisonProblem? = try { runBlocking { block() }; null } catch (failure: ComparisonException) { failure.problem }

    // where the second one fits best on the first one
    private fun shift(a: FloatArray, b: FloatArray): Int = (-400..400).maxBy { by ->
        (2_000 until 12_000).sumOf { a[it * 2].toDouble() * b[(it + by) * 2] }
    }

    @Test fun theOriginalIsTheSongApartFromItsLevel() = runBlocking {
        val source = song(warmup = 48_000)
        val audio = ComparisonRender.prepare(source, 48_000, ComparisonSide(), side(custom.copy(dspParametric = listOf(ParamBand(300f, 6f, 1f)))))
        assertEquals(96_000, audio.frames); assertFalse(audio.same)
        for (i in audio.a.indices) assertEquals(source.samples[96_000 + i] * audio.levels.gainA, audio.a[i].toDouble(), 1e-7)
    }

    @Test fun aSideIsWhatThePlayersChainGives() = runBlocking {
        val settings = DspChainSettings(custom.copy(dspParametric = listOf(ParamBand(300f, 6f, 1f))), rack = null, correction = bass)
        for ((from, to) in listOf(48_000 to 48_000, 44_100 to 48_000)) {
            val source = song(from); val side = ComparisonSide(settings, OutputRatePolicy())
            assertArrayEquals(ChainRender(settings, from, to).render(source.samples, tail = false), ComparisonRender.render(source, to, side), 1e-12)
        }
    }

    @Test fun bothSidesStayLinedUpAndAsLongAsTheSong() = runBlocking {
        val latent = listOf(side(custom.copy(dspLimiterEnabled = true, dspLimiterCeilingDb = -1f)),
            side(rack = rack(node(RackNodeKind.EQ, AudioPrefs(dspParametric = listOf(ParamBand(8_000f, 2f, 1f)))) { copy(eqPhase = RackEqPhase.LINEAR) })))
        for (other in latent) for (outputRate in listOf(48_000, 96_000, 44_100)) {
            val audio = ComparisonRender.prepare(song(seconds = 2.0), outputRate, ComparisonSide(), other)
            assertEquals("$outputRate", outputRate * 2.0, audio.frames.toDouble(), 2.0)
            assertEquals("$outputRate", 0, shift(audio.a, audio.b))
        }
    }

    @Test fun theLengthLeavesEnoughToHearAtEveryRate() {
        for (source in listOf(44_100, 48_000, 96_000, 176_400, 192_000, 352_800, 384_000)) for (output in listOf(source, 48_000, 192_000, 352_800, 384_000, 768_000)) for (start in listOf(0, 2, 60)) {
            val warmup = minOf(start, ComparisonLength.WARMUP_SECONDS)
            val heard = ComparisonLength.frames(source, output, warmup) / source.toDouble() - warmup
            assertTrue("$source to $output from $start: $heard", heard >= 3.999 && heard <= 15.001)
        }
        assertEquals(48_000 * 17, ComparisonLength.frames(48_000, 48_000, 2))
    }

    @Test fun highRatesPlay() = runBlocking {
        for (rate in listOf(352_800, 768_000)) assertEquals(rate, ComparisonRender.prepare(song(44_100, 1.5), rate, ComparisonSide(), side(custom.copy(dspPreampDb = -3f))).rate)
    }

    @Test fun theLoudnessIsMatchedHoweverFarTheSoundsAreApart() = runBlocking {
        val loud = side(custom.copy(dspParametric = listOf(ParamBand(200f, 12f, .7f)), dspPreampDb = 6f))
        val audio = ComparisonRender.prepare(song(), 48_000, ComparisonSide(), loud)
        assertEquals(0.0, audio.levels.residualDb, .1)
        assertTrue(audio.a.all { abs(it) < 1 } && audio.b.all { abs(it) < 1 })
    }

    @Test fun onlyADifferenceInLevelIsTheSameSound() = runBlocking {
        assertTrue(ComparisonRender.prepare(song(), 48_000, ComparisonSide(), side(custom.copy(dspPreampDb = -6f))).same)
        assertTrue(ComparisonRender.prepare(song(44_100), 48_000, ComparisonSide(), side(resampler = ResamplerQuality.MINIMUM_PHASE)).same)
        assertFalse(ComparisonRender.prepare(song(44_100), 48_000, side(), side(resampler = ResamplerQuality.MINIMUM_PHASE)).same)
        assertFalse(ComparisonRender.prepare(song(), 48_000, ComparisonSide(), side(custom.copy(dspParametric = listOf(ParamBand(300f, .1f, 1f))))).same)
    }

    @Test fun aMeasuredRoomIsHeardOrExplained() {
        val reverb = ReverbPrefs(enabled = true, concert = ConcertPrefs(enabled = true, roomImpulse = "hall"))
        val hall = ImpulseResponse(FloatArray(48_000) { if (it % 4_001 == 0) .5f else 0f }, FloatArray(48_000) { if (it % 3_001 == 0) .5f else 0f }, 48_000)
        fun room(impulses: Map<String, ImpulseResponse>) = ComparisonSide(reverb = reverb, impulses = impulses)
        assertEquals(ComparisonProblem.IMPULSE, problem { ComparisonRender.prepare(song(seconds = 1.5), 48_000, ComparisonSide(), room(emptyMap())) })
        val modelled = ComparisonSide(reverb = reverb.copy(concert = ConcertPrefs(enabled = true)))
        runBlocking { assertFalse(ComparisonRender.prepare(song(seconds = 1.5), 48_000, modelled, room(mapOf("hall" to hall))).same) }
    }

    @Test fun badSourcesAreNamed() {
        assertEquals(ComparisonProblem.SHORT, problem { ComparisonRender.prepare(song(seconds = .5), 48_000, ComparisonSide(), side()) })
        assertEquals(ComparisonProblem.SILENT, problem { ComparisonRender.prepare(ComparisonSource(48_000, DoubleArray(192_000), 0), 48_000, ComparisonSide(), side()) })
    }

    @Test fun progressOnlyGoesUpAndReachesTheEnd() = runBlocking {
        val told = ArrayList<Float>()
        ComparisonRender.prepare(song(), 48_000, ComparisonSide(), side()) { told += it }
        assertEquals(told.sorted(), told); assertEquals(1f, told.last(), 0f); assertTrue(told.size > 50)
    }

    @Test fun onlyStandingStillEndsThePreparation() {
        assertEquals("done", runBlocking { whileItMoves(300) { moved -> repeat(10) { delay(100); moved() }; "done" } })
        assertEquals(ComparisonProblem.SLOW, problem { whileItMoves(200) { awaitCancellation() } })
        assertEquals(ComparisonProblem.SHORT, problem { whileItMoves(200) { throw ComparisonException(ComparisonProblem.SHORT) } })
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val stopped = async(SupervisorJob()) { whileItMoves { entered.complete(Unit); awaitCancellation() } }
            entered.await(); stopped.cancel(); stopped.join()
            assertTrue(stopped.isCancelled)
        }
    }

    @Test fun aSlowChainMayTakeLongerThanTheLimitWhileItMoves() {
        fun render(stall: Double) = ChainRender(DspChainSettings(custom), 48_000, alive = { Thread.sleep(2) }, stallSeconds = stall)
        val started = System.nanoTime()
        assertEquals(96_000 * 2, render(1.0).render(song(seconds = 2.0).samples, inputBlock = 64).size)
        assertTrue("the limit wasn't reached", System.nanoTime() - started > 1_500_000_000L)
        assertThrows(ChainStalled::class.java) { render(0.0).render(song(seconds = 1.0).samples) }
    }

    @Test fun repeatedTestsOfAPairAreCountedWhicheverIsA() {
        val runs = ComparisonRuns()
        fun eq(gain: Float) = side(custom.copy(dspParametric = listOf(ParamBand(300f, gain, 1f))))
        fun pair(a: ComparisonSide, b: ComparisonSide, start: Int = 0) = runs.pair(ComparisonSides(a, b), "song", start)
        assertEquals(1, runs.finish(pair(ComparisonSide(), eq(3f))))
        assertEquals(2, runs.finish(pair(eq(3f), ComparisonSide())))
        assertEquals("other settings", 1, runs.finish(pair(ComparisonSide(), eq(4f))))
        assertEquals("another part", 1, runs.finish(pair(ComparisonSide(), eq(3f), 30)))
        val gained = ComparisonSide(DspChainSettings(custom.copy(dspParametric = listOf(ParamBand(300f, 3f, 1f)), replayGain = 1), level = GainPolicy(mode = 1)), OutputRatePolicy())
        assertEquals("the loudness of songs is left out", 3, runs.finish(pair(ComparisonSide(), gained)))
    }

    @Test fun theResultSaysHowFarGuessingGets() {
        assertEquals(12, AbxTrial.passMark(16))
        fun result(right: Int) = AbxTrial(BooleanArray(16) { true }).also { trial -> repeat(16) { trial.guess(it < right) } }.result()
        assertEquals(listOf(null, 26, 94, 478, 3855, 65536), (11..16).map { result(it).oneIn })
        assertFalse(result(11).heard); assertTrue(result(12).heard)
        assertNull(AbxTrial().also { it.guess(true); it.interrupt() }.result().oneIn)
        assertEquals(.0384, result(12).chanceIn(1)!!, 1e-4); assertEquals(.178, result(12).chanceIn(5)!!, 1e-3)
    }

    private fun withStore(block: suspend (SettingsStore) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("aurora-compare-").toFile(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try { block(SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(directory, "settings.preferences_pb") }, directory, directory)) }
        finally { scope.cancel(); directory.deleteRecursively() }
    }

    @Test fun nowAndAPresetKeepWhatHoldsForEverySongAndTheOriginalHasNothing() = withStore { store ->
        store.processingRoutes.publish(ProcessingRoute(ProcessingRouteKind.ANDROID, "android:22:a", "DAC"))
        store.setReverb(ReverbPrefs(enabled = true)); store.setHeadphoneCorrection(bass).getOrThrow(); store.setDspMode(DspMode.CUSTOM)
        val sides = store.comparisonSides(ComparisonChoice.Original, ComparisonChoice.Now, SignalPath())
        assertEquals(DspMode.OFF, sides.a.sound.audio.dspMode); assertNull(sides.a.sound.correction); assertFalse(sides.a.reverb.enabled)
        assertEquals(bass, sides.b.sound.correction); assertTrue(sides.b.reverb.enabled); assertEquals(DspMode.CUSTOM, sides.b.sound.audio.dspMode)
        // applying a preset turns its rack on, whatever mode it was saved in
        val saved = store.comparisonSides(ComparisonChoice.Saved(preset(AudioPrefs(dspMode = DspMode.OFF), rack(node(RackNodeKind.LOUDNESS)))), ComparisonChoice.Original, SignalPath()).a
        assertEquals(bass, saved.sound.correction); assertTrue(saved.reverb.enabled); assertEquals(DspMode.CUSTOM, saved.sound.audio.dspMode); assertTrue(saved.followsVolume)
        assertFalse(sides.followVolume)
    }

    @Test fun anOutputWithoutProcessingHasNoSoundOfNow() = withStore { store ->
        val exact = SignalPath(active = true, processing = SignalStage("", "processor chain bypassed"))
        assertEquals(ComparisonProblem.BYPASSED, runCatching { store.comparisonSides(ComparisonChoice.Original, ComparisonChoice.Now, exact) }.problem())
        assertTrue(store.comparisonSides(ComparisonChoice.Original, ComparisonChoice.Saved(preset()), exact).bypassed)
        assertFalse(store.comparisonSides(ComparisonChoice.Original, ComparisonChoice.Now, SignalPath()).bypassed)
    }

    @Test fun theSystemEqualizerAndAMissingImpulseAreNotLeftOutInSilence() = withStore { store ->
        val system = ComparisonChoice.Saved(preset(AudioPrefs(dspMode = DspMode.SYSTEM, bassBoost = 500)))
        assertEquals(ComparisonProblem.SYSTEM_EFFECTS, runCatching { store.comparisonSides(ComparisonChoice.Original, system, SignalPath(), systemEffects = true) }.problem())
        // the desktop has none
        store.comparisonSides(ComparisonChoice.Original, system, SignalPath())
        val gone = ComparisonChoice.Saved(preset(custom.copy(dspConvEnabled = true, dspConvIrPath = "gone.wav")).copy(irSha256 = "0".repeat(64)))
        assertEquals(ComparisonProblem.IMPULSE, runCatching { store.comparisonSides(ComparisonChoice.Original, gone, SignalPath()) }.problem())
        store.setDspMode(DspMode.CUSTOM); store.setDspConvIr("gone.wav", "Gone"); store.setDspConvEnabled(true)
        assertEquals(ComparisonProblem.IMPULSE, runCatching { store.comparisonSides(ComparisonChoice.Original, ComparisonChoice.Now, SignalPath()) }.problem())
    }
    private fun Result<*>.problem() = (exceptionOrNull() as? ComparisonException)?.problem

    @Test fun aLoudnessStageGoesByTheVolumeOfNow() = runBlocking {
        val side = side(rack = rack(node(RackNodeKind.LOUDNESS)))
        assertTrue(side.followsVolume)
        val loud = ComparisonRender.render(song(seconds = 1.5), 48_000, side, volume = ListeningVolume(1.0, 1.0))
        val quiet = ComparisonRender.render(song(seconds = 1.5), 48_000, side, volume = ListeningVolume(.05, .1))
        assertTrue(loud.indices.maxOf { abs(loud[it] - quiet[it]) } > .01)
    }
}
