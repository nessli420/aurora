package com.aurora.music.playback

import com.aurora.music.data.VisualizerPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class VisualizerControllerTest {
    private fun visualizer(prefs: VisualizerPrefs = VisualizerPrefs(), block: (VisualizerController) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(VisualizerController(scope).also { it.applyPrefs(prefs) })
        } finally {
            scope.cancel()
        }
    }

    private fun eventually(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        while (!done()) {
            assertTrue(what, System.nanoTime() < until)
            Thread.sleep(2)
        }
    }

    private fun tone(at: Int, hz: Double = 937.5) = 0.5 * sin(2 * PI * hz * at / 48_000)

    // two channels of the same tone; 937.5 hz fits a whole number of times into the 2048 samples that are looked at
    private fun toneBytes(encoding: Int, frames: Int = 4_096): ByteBuffer {
        val bytes = when (encoding) { PcmConstants.ENCODING_PCM_16BIT -> 2; PcmConstants.ENCODING_PCM_24BIT -> 3; else -> 4 }
        val buffer = ByteBuffer.allocate(frames * 2 * bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { i ->
            repeat(2) {
                val v = tone(i)
                if (encoding == PcmConstants.ENCODING_PCM_FLOAT) buffer.putFloat(v.toFloat())
                else {
                    val whole = (v * (1L shl (bytes * 8 - 1))).toLong()
                    repeat(bytes) { b -> buffer.put((whole shr (b * 8)).toByte()) }
                }
            }
        }
        buffer.flip()
        return buffer
    }

    private class Source(var playing: Boolean = true, val sample: (Int) -> Double) : VisualizerController.MonoSource {
        private var position = 0
        override fun read(out: FloatArray): Int {
            for (k in out.indices) out[k] = if (playing) sample(position + k).toFloat() else 0f
            position += 800
            return out.size
        }
        override fun sampleRate() = 48_000
        override fun active() = true
    }

    @Test fun keepsAnalysingUntilTheLastUserStops() = visualizer { visualizer ->
        visualizer.start()
        visualizer.start()
        visualizer.stop()
        assertTrue(visualizer.active)
        visualizer.stop()
        assertFalse(visualizer.active)
        visualizer.stop()
        visualizer.start()
        assertTrue(visualizer.active)
        visualizer.stop()
        assertFalse(visualizer.active)
    }

    @Test fun aWindowThatIsHiddenAndShownAgainKeepsItsScreens() = visualizer { visualizer ->
        visualizer.monoSource = Source { tone(it) }
        visualizer.start()
        eventually("nothing heard") { visualizer.frame.level > 0.1f }
        visualizer.pause(true)
        assertFalse(visualizer.active)
        Thread.sleep(100)
        assertEquals(0f, visualizer.frame.level)
        visualizer.start()
        visualizer.stop()
        assertFalse("nobody sees the window yet", visualizer.active)
        visualizer.pause(false)
        assertTrue(visualizer.active)
        eventually("the picture did not come back") { visualizer.frame.level > 0.1f }
        visualizer.stop()
        assertFalse(visualizer.active)
        visualizer.pause(true)
        visualizer.pause(false)
        assertFalse("no screen left", visualizer.active)
    }

    @Test fun hearsEveryKindOfSample() {
        for (encoding in listOf(PcmConstants.ENCODING_PCM_16BIT, PcmConstants.ENCODING_PCM_24BIT, PcmConstants.ENCODING_PCM_32BIT, PcmConstants.ENCODING_PCM_FLOAT)) {
            visualizer { visualizer ->
                visualizer.start()
                val bytes = toneBytes(encoding)
                eventually("encoding $encoding was not heard as the tone it is") {
                    visualizer.pushPcm(bytes, encoding, 2, 48_000)
                    visualizer.frame.rms in 0.34f..0.37f
                }
                assertEquals("left for the real sink", 0, bytes.position())
            }
        }
    }

    @Test fun thePictureSettlesWhenThePlayerPauses() = visualizer { visualizer ->
        visualizer.start()
        val bytes = toneBytes(PcmConstants.ENCODING_PCM_16BIT)
        eventually("nothing heard") { visualizer.pushPcm(bytes, PcmConstants.ENCODING_PCM_16BIT, 2, 48_000); visualizer.frame.bands.max() > 0.2f }
        eventually("the last moment before the pause stayed") { visualizer.frame.level == 0f && visualizer.frame.bands.max() < 0.01f }
    }

    @Test fun startsWithoutTheMomentItWasStoppedAt() = visualizer { visualizer ->
        visualizer.start()
        val bytes = toneBytes(PcmConstants.ENCODING_PCM_16BIT)
        eventually("nothing heard") { visualizer.pushPcm(bytes, PcmConstants.ENCODING_PCM_16BIT, 2, 48_000); visualizer.frame.level > 0.1f }
        visualizer.stop()
        visualizer.start()
        repeat(100) {
            assertEquals(0f, visualizer.frame.level)
            Thread.sleep(2)
        }
    }

    @Test fun aSteadyToneStandsStill() = visualizer(VisualizerPrefs(smoothing = 0f, fpsCap = 120)) { visualizer ->
        // a note that doesn't fit the window wavers by a hair, which used to drop its bar to the floor every other time
        visualizer.monoSource = Source { tone(it, 1_000.0) }
        visualizer.start()
        eventually("nothing heard") { visualizer.frame.bands.max() > 0.3f }
        val bar = visualizer.frame.bands.let { bands -> bands.indices.maxBy { bands[it] } }
        Thread.sleep(200)
        val heights = List(150) { Thread.sleep(3); visualizer.frame.bands[bar] }
        assertTrue("the bar moves between ${heights.min()} and ${heights.max()}", heights.min() > heights.max() * 0.9f)
    }

    @Test fun peakMarkersGoWhenTheyAreSwitchedOff() = visualizer { visualizer ->
        visualizer.monoSource = Source { tone(it) }
        visualizer.start()
        eventually("no peaks") { visualizer.frame.peaks.max() > 0.2f }
        visualizer.applyPrefs(VisualizerPrefs(peakHold = false))
        eventually("the markers stayed where they were") { visualizer.frame.peaks.all { it == 0f } }
        assertTrue(visualizer.frame.bands.max() > 0.2f)
    }

    @Test fun barsFallAtTheSamePaceAtEveryFrameRate() {
        fun fallMillis(fps: Int): Double {
            var took = 0.0
            visualizer(VisualizerPrefs(smoothing = 0.95f, fpsCap = fps)) { visualizer ->
                val source = Source { tone(it) }
                visualizer.monoSource = source
                visualizer.start()
                eventually("nothing heard") { visualizer.frame.bands.max() > 0.3f }
                Thread.sleep(300)
                source.playing = false
                eventually("the source still plays") { visualizer.frame.level == 0f }
                val from = visualizer.frame.bands.max()
                val at = System.nanoTime()
                eventually("the bars stay up") { visualizer.frame.bands.max() < from * 0.1f }
                took = (System.nanoTime() - at) / 1e6
            }
            return took
        }
        // smoothing of 95 % keeps a tenth after 45 pictures at 60 a second, which take 748 ms
        for (fps in listOf(30, 120)) {
            val took = ArrayList<Double>()
            // a busy computer can hold up a fall, but not every time
            while (took.size < 4 && took.none { it in 528.0..968.0 }) took += fallMillis(fps)
            assertTrue("at $fps a second the bars fell in $took ms", took.last() in 528.0..968.0)
        }
    }
}
