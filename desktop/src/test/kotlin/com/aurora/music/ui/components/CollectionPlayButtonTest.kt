package com.aurora.music.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import com.aurora.music.R
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.UiPrefs
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playing.QueuePlayback
import com.aurora.music.ui.playing.contrast
import com.aurora.music.ui.playing.DetailPlayback
import com.aurora.music.ui.playing.rememberDetailPlayback
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.differsFrom
import com.aurora.music.ui.testing.region
import com.aurora.music.ui.theme.AccentPresets
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionPlayButtonTest {
    @Test fun playImmediatelyAfterCyclingUsesTheLatestChoiceOnThePausedPlaylist() {
        val starts = mutableListOf<CollectionShuffle>()
        var toggles = 0
        lateinit var cycle: () -> Unit
        val origin = QueueOrigin.of("playlist", "p1")
        EdtScene(240, 60) {
            AuroraTheme(UiPrefs()) {
                CompositionLocalProvider(LocalQueuePlayback provides QueuePlayback(origin, playing = false) { toggles++ }) {
                    val playback = rememberDetailPlayback("playlist", origin, Samples.songs, Samples.songs.size,
                        onPlayAll = { _, _ -> }, onShufflePlay = {},
                        onPlayPlaylist = { _, _, _, mode -> starts += mode })
                    cycle = playback.clickShuffle
                    CollectionPlayButton(playback.playButtonOrigin, playback.clickPlay, showNowPlaying = playback.playlist)
                }
            }
        }.use { scene ->
            scene.frame(100).close()
            // No intervening frame. Both taps and the play button see the same rendered controls.
            scene.input {
                cycle()
                cycle()
                scene.click(40f, 24f)
            }
            assertEquals(listOf(CollectionShuffle.SMART), starts)
            assertEquals(0, toggles)
        }
    }

    @Test fun theButtonCanBeReadInEveryAccentColour() {
        for (preset in AccentPresets) EdtScene(240, 60) {
            AuroraTheme(UiPrefs()) { CollectionPlayButton(null, {}, accent = preset.seed) }
        }.use { scene ->
            val icon = scene.frame(600).region(28, 13, 48, 33).maxOf { contrast(Color(it), preset.seed) }
            assertTrue("${preset.name} $icon", icon >= 3f)
        }
    }

    @Test fun resumingFromTheMiniPlayerDiscardsAnUnplayedDraft() {
        val origin = QueueOrigin.of("liked", "all")
        val queue = mutableStateOf(QueuePlayback(origin))
        lateinit var controls: DetailPlayback
        EdtScene(240, 60) {
            CompositionLocalProvider(LocalQueuePlayback provides queue.value) {
                controls = rememberDetailPlayback("liked", origin, Samples.songs, Samples.songs.size,
                    onPlayAll = { _, _ -> }, onShufflePlay = {}, onPlayPlaylist = { _, _, _, _ -> })
            }
        }.use { scene ->
            scene.frame(100).close()
            scene.input { controls.clickShuffle() }
            scene.frame(100).close()
            assertEquals(R.string.playlist_shuffle_on, controls.shuffleLabel)
            queue.value = queue.value.copy(playing = true, mode = CollectionShuffle.SMART)
            scene.frame(100).close()
            assertEquals(R.string.shuffle_autoplay, controls.shuffleLabel)
            queue.value = queue.value.copy(playing = false, mode = CollectionShuffle.OFF)
            scene.frame(100).close()
            assertEquals(R.string.playlist_shuffle_off, controls.shuffleLabel)
        }
    }

    @Test fun onlyThePageThatStartedTheQueuePausesAndResumesIt() {
        val events = mutableListOf<String>()
        val queue = mutableStateOf(QueuePlayback(QueueOrigin.of("playlist", "p1"), playing = true) { events += "toggle" })
        EdtScene(240, 60) {
            AuroraTheme(UiPrefs()) {
                CompositionLocalProvider(LocalQueuePlayback provides queue.value) {
                    CollectionPlayButton(QueueOrigin.of("album", "a1"), { events += "play" })
                }
            }
        }.use { scene ->
            val elsewhere = scene.frame(600)
            scene.click(40f, 24f)
            queue.value = queue.value.copy(origin = QueueOrigin.of("album", "a1"))
            val here = scene.frame(600)
            scene.click(40f, 24f)
            queue.value = queue.value.copy(playing = false)
            val paused = scene.frame(600)
            scene.click(40f, 24f)
            assertEquals(listOf("play", "toggle", "toggle"), events)
            assertTrue(here.differsFrom(elsewhere))
            assertTrue(paused.differsFrom(here))
        }
    }
}
