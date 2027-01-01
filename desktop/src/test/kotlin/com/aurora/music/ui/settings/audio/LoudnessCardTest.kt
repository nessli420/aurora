package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurora.music.R
import com.aurora.music.data.AudioMeasurements
import com.aurora.music.data.LiveLoudness
import com.aurora.music.data.LoudnessSince
import com.aurora.music.data.SignalPath
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.appString
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.ui.screens.settings.LoudnessCard
import com.aurora.music.ui.screens.settings.WatchLoudness
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import com.aurora.music.ui.theme.AuroraTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessCardTest {
    private val measured = AudioFixtures.activePath.let {
        it.copy(measurements = it.measurements!!.copy(loudness = LiveLoudness(-13.2, -14.1, -14.6, 7.3, .4, 1.0, LoudnessSince.SONG, 83_000)))
    }

    @Test fun saysWhereItMeasuresOnlyOnceItDoesAndNeverMoves() {
        val claims = listOf(R.string.live_loudness_with_volume, R.string.live_loudness_before_volume)
        fun volume(included: Boolean) = measured.copy(measurements = measured.measurements!!.copy(volumeIncluded = included))
        val paused = volume(true).let { it.copy(measurements = it.measurements!!.copy(loudness = null, playing = false)) }
        for (scale in listOf(1f, 1.3f, 2f)) {
            var path by mutableStateOf(SignalPath(active = true, opening = true))
            var height = 0
            EdtScene(360, 2_600) {
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    AuroraTheme(UiPrefs()) { Column { Box(Modifier.onSizeChanged { height = it.height }) { LoudnessCard(path) {} } } }
                }
            }.use { scene ->
                fun claimed(shown: SignalPath): List<Int> {
                    edt { path = shown }
                    repeat(5) { scene.frame(32) }
                    val texts = scene.labels().map { it.first }
                    return claims.filter { appString(it) in texts }
                }
                assertEquals(emptyList<Int>(), claimed(path))
                val opening = height
                assertTrue(opening > 0)
                assertEquals(emptyList<Int>(), claimed(paused))
                assertEquals("$scale", opening, height)
                assertEquals(listOf(R.string.live_loudness_with_volume), claimed(volume(true)))
                assertEquals("$scale", opening, height)
                assertEquals(listOf(R.string.live_loudness_before_volume), claimed(volume(false)))
                assertEquals("$scale", opening, height)
                for (since in LoudnessSince.entries) for (playing in listOf(true, false)) {
                    claimed(volume(true).let { it.copy(measurements = it.measurements!!.copy(playing = playing, loudness = it.measurements!!.loudness!!.copy(since = since))) })
                    assertEquals("$scale $since $playing", opening, height)
                }
            }
        }
    }

    @Test fun measuresWhileItIsSeenAndStartsOverByHand() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this) }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        val watch = LoudnessWatch()
        var watched = false
        var startsOver = 0
        var path by mutableStateOf(SignalPath())
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { watch.watched.collect { watched = it } }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { watch.startsOver.collect { startsOver++ } }
        EdtScene(360, 900) {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { AuroraTheme(UiPrefs()) { WatchLoudness(watch); LoudnessCard(path, watch::startOver) } }
        }.use { scene ->
            fun until(what: String, done: () -> Boolean) {
                val end = System.currentTimeMillis() + 10_000
                while (!done()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(15); scene.frame(32) }
            }
            fun texts() = scene.labels().map { it.first }
            fun tap(text: Int) = scene.labels().first { it.first == appString(text) }.second.let { scene.click(it.x, it.y) }
            until("looks") { watched }
            assertTrue(appString(R.string.live_loudness_idle) in texts())
            edt { path = SignalPath(active = true) }
            until("cannot measure a mix") { appString(R.string.live_loudness_mix) in texts() }
            edt { path = SignalPath(active = true, measurements = AudioMeasurements(null, null, playing = true, afterAvailable = false, overlappingPlayers = false)) }
            until("cannot measure dsd that goes out untouched") { appString(R.string.live_loudness_unavailable) in texts() }
            // nothing is measured yet, so there is nothing to start over
            edt { path = AudioFixtures.activePath }
            until("waits") { appString(R.string.text_waiting_for_audio_samples_e18779) in texts() }
            tap(R.string.live_loudness_restart)
            repeat(5) { scene.frame(32) }
            assertEquals(0, startsOver)
            edt { path = measured }
            until("measures") { appString(R.string.live_loudness_song, "1:23") in texts() }
            tap(R.string.live_loudness_restart)
            until("starts over") { startsOver == 1 }
            assertFalse(appString(R.string.live_loudness_range_about) in texts())
            tap(R.string.live_loudness_explain)
            until("explains") { appString(R.string.live_loudness_range_about) in texts() }
            edt { owner.lifecycle.currentState = Lifecycle.State.CREATED }
            until("stops when nobody sees it") { !watched }
        }
        scope.cancel()
    }
}
