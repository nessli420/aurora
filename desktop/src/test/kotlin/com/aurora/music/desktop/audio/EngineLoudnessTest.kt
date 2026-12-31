package com.aurora.music.desktop.audio

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.DspMode
import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.LoudnessSince
import com.aurora.music.data.LoudnessState
import com.aurora.music.data.loudnessState
import com.aurora.music.playback.chain.DspChainSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class EngineLoudnessTest {
    private val tracks = Tracks()
    private val engine = DesktopPlaybackEngine(FakeBackend(speed = 4.0, ringFrames = 4_800), random = Random(11), times = ABRUPT)
    private val after: LiveLoudness? get() = engine.signalPath().measurements?.loudness
    private val before: LiveLoudness? get() = engine.signalPath().measurements?.sourceLoudness

    @After fun tearDown() {
        engine.close()
        tracks.close()
    }

    // a 997 hz sine in both channels reads its peak level in lufs (bs.1770)
    private fun sine(name: String, level: Double, seconds: Int): File {
        val height = 10.0.pow(level / 20) * 32_768
        return tracks.wav(name, 48_000, 16, seconds * 48_000) { frame, _ -> (sin(2 * PI * 997 * frame / 48_000) * height).roundToInt() }
    }

    @Test fun loudnessIsOnlyMeasuredWhileSomebodyLooks() {
        engine.setQueue(listOf(tracks.song(sine("a", -12.0, 90))))
        engine.await { it.isPlaying && it.positionMs > 1_000 }
        assertNull(after)
        assertEquals(LoudnessState.WAITING, engine.signalPath().loudnessState)
        engine.watchLoudness(true)
        eventually { after?.shortTerm != null && before?.integrated != null }
        assertEquals(LoudnessState.LIVE, engine.signalPath().loudnessState)
        assertEquals(-12.0, after!!.shortTerm!!, .1)
        assertEquals(-12.0, before!!.integrated!!, .1)
        // the song had begun before anybody looked
        assertEquals(LoudnessSince.WATCH, after!!.since)
        engine.watchLoudness(false)
        assertNull(after)
        assertNull(before)
    }

    @Test fun processingShowsAfterItAndNotBefore() {
        engine.applyDsp(DspChainSettings(AudioPrefs(dspMode = DspMode.CUSTOM, dspPreampDb = -6f, dspLimiterEnabled = false)))
        engine.watchLoudness(true)
        engine.setQueue(listOf(tracks.song(sine("a", -12.0, 90))))
        eventually { after?.shortTerm != null && before?.shortTerm != null }
        assertEquals(-18.0, after!!.integrated!!, .15)
        assertEquals(-12.0, before!!.integrated!!, .1)
        assertTrue(engine.signalPath().measurements!!.volumeIncluded)
    }

    @Test fun theNextSongCountsFromItsStartAndASeekGoesOn() {
        engine.watchLoudness(true)
        engine.setQueue(listOf(tracks.song(sine("a", -30.0, 12)), tracks.song(sine("b", -12.0, 90))))
        eventually { (after?.countedMs ?: 0) > 4_000 }
        assertEquals(LoudnessSince.SONG, after!!.since)
        assertEquals(-30.0, after!!.integrated!!, .1)
        engine.await { it.current?.song?.id == "b" }
        eventually { after!!.let { it.integrated != null && it.integrated!! > -20 && it.countedMs > 1_000 } }
        // nothing of the first song is left in it: one 400 ms block of it at most would sit below the gate
        for (heard in listOf(after!!, before!!)) {
            assertEquals(-12.0, heard.integrated!!, .1)
            assertEquals(LoudnessSince.SONG, heard.since)
            assertTrue("${heard.countedMs}", heard.countedMs < 11_000)
        }
        val counted = after!!.countedMs
        engine.seekTo(60_000)
        engine.await { it.positionMs > 61_000 }
        assertTrue(after!!.countedMs in counted + 500..45_000)
        assertEquals(LoudnessSince.SONG, after!!.since)
        assertEquals(-12.0, after!!.integrated!!, .1)
        // a jump inside the wave is no peak of the song
        assertEquals(-12.0, after!!.truePeakDb!!, .3)
    }

    @Test fun aSkipInAPauseDoesNotShowTheOldSongAsTheNewOne() {
        engine.watchLoudness(true)
        engine.setQueue(listOf(tracks.song(sine("a", -30.0, 90)), tracks.song(sine("b", -12.0, 90))))
        eventually { (after?.countedMs ?: 0) > 4_000 }
        engine.pause()
        engine.await { !it.isPlaying }
        // a seek stays in the song, so what was measured of it still holds
        engine.seekTo(50_000)
        engine.await { it.positionMs >= 50_000 && it.phase == EnginePhase.READY }
        for (heard in listOf(after!!, before!!)) assertEquals(-30.0, heard.integrated!!, .1)
        engine.next()
        engine.await { it.current?.song?.id == "b" && it.source != null && it.phase == EnginePhase.READY }
        Thread.sleep(500)
        assertNull(after)
        assertNull(before)
        assertEquals(LoudnessState.WAITING, engine.signalPath().loudnessState)
        engine.play()
        eventually { after?.integrated != null && before?.integrated != null }
        for (heard in listOf(after!!, before!!)) {
            assertEquals(LoudnessSince.SONG, heard.since)
            assertEquals(-12.0, heard.integrated!!, .1)
        }
    }

    @Test fun startingOverCountsAnew() {
        engine.watchLoudness(true)
        engine.setQueue(listOf(tracks.song(sine("a", -12.0, 90))))
        eventually { (after?.countedMs ?: 0) > 6_000 }
        engine.startLoudnessOver()
        eventually { after!!.since == LoudnessSince.HAND && after!!.integrated != null }
        assertTrue(after!!.countedMs < 6_000)
        assertEquals(-12.0, after!!.integrated!!, .1)
    }
}
