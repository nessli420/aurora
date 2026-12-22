package com.aurora.music.desktop.audio.mix

import com.aurora.music.desktop.audio.FakeBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.wavBytes
import com.aurora.music.desktop.audio.eventually
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.mix.AutoMixPlanner
import com.aurora.music.mix.MixAnalysis
import com.aurora.music.mix.MixAnalyzer
import com.aurora.music.mix.MixController
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** Songs from their files through the analyzer, the planner and the player, to what is heard. */
class AutoMixBeatsTest {
    @get:Rule val temp = TemporaryFolder()

    /** A click on every beat, the first one [lead] seconds in, on one side only so that two songs can be told apart. */
    private fun clicks(id: String, bpm: Double, lead: Double, side: Int, seconds: Int = 48, rate: Int = 44_100): Song {
        val file = temp.newFile("$id.wav")
        val beat = 60.0 / bpm
        file.writeBytes(wavBytes(rate, 2, 16, rate * seconds) { frame, channel ->
            val since = (frame.toDouble() / rate - lead).let { if (it < 0) 9.0 else it % beat }
            if (channel != side) 0 else (sin(2 * PI * 900 * since) * exp(-since * 90) * 0.8 * 32_767).toInt()
        })
        return Song(id, "Clicks $id", "Aurora", "", "", seconds, streamUrl = desktopFileUri(file.path))
    }

    private fun analyzed(vararg songs: Song): Map<String, MixAnalysis> {
        val analyzer = MixAnalyzer(temp.newFolder(), { ResolvedStream(it.streamUrl) })
        return runBlocking { songs.associate { it.id to analyzer.analyze("acct", it) {} } }
    }

    /** How far the clicks of the two songs are apart on each beat they share, in milliseconds. */
    private fun apart(first: Song, second: Song): List<Double> {
        val project = AutoMixPlanner.plan("Beats", listOf(first, second), analyzed(first, second))
        val next = project.clips[1]
        assertTrue(next.transitionNote, next.transitionNote.contains("beats"))
        val backend = FakeBackend()
        val bus = MixController()
        DesktopMixPlayer(project, bus, { ResolvedStream(it.streamUrl) }, backend, { null }, next.startSec - 1f, MixSound(), { 1.0 }, {}).use {
            it.play()
            eventually(20_000) { bus.state.value.positionSec >= project.clips[0].endSec + 0.5f }
        }
        val heard = backend.last.heardFloats()
        val from = 48_000
        val until = from + (next.fadeInSec * 48_000).toInt()
        fun hits(side: Int): List<Int> {
            val found = mutableListOf<Int>()
            var at = from
            while (at < until && at * 2 + side < heard.size) {
                if (abs(heard[at * 2 + side]) > 0.002f) { found += at; at += 9_600 } else at++
            }
            return found
        }
        val outgoing = hits(0)
        val incoming = hits(1)
        // each song is silent at its end of the fade, so only the stretch where both are heard counts
        val both = maxOf(outgoing.first(), incoming.first()) - 9_600..minOf(outgoing.last(), incoming.last()) + 9_600
        val (fewer, more) = listOf(outgoing, incoming).map { side -> side.filter { it in both } }.sortedBy { it.size }
        assertTrue("$outgoing and $incoming", fewer.size >= 5)
        return fewer.map { hit -> more.minOf { abs(it - hit) } / 48.0 }
    }

    @Test fun theBeatsOfTwoSongsMeetThroughTheWholeTransition() {
        for ((a, b) in listOf(124.0 to 124.0, 110.0 to 112.0, 128.0 to 123.5, 93.3 to 95.0, 174.0 to 172.0)) {
            val far = apart(clicks("$a-out", a, 0.37, 0), clicks("$b-in", b, 0.81, 1))
            assertTrue("$a into $b: ${far.map { it.toInt() }} ms apart", far.max() < 20)
        }
    }

    @Test fun aSongAtHalfThePaceStillMeetsTheBeat() {
        val far = apart(clicks("fast", 140.0, 0.2, 0), clicks("slow", 71.0, 0.55, 1))
        assertTrue("${far.map { it.toInt() }} ms apart", far.max() < 20)
    }

    @Test fun aSongThatBeginsWithItsFirstBeatMeetsTheBeat() {
        val far = apart(clicks("out", 124.0, 0.37, 0), clicks("at once", 124.0, 0.035, 1))
        assertTrue("${far.map { it.toInt() }} ms apart", far.max() < 20)
    }

    @Test fun theTempoIsMeasuredToAFractionOfABeat() {
        for (bpm in listOf(70.0, 87.5, 100.0, 118.0, 124.0, 128.0, 140.0, 150.0)) {
            val song = clicks("t$bpm", bpm, 0.4, 0)
            assertEquals(bpm, analyzed(song).getValue(song.id).bpm.toDouble(), 0.2)
        }
        // its slices are not exactly 20 ms long
        val song = clicks("low rate", 120.0, 0.4, 0, rate = 11_025)
        assertEquals(120.0, analyzed(song).getValue(song.id).bpm.toDouble(), 0.1)
    }
}
