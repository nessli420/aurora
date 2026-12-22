package com.aurora.music.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.desktop.video.VideoPlayer
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.player.FullscreenMusicVideo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class FullscreenVideoTest {
    private fun scene(events: MutableList<String>, video: VideoPlayer) = PlayerScene("video-fullscreen", 1280, 720) {
        FullscreenMusicVideo(
            video, PlayerFixtures.playing, androidx.compose.ui.graphics.Color.Magenta,
            onAudio = { events += "audio" },
            onExit = { events += "exit" },
            onVideoQualityChange = { events += "quality $it" },
            onTogglePlay = { events += "play" },
            onPrevious = { events += "previous" },
            onNext = { events += "next" },
            onSeek = { events += "seek" },
        )
    }

    private fun missingVideo() = VideoPlayer(File("missing-clip.mp4").toURI().toString())

    @Test fun overlayButtonsReachTheirActions() {
        val events = mutableListOf<String>()
        missingVideo().use { video ->
            scene(events, video).use { scene ->
                scene.shot()
                scene.click(1238f, 38f)
                scene.click(42f, 38f)
                scene.click(640f, 360f)
                scene.frames(4, realMillis = 120)
            }
        }
        assertEquals(listOf("exit", "audio", "play"), events)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun aDragOnTheSeekBarSeeksOnce() {
        val seeks = mutableListOf<Float>()
        missingVideo().use { video ->
            AccountEnvironment().use { environment ->
                runSkikoComposeUiTest(size = Size(1280f, 720f)) {
                    setContent {
                        environment.Content {
                            FullscreenMusicVideo(video, PlayerFixtures.playing, Color.Magenta, onAudio = {}, onExit = {}, onVideoQualityChange = {},
                                onTogglePlay = {}, onPrevious = {}, onNext = {}, onSeek = { seeks += it })
                        }
                    }
                    onNodeWithContentDescription(appString(R.string.tablet_seek)).performMouseInput {
                        moveTo(Offset(width * 0.3f, center.y))
                        press()
                        for (step in 1..8) moveBy(Offset(width * 0.05f, 0f), delayMillis = 40)
                        release()
                    }
                    waitForIdle()
                }
            }
        }
        assertEquals(0.7f, seeks.single(), 0.02f)
    }

    // the idle timer and the double-click wait run on real time, so these waits are real
    @Test fun controlsHideWhenIdleAndReturnOnMouseMove() {
        val events = mutableListOf<String>()
        missingVideo().use { video ->
            scene(events, video).use { scene ->
                scene.frames(32, realMillis = 120)
                scene.click(1238f, 38f)
                scene.frames(4, realMillis = 120)
                scene.frames(32, realMillis = 120)
                scene.hover(700f, 400f)
                scene.click(1238f, 38f)
            }
        }
        assertEquals(listOf("play", "exit"), events)
    }

    // nothing underneath an open menu hears of the mouse, so nothing else keeps the controls there
    @Test fun theQualityMenuWaitsForAChoice() {
        val events = mutableListOf<String>()
        missingVideo().use { video ->
            scene(events, video).use { scene ->
                scene.click(1180f, 38f)
                scene.frames(34, realMillis = 120)
                scene.shot("-quality")
                scene.click(1200f, 282f)
                scene.frames(4, realMillis = 120)
            }
        }
        assertEquals(listOf("quality 1080"), events)
    }
}
