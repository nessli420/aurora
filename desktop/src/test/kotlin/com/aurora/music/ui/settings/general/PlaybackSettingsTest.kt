package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.PlaybackSettingsScreen
import com.aurora.music.ui.testing.saveTo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PlaybackSettingsTest {
    @Test fun youtubeIsAskedThroughNewPipeUntilTheDirectLookupIsTurnedOn() = AccountEnvironment().use { environment ->
        val store = environment.container.settingsStore
        fun direct() = runBlocking { store.playbackPrefs.first().directYouTube }
        runSkikoComposeUiTest(size = Size(840f, 1400f)) {
            setContent { environment.Content { PlaybackSettingsScreen(PaddingValues(bottom = 24.dp), onBack = {}, onOpenOutput = {}, onOpenLoudness = {}, onOpenEq = {}) } }
            val row = hasText(appString(R.string.direct_youtube_title))
            waitUntil(timeoutMillis = 10_000) { onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            assertFalse(direct())
            onNode(row).performScrollTo().performClick()
            waitUntil(timeoutMillis = 10_000) { direct() }
            waitForIdle()
            Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "playback-direct")
            onNode(row).performClick()
            waitUntil(timeoutMillis = 10_000) { !direct() }
        }
    }
}
