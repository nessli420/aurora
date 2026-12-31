package com.aurora.music.playback.loudness

import com.aurora.music.data.AudioMeasurements
import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.LoudnessSince
import com.aurora.music.data.LoudnessState
import com.aurora.music.data.SignalPath
import com.aurora.music.data.loudnessState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoudnessWatchTest {
    @Test fun itMeasuresAsLongAsOneOfThemLooksAndSurvivesATurnedPhone() = runTest {
        val watch = LoudnessWatch()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { watch.watched.collect(seen::add) }
        val first = backgroundScope.launch { watch.look() }
        val second = backgroundScope.launch { watch.look() }
        runCurrent()
        assertEquals(listOf(true), seen)
        first.cancel(); advanceTimeBy(5_000)
        assertEquals(listOf(true), seen)
        second.cancel(); advanceTimeBy(LoudnessWatch.LINGER_MS - 100)
        val turned = backgroundScope.launch { watch.look() }
        advanceTimeBy(5_000)
        assertEquals(listOf(true), seen)
        turned.cancel(); advanceTimeBy(LoudnessWatch.LINGER_MS + 100)
        assertEquals(listOf(true, false), seen)
    }

    @Test fun whatCannotBeSeenIsNotCalledWaiting() {
        val loudness = LiveLoudness(-14.0, -14.0, -14.0, 3.0, -1.0, .5, LoudnessSince.SONG, 1_000)
        fun state(after: Boolean, value: LiveLoudness?) = SignalPath(active = true,
            measurements = AudioMeasurements(null, null, true, after, false, loudness = value)).loudnessState
        assertEquals(LoudnessState.IDLE, SignalPath().loudnessState)
        assertEquals(LoudnessState.UNAVAILABLE, SignalPath(active = true).loudnessState)
        assertEquals(LoudnessState.WAITING, SignalPath(active = true, opening = true).loudnessState)
        assertEquals(LoudnessState.UNAVAILABLE, state(after = false, null))
        assertEquals(LoudnessState.WAITING, state(after = true, null))
        assertEquals(LoudnessState.LIVE, state(after = false, loudness))
    }
}
