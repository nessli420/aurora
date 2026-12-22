package com.aurora.music.mix

import com.aurora.music.model.Song
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class AutoMixTest {
    private fun song(id: String) = Song(id, id, "Artist", "Album", "", 180, streamUrl = "file:///test.wav")
    private fun analysis(bpm: Float = 120f, rms: Float = -12f) = MixAnalysis(listOf(.4f), 180f, bpm, .85f, rms,
        List(51) { if (it == 38) 1f else 0f }, List(1800) { .3f }, .12f, .1f, 179.8f)

    @Test fun completeCollectionKeepsOrderAndRepeatedTracksWithOnlyTwoActiveLayers() {
        val songs = (0..299).map { song("${it % 7}") }
        val result = AutoMixPlanner.plan("300 tracks", songs, songs.associate { it.id to analysis() })
        assertEquals(songs.map { it.id }, result.clips.map { it.song.id })
        assertEquals(300, result.normalized().clips.size)
        assertEquals(2, AutoMixPlanner.maxLayers(result))
        result.clips.zipWithNext().forEach { (a, b) ->
            assertEquals(a.endSec - b.startSec, a.fadeOutSec, .006f)
            assertEquals(a.fadeOutSec, b.fadeInSec, .0001f)
        }
    }
    @Test fun unknownTempoDoesNotInventBeatSynchronizationAndLoudnessNeverBoosts() {
        val songs = listOf(song("a"), song("b"), song("a"))
        val result = AutoMixPlanner.plan("Fallback", songs, mapOf("a" to analysis(0f)))
        assertEquals(3, result.clips.size)
        assertTrue(result.clips.all { it.speed == 1f && it.gainDb <= 0f })
        assertTrue(result.clips[1].transitionNote.contains("unavailable"))
        assertTrue(result.clips[1].startSec < result.clips[0].endSec)
    }
    @Test fun matchingIsRestrainedAndCanBeDisabled() {
        val songs = listOf(song("a"), song("b"))
        val data = mapOf("a" to analysis(120f), "b" to analysis(124f))
        val on = AutoMixPlanner.plan("Match", songs, data)
        assertEquals(120f / 124f, on.clips[1].speed, .001f)
        assertTrue(on.clips[1].bassSwap)
        assertEquals(1f, AutoMixPlanner.plan("No matching", songs, data, false).clips[1].speed, 0f)
    }
    /** How far the outgoing and the next song are from a beat of their own where each transition starts, in beats. */
    private fun offBeat(project: MixProject, data: Map<String, MixAnalysis>) = project.clips.zipWithNext { out, next ->
        val a = data.getValue(out.song.id)
        val b = data.getValue(next.song.id)
        val outgoing = (out.cueInSec + (next.startSec.toDouble() - out.startSec) * out.speed - a.lastBeat) * a.bpm / 60
        val incoming = (next.cueInSec.toDouble() - b.beatOffset) * b.bpm / 60
        outgoing - round(outgoing) to incoming - round(incoming)
    }
    private fun apart(project: MixProject, data: Map<String, MixAnalysis>) = offBeat(project, data).single().let { (out, next) -> max(abs(out), abs(next)) }
    private fun exact(bpm: Float) = analysis(bpm).copy(lastBeat = (.12 + floor(179 * bpm / 60) * 60 / bpm).toFloat())
    @Test fun aSongAtHalfOrTwiceTheTempoIsMatchedToo() {
        val songs = listOf(song("a"), song("b"))
        for ((first, second) in listOf(140f to 71f, 64f to 126f)) {
            val data = mapOf("a" to exact(first), "b" to exact(second))
            val clip = AutoMixPlanner.plan("Half", songs, data).clips[1]
            assertEquals(if (first > second) first / 2 / second else first * 2 / second, clip.speed, .001f)
            assertTrue(clip.transitionNote, clip.transitionNote.contains("tempo matched"))
            assertTrue(apart(AutoMixPlanner.plan("Half", songs, data), data) < .01f)
        }
        val other = mapOf("a" to exact(120f), "b" to exact(90f))
        assertEquals(1f, AutoMixPlanner.plan("Other", songs, other).clips[1].speed, 0f)
    }
    @Test fun halfTheTempoFromAnEarlierVersionIsNoMatch() {
        val songs = listOf(song("a"), song("b"))
        for ((first, second) in listOf(analysis(61.2f) to analysis(125f), analysis(61.2f) to exact(125f), exact(125f) to analysis(61.2f))) {
            val clip = AutoMixPlanner.plan("Rough", songs, mapOf("a" to first, "b" to second)).clips[1]
            assertEquals("Short smooth fade · different tempos", clip.transitionNote)
            assertEquals(1f, clip.speed, 0f)
        }
        val alike = AutoMixPlanner.plan("Alike", songs, mapOf("a" to analysis(124f), "b" to exact(126f))).clips[1]
        assertEquals(124f / 126, alike.speed, .001f)
    }
    @Test fun theBeatsStillMeetAfterDaysOfMusic() {
        val random = java.util.Random(7)
        val songs = (1..3000).map { song("$it").copy(durationSec = 200 + random.nextInt(80)) }
        val data = songs.associate {
            val bpm = 120 + random.nextFloat() * 6
            val length = it.durationSec.toFloat()
            val beats = floor((length - .5) * bpm / 60)
            it.id to analysis(bpm).copy(seconds = length, audibleEnd = length, lastBeat = (.12 + beats * 60 / bpm).toFloat())
        }
        val plan = AutoMixPlanner.plan("Days", songs, data)
        assertTrue(plan.clips.all { it.bassSwap || it == plan.clips.last() })
        val apart = offBeat(plan, data).maxOf { (out, next) -> abs(out - next) }
        assertTrue("$apart beats", apart < .01)
    }
    @Test fun aTransitionCutShortStillStartsOnTheBeat() {
        val short = listOf(song("a"), song("b")).map { it.copy(durationSec = 20) }
        val data = short.associate { it.id to analysis(100f).copy(seconds = 20f, audibleEnd = 20f, lastBeat = 19.77f) }
        val plan = AutoMixPlanner.plan("Short", short, data)
        // sixteen beats would be 9.6 of the 20 seconds, and a third of them is eleven beats and a bit
        assertEquals("11 beats", plan.clips[1].transitionNote.substringBefore(" ·"))
        assertEquals(11 * .6f, plan.clips[1].fadeInSec, .001f)
        assertTrue("${apart(plan, data)}", apart(plan, data) < .01f)
    }
    @Test fun aDrummerWhoDriftsIsMetWhereTheSongEnds() {
        val songs = listOf(song("a"), song("b"))
        val data = songs.associate { it.id to analysis(120f).copy(lastBeat = 179.45f) }
        val plan = AutoMixPlanner.plan("Live", songs, data)
        assertEquals(179.45f, plan.clips[0].cueOutSec, .001f)
        assertTrue("${apart(plan, data)}", apart(plan, data) < .01f)
    }
    @Test fun arbitraryFftRoundTripsModelSizeWithoutChangingPhase() {
        val n = 7680
        val re = FloatArray(n) { (sin(2 * PI * 131 * it / n) * .3 + cos(2 * PI * 977 * it / n) * .2).toFloat() }
        val expected = re.copyOf(); val im = FloatArray(n)
        val fft = ArbitraryFft(n)
        fft.transform(re, im); fft.transform(re, im, true)
        assertTrue(re.indices.maxOf { abs(re[it] - expected[it]) } < .00001f)
        assertTrue(im.maxOf { abs(it) } < .00001f)
    }
    @Test fun spectrogramPreservesStereoAndTiming() {
        val input = Array(2) { c -> FloatArray(StemSpectrogram.FRAMES) { (sin(2 * PI * (441 + c * 310) * it / 44100) * .2).toFloat() } }
        val stft = StemSpectrogram()
        val output = stft.decode(stft.encode(input))
        for (c in 0..1) {
            val mse = (10000 until input[c].size - 10000).sumOf { (output[c][it] - input[c][it]).toDouble().pow(2) } / (input[c].size - 20000)
            assertTrue("STFT error $mse", sqrt(mse) < .001)
        }
    }
}
