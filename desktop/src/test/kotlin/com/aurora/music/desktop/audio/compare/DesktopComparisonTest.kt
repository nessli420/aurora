package com.aurora.music.desktop.audio.compare

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.appliedAudio
import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.compare.ComparisonException
import com.aurora.music.playback.compare.ComparisonProblem
import com.aurora.music.playback.compare.ComparisonSide
import com.aurora.music.playback.compare.ComparisonSides
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ResamplerQuality
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DesktopComparisonTest {
    @get:Rule val temp = TemporaryFolder()

    private fun preset(name: String, kind: RackNodeKind, node: AudioPrefs = AudioPrefs()) = ProcessingPreset(java.util.UUID.randomUUID().toString(), name,
        createdAtMs = 1, audio = AudioPrefs(), playback = ProcessingPlaybackPrefs(),
        rack = ProcessingRack(enabled = true, nodes = listOf(ProcessingRackNode(java.util.UUID.randomUUID().toString(), name, kind, audio = node))))

    private fun sides(a: ProcessingPreset, b: ProcessingPreset): ComparisonSides {
        fun side(preset: ProcessingPreset) = ComparisonSide(DspChainSettings(preset.appliedAudio, rack = preset.rack), preset.playback.outputRatePolicy)
        return ComparisonSides(side(a), side(b))
    }

    private fun source(): ResolvedStream {
        val rate = 44_100
        val file = temp.newFile("selection.wav")
        file.writeBytes(wavBytes(rate, 2, 16, rate * 20) { frame, channel ->
            val t = frame.toDouble() / rate
            ((sin(2 * PI * 220 * t) * 0.5 + sin(2 * PI * 330 * t + channel) * 0.3) * 20_000).toInt()
        })
        return ResolvedStream(desktopFileUri(file.path))
    }

    @Test fun rendersBothPresetsAtTheOutputRateAndLevelMatchesThem() = runBlocking {
        val audio = ComparisonRenderer.prepare(source(), 3, sides(preset("plain", RackNodeKind.GAIN), preset("warm", RackNodeKind.SATURATION, AudioPrefs(dspSaturation = 0.8f))), 48_000)
        assertEquals(48_000, audio.rate)
        assertTrue("frames ${audio.frames}", audio.frames in 48_000 * 14..48_000 * 16)
        assertTrue("residual ${audio.levels}", abs(audio.levels.residualDb) < 0.2)
        assertFalse("identical renders", audio.a.contentEquals(audio.b))
    }

    @Test fun theSongIsReadFromJustBeforeTheSelection() = runBlocking {
        val told = ArrayList<Float>()
        val late = ComparisonRenderer.decode(source(), 3, 48_000) { told += it }
        assertEquals(44_100, late.rate); assertEquals(44_100 * 2, late.warmupFrames); assertEquals(44_100 * 17 * 2, late.samples.size)
        assertEquals(1f, told.last(), 0f)
    }

    @Test fun aSongThatEndsTooSoonSaysSo() = runBlocking {
        val failure = runCatching { ComparisonRenderer.decode(source(), 30, 48_000) }.exceptionOrNull()
        assertEquals("$failure", ComparisonProblem.SHORT, (failure as? ComparisonException)?.problem)
    }

    @Test fun eachPresetIsConvertedWithItsOwnFilter() = runBlocking {
        val source = source()
        fun filtered(quality: ResamplerQuality) = preset("plain", RackNodeKind.GAIN)
            .copy(playback = ProcessingPlaybackPrefs(outputRatePolicy = OutputRatePolicy(resampler = quality)))
        val same = ComparisonRenderer.prepare(source, 0, sides(filtered(ResamplerQuality.STANDARD), filtered(ResamplerQuality.STANDARD)), 48_000)
        assertTrue(same.a.contentEquals(same.b))
        val audio = ComparisonRenderer.prepare(source, 0, sides(filtered(ResamplerQuality.STANDARD), filtered(ResamplerQuality.MINIMUM_PHASE)), 48_000)
        assertFalse("both have the same filter", audio.a.contentEquals(audio.b))
        assertTrue("the first one is not standard", audio.a.indices.all { abs(audio.a[it] - same.a[it]) < 0.001f })
    }

    @Test fun thePlayersVolumeAppliesFromTheFirstSampleOn() = runBlocking {
        val audio = ComparisonRenderer.prepare(source(), 0, sides(preset("plain", RackNodeKind.GAIN), preset("warm", RackNodeKind.SATURATION, AudioPrefs(dspSaturation = 0.8f))), 48_000)
        fun heard(gain: () -> Float): FloatArray {
            val backend = FakeBackend(speed = 4.0)
            val playback = ComparisonPlayback(backend, null, audio, gain) { }
            playback.start()
            eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 24_000 }
            playback.close()
            return backend.last.heardFloats().copyOf(48_000)
        }
        val full = heard { 1f }
        assertTrue(full.maxOf { abs(it) } > 0.1f)
        val quiet = heard { 0.125f }
        full.indices.forEach { assertEquals(full[it] * 0.125f, quiet[it], 0.00001f) }
        assertTrue(heard { 0f }.all { it == 0f })
        // the slider is heard while the comparison plays
        var gain = 1f
        val backend = FakeBackend(speed = 1.0, ringFrames = 2_048)
        val playback = ComparisonPlayback(backend, null, audio, { gain }) { }
        playback.start()
        eventually(20_000) { backend.opened.isNotEmpty() && backend.last.heardFrames() > 4_800 }
        gain = 0f
        eventually(20_000) { backend.last.heardFloats().takeLast(2_000).all { it == 0f } }
        playback.close()
    }

    @Test fun playsTheSelectionAndSwitchesBetweenRenders() = runBlocking {
        val audio = ComparisonRenderer.prepare(source(), 0, sides(preset("plain", RackNodeKind.GAIN), preset("warm", RackNodeKind.SATURATION, AudioPrefs(dspSaturation = 0.8f))), 48_000)
        val backend = FakeBackend()
        var invalidated: ComparisonProblem? = null
        val playback = ComparisonPlayback(backend, null, audio) { invalidated = it }
        playback.start()
        playback.awaitReady()
        playback.select(false)
        Thread.sleep(200)
        val closed = java.util.concurrent.CountDownLatch(1)
        playback.whenClosed { closed.countDown() }
        playback.close()
        assertTrue(closed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, backend.opened.size)
        assertEquals(48_000, backend.last.sampleRate)
        assertEquals(OutputEncoding.F32, backend.last.encoding)
        assertFalse(backend.last.exclusive)
        assertEquals(null, invalidated)
    }
}
