package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.SonicSettingsScreen
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SonicSettingsScreenTest {
    @Test fun aSmallWindowScrollsToTheEndOfThePage() = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(840f, 360f)) {
            setContent { environment.Content { SonicSettingsScreen(PaddingValues(), onBack = {}) } }
            onNodeWithText(appString(R.string.text_auto_analyze_on_launch_854335)).performScrollTo().assertIsDisplayed()
            onNodeWithText(appString(R.string.text_you_can_cancel_and_resume_unavailable_tracks_are_retried_on_the_n_af1eea), substring = true)
                .performScrollTo().assertIsDisplayed()
        }
    }
}
