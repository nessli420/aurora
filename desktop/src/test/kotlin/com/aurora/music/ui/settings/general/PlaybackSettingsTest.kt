package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.YouTubeLookupChoice
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.PlaybackSettingsScreen
import com.aurora.music.ui.testing.saveTo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PlaybackSettingsTest {
    @Test fun youtubeIsAskedThroughTonearmUntilNewPipeIsPicked() = AccountEnvironment().use { environment ->
        val store = environment.container.settingsStore
        fun lookup() = runBlocking { store.playbackPrefs.first().youTubeLookup }
        runSkikoComposeUiTest(size = Size(840f, 1400f)) {
            setContent { environment.Content { PlaybackSettingsScreen(PaddingValues(bottom = 24.dp), onBack = {}, onOpenOutput = {}, onOpenLoudness = {}, onOpenEq = {}) } }
            val row = hasText(appString(R.string.stream_lookup_title))
            waitUntil(timeoutMillis = 10_000) { onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(YouTubeLookupChoice.TONEARM, lookup())
            onNode(row).performScrollTo()
            waitForIdle()
            Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "youtube-lookup")
            fun pick(choice: YouTubeLookupChoice) {
                onNode(row).performClick()
                waitForIdle()
                // the row shows the current choice too, so the menu's entry is the last one
                onAllNodes(hasText(choice.label)).onLast().performClick()
                waitUntil(timeoutMillis = 10_000) { lookup() == choice }
            }
            val best = hasText(appString(R.string.best_streams_title))
            onNode(best).performScrollTo().performClick()
            waitUntil(timeoutMillis = 10_000) { runBlocking { store.playbackPrefs.first().bestStreams } }
            waitForIdle()
            Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "best-streams")
            // only tonearm looks further than youtube, so with newpipe there is nothing to choose
            pick(YouTubeLookupChoice.NEWPIPE)
            waitUntil(timeoutMillis = 10_000) { onAllNodes(best).fetchSemanticsNodes().isEmpty() }
            pick(YouTubeLookupChoice.TONEARM)
            waitUntil(timeoutMillis = 10_000) { onAllNodes(best).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
