package com.aurora.music.desktop.audio

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.ParamBand
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.playback.measure.AudioMeasure
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Songs that play higher, lower, faster or slower than they are. */
class PitchPlaybackTest {
    private val tracks = Tracks()
    private val engines = mutableListOf<PlaybackEngine>()

    @After fun tearDown() {
        engines.forEach { it.close() }
        tracks.close()
    }

    private fun engine(backend: OutputBackend, config: EngineConfig = EngineConfig()) =
        DesktopPlaybackEngine(backend, config = config, random = Random(11), times = ABRUPT).also { engines += it }

    private fun tone(name: String, hertz: Double, rate: Int = 48_000, seconds: Double = 4.0, level: Int = 12_000): File =
        tracks.wav(name, rate, 16, (rate * seconds).toInt()) { frame, _ -> (sin(2 * PI * hertz * frame / rate) * level).roundToInt() }

    private fun flat(name: String, level: Int, rate: Int = 48_000, seconds: Double = 2.0) = tracks.wav(name, rate, 16, (rate * seconds).toInt()) { _, _ -> level }

    private fun play(engine: PlaybackEngine, vararg songs: File): EngineState = EventLog(engine).use { log ->
        engine.setQueue(songs.map { tracks.song(it) })
        log.await(60_000) { EngineEvent.Ended in it }
        assertTrue(log.all<EngineEvent.Failed>().isEmpty())
        engine.await { it.phase == EnginePhase.ENDED }
    }

    private fun left(backend: FakeBackend) = heard(backend).let { all -> DoubleArray(all.size) { all[it].toDouble() } }
    private fun middle(x: DoubleArray) = x.copyOfRange(x.size / 5, x.size - x.size / 5)
    private fun hertz(x: DoubleArray, rate: Int = 48_000) = middle(x).let { m -> (1 until m.size).count { m[it - 1] < 0 && m[it] >= 0 } * rate.toDouble() / m.size }
    private fun db(x: DoubleArray, level: Double = 12_000 / 32_768.0 / 2.0.pow(0.5)) = AudioMeasure.db(AudioMeasure.rms(middle(x)) / level)

    @Test fun aPitchMovesTheToneAndNotTheTime() {
        val file = tone("tone", 440.0)
        for ((speed, pitch) in listOf(1f to 3, 1f to -6, 1.5f to 3, 2f to -6, 0.5f to 6)) {
            val backend = FakeBackend()
            val engine = engine(backend)
            engine.setKeepPitch(true)
            engine.setSpeed(speed, pitch)
            val ended = play(engine, file)
            val heard = left(backend)
            val name = "$speed with $pitch"
            assertEquals(name, 192_000 / speed.toDouble(), heard.size.toDouble(), 64.0)
            assertEquals(name, 440 * 2.0.pow(pitch / 12.0), hertz(heard), 3.0)
            assertEquals(name, 0.0, db(heard), 0.2)
            assertEquals(name, 4_000.0, ended.positionMs.toDouble(), 3.0)
            assertEquals(speed to pitch, ended.speed to ended.pitch)
            assertEquals(ResamplerQuality.HIGH, ended.processing.stage?.quality)
            assertFalse("the song's rate is the output's", ended.processing.resampling)
        }
    }

    @Test fun anEqualizerStaysAtItsFrequencyAtEverySpeed() {
        for ((keep, hertz) in listOf(true to 100.0, false to 50.0)) {
            fun level(boost: Float): Double {
                val backend = FakeBackend()
                val engine = engine(backend)
                engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = false, dspParametric = listOf(ParamBand(freqHz = 100f, gainDb = boost, q = 4f)))))
                engine.setKeepPitch(keep)
                engine.setSpeed(2f)
                play(engine, tone("low$keep$boost", hertz, level = 6_000, seconds = 6.0))
                return left(backend).also { assertEquals(100.0, hertz(it), 2.0) }.let { db(it) }
            }
            assertEquals("keep $keep", 6.0, level(6f) - level(0f), 0.3)
        }
    }

    @Test fun aLowRateFileKeepsItsTrebleAtTwiceTheSpeed() {
        val file = tone("speech", 9_000.0, rate = 22_050)
        for ((speed, rate) in listOf(1.5f to 44_100, 2f to 44_100)) {
            val backend = FakeBackend()
            val engine = engine(backend)
            engine.setSpeed(speed)
            val ended = play(engine, file)
            val heard = left(backend)
            assertEquals(4 * 48_000 / speed.toDouble(), heard.size.toDouble(), 64.0)
            assertEquals(9_000.0 * speed, hertz(heard), 3.0)
            assertEquals(0.0, db(heard), 0.2)
            assertEquals(4_000.0, ended.positionMs.toDouble(), 3.0)
            assertEquals(rate, ended.processing.stage?.rate)
        }
    }

    // where the sound goes from the first level to the second, and that nothing is missing in between
    private fun change(heard: DoubleArray, expected: Double) {
        val at = heard.indices.first { heard[it] < 0 }
        // the stretcher may choose its place up to 18 ms away, and then fades for 20
        assertEquals(expected, at.toDouble(), 48_000 * 0.03)
        val quiet = heard.indices.count { it in 2_000 until heard.size - 2_000 && abs(heard[it]) < 0.15 }
        assertTrue("$quiet", quiet < 1_500)
    }

    @Test fun songsFollowEachOtherWithoutAGapAtAnySpeedAndPitch() {
        for (rate in listOf(48_000, 44_100)) for ((speed, pitch) in listOf(1.5f to 3, 1f to -3)) {
            val backend = FakeBackend()
            val engine = engine(backend)
            engine.setKeepPitch(true)
            engine.setSpeed(speed, pitch)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(tracks.song(flat("a$rate$speed", 10_000)), tracks.song(flat("b$rate$speed", -10_000, rate))))
                log.await { EngineEvent.Ended in it }
                assertEquals(2_000.0, log.transitions().last().endPositionMs!!.toDouble(), 30.0)
            }
            val heard = left(backend)
            assertEquals("$rate at $speed", 192_000 / speed.toDouble(), heard.size.toDouble(), 64.0)
            change(heard, 96_000 / speed.toDouble())
            assertEquals(2_000.0, engine.await { it.phase == EnginePhase.ENDED }.positionMs.toDouble(), 3.0)
        }
    }

    @Test fun aCrossfadeLastsAsLongAsEver() {
        val backend = FakeBackend(speed = 8.0)
        val engine = engine(backend, EngineConfig(crossfadeMs = 500))
        engine.setKeepPitch(true)
        engine.setSpeed(1.5f, 3)
        val ended = play(engine, tone("one", 440.0, seconds = 6.0), tone("two", 660.0, seconds = 6.0))
        val heard = left(backend)
        assertEquals(2 * 192_000 - 24_000.0, heard.size.toDouble(), 1_100.0)
        assertEquals(6_000.0, ended.positionMs.toDouble(), 3.0)
        assertTrue((0 until heard.size / 2_400 - 1).all { window -> AudioMeasure.rms(heard.copyOfRange(window * 2_400, (window + 1) * 2_400)) > 0.15 })
    }

    @Test fun theLimiterHoldsWhatTheStageAdds() {
        val random = Random(4)
        val loud = tracks.wav("loud", 48_000, 16, 192_000) { _, _ -> random.nextInt(-32_768, 32_768) }
        val backend = FakeBackend()
        val engine = engine(backend)
        engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspLimiterEnabled = true, dspLimiterCeilingDb = -1f)))
        engine.setKeepPitch(true)
        engine.setSpeed(0.75f, -3)
        play(engine, loud)
        val peak = left(backend).let { AudioMeasure.peak(it) }
        assertTrue("$peak", peak in 0.5..10.0.pow(-1 / 20.0) + 1e-6)
    }

    private fun slow(config: EngineConfig = EngineConfig(), test: (FakeBackend, PlaybackEngine) -> Unit) {
        val backend = FakeBackend(speed = 1.0)
        val engine = engine(backend, config)
        engine.setKeepPitch(true)
        engine.setSpeed(1f, 3)
        engine.setQueue(listOf(tracks.song(tone("long", 440.0, seconds = 30.0))))
        engine.await { it.isPlaying && it.positionMs > 200 }
        test(backend, engine)
    }

    // the filters that are built, by the ratio they are for
    private fun filters(): MutableMap<Triple<Int, Int, ResamplerQuality?>, *> {
        val kept = Class.forName("com.aurora.music.playback.engine.ResamplerKernel").getDeclaredField("kept").apply { isAccessible = true }.get(null)
        @Suppress("UNCHECKED_CAST") return kept as MutableMap<Triple<Int, Int, ResamplerQuality?>, *>
    }

    @Test fun theFilterOfTheNextSongIsBuiltBeforeItsTurn() {
        val kept = filters()
        synchronized(kept) { kept.clear() }
        fun waitFor(up: Int, down: Int) = eventually { synchronized(kept) { Triple(up, down, ResamplerQuality.HIGH) in kept.keys } }
        val engine = engine(FakeBackend(speed = 1.0))
        engine.setKeepPitch(true)
        engine.setSpeed(1f, 3)
        val first = tracks.song(tone("first", 440.0, rate = 44_100, seconds = 18.0))
        engine.setQueue(listOf(first, tracks.song(tone("low", 440.0, rate = 22_050))))
        waitFor(1_280, 761)
        engine.setSpeed(1f, 5)
        waitFor(2_560, 1_709)
        assertEquals(first.id, engine.state.value.current?.song?.id)
        assertTrue(engine.state.value.positionMs < 15_000)
    }

    @Test fun matchingThePitchTakesASetPitchAwayAtOnce() = slow { backend, engine ->
        assertNotNull(engine.state.value.processing.stage)
        engine.setKeepPitch(false)
        engine.await { !it.keepPitch && it.isPlaying && it.processing.stage == null }
        val from = backend.last.heardFrames().toInt()
        eventually { backend.last.heardFrames() > from + 24_000 }
        assertEquals(440.0, hertz(left(backend).let { it.copyOfRange(it.size - 20_000, it.size) }), 6.0)
        assertEquals("the pitch waits for its switch", 3, engine.state.value.pitch)
        assertEquals(Pace.NONE, engine.state.value.pace)
        // and a change of what has no effect goes unheard
        val flushes = backend.last.flushes
        engine.setSpeed(1f, 5)
        engine.await { it.pitch == 5 && it.isPlaying }
        assertEquals(flushes, backend.last.flushes)
        engine.setKeepPitch(true)
        engine.await { it.isPlaying && it.processing.stage != null }
    }

    @Test fun speedAndPitchTogetherAreOneRestart() = slow { backend, engine ->
        fun flushes(speed: Float, pitch: Int): Int {
            val before = backend.last.flushes
            engine.setSpeed(speed, pitch)
            engine.await { it.speed == speed && it.pitch == pitch && it.isPlaying }
            return backend.last.flushes - before
        }
        val one = flushes(1.25f, 3)
        assertTrue(one > 0)
        assertEquals(one, flushes(1.5f, -2))
        assertEquals(one, flushes(1f, 0))
        assertNull(engine.state.value.processing.stage)
    }

    @Test fun anotherFilterTakesEffectInTheStageToo() = slow { _, engine ->
        assertEquals(ResamplerQuality.HIGH, engine.state.value.processing.stage?.quality)
        engine.configure(engine.config.copy(outputRatePolicy = OutputRatePolicy(resampler = ResamplerQuality.MINIMUM_PHASE)))
        engine.await { it.isPlaying && it.processing.stage?.quality == ResamplerQuality.MINIMUM_PHASE }
        val path = engine.signalPath()
        assertTrue(path.resampling.detail, ResamplerQuality.MINIMUM_PHASE.label in path.resampling.detail)
        assertFalse("Following source rate" in path.resampling.detail)
    }

    @Test fun onlyAPitchThatIsHeardTakesBitPerfectAway() {
        val file = flat("bits", 1_234)
        for ((keep, perfect) in listOf(true to false, false to true)) {
            val backend = FakeBackend(exclusive = setOf(48_000 to OutputEncoding.S16))
            val engine = engine(backend)
            engine.setOutput(null, exclusive = true)
            engine.setKeepPitch(keep)
            engine.setSpeed(1f, 2)
            val ended = play(engine, file)
            assertEquals("keep $keep", perfect, ended.processing.bitPerfect)
            assertEquals(perfect, ended.pace == Pace.NONE)
        }
    }
}
