package com.aurora.music.ui.settings.general

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.SeekStyle
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsLandscape
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsShape
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.lights.LocalLightsStill
import com.aurora.music.ui.screens.settings.AppearanceScreen
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.ui.testing.saveTo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LightsSettingsScreenTest {
    private val padding = PaddingValues(bottom = 24.dp)
    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private fun SkikoComposeUiTest.shot(name: String) = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, name)
    private fun ComposeUiTest.reach(what: SemanticsMatcher) = onNode(hasScrollToNodeAction()).performScrollToNode(what)
    private fun ComposeUiTest.press(what: SemanticsMatcher) { reach(what); onNode(what).performClick(); waitForIdle() }
    private fun button(text: Int) = hasText(appString(text)) and hasClickAction()

    // the page as the app shows it, with the theme that is stored
    private fun page(name: String, size: Size, mode: Int = ThemeMode.DARK, start: String = Routes.SETTINGS_APPEARANCE_LIGHTS, seed: suspend com.aurora.music.data.SettingsStore.() -> Unit = {},
        test: SkikoComposeUiTest.(ui: () -> UiPrefs) -> Unit) = AccountEnvironment { settingsStore.setThemeStyle(ThemeStyle.LIGHTS); settingsStore.setThemeMode(mode); settingsStore.seed() }.use { environment ->
        val store = environment.container.settingsStore
        var page by mutableStateOf(start)
        runSkikoComposeUiTest(size = size) {
            setContent {
                environment.Content {
                    val prefs by store.uiPrefs.collectAsState(runBlocking { store.uiPrefs.first() })
                    CompositionLocalProvider(LocalLightsStill provides true) {
                        AuroraTheme(prefs) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { AppearanceScreen(padding, onBack = {}, page = page, onOpen = { page = it }) }
                        }
                    }
                }
            }
            waitForIdle()
            mainClock.advanceTimeBy(1_000)
            shot(name)
            test { runBlocking { store.uiPrefs.first() } }
        }
    }

    private fun ComposeUiTest.stored(ui: () -> UiPrefs, wanted: UiPrefs.() -> Boolean) = waitUntil(timeoutMillis = 10_000) { ui().wanted() }

    @Test fun everyChangeIsStoredAndTheDefaultsComeBackWithAnUndo() = page("lights-dark", Size(412f, 900f)) { ui ->
        reach(button(R.string.theme_lights_reset))
        onNode(button(R.string.theme_lights_reset)).assertIsNotEnabled()
        press(hasText(appString(R.string.theme_lights_gold)) and radio)
        onNode(hasText(appString(R.string.theme_lights_gold)) and radio).assertIsSelected()
        press(hasText(appString(R.string.theme_lights_pillars)) and radio)
        // a slider moves on and a switch follows at once, neither may undo the other
        val height = hasContentDescription(appString(R.string.theme_lights_height))
        reach(height)
        onNode(height).performSemanticsAction(SemanticsActions.SetProgress) { it(1.3f) }
        press(button(R.string.theme_lights_sea))
        press(button(R.string.theme_lights_stars))
        press(button(R.string.text_home_70f8bb))
        press(button(R.string.text_bar_e496fd))
        val changed = LightsPrefs(palette = LightsPalette.GOLD, shape = LightsShape.PILLARS, height = 1.3f, landscape = LightsLandscape.SEA, stars = false, onHome = false)
        stored(ui) { lights == changed && playerSeekStyle == SeekStyle.BAR }
        mainClock.advanceTimeBy(1_000)
        shot("lights-changed")

        press(button(R.string.theme_lights_reset))
        stored(ui) { lights == LightsPrefs() && playerSeekStyle == SeekStyle.LIGHTS }
        onNode(button(R.string.theme_lights_reset)).assertIsNotEnabled()
        press(button(R.string.text_undo_39fc72))
        stored(ui) { lights == changed && playerSeekStyle == SeekStyle.BAR }
        onNode(button(R.string.theme_lights_reset)).assertIsEnabled()
        onNode(button(R.string.text_undo_39fc72)).assertDoesNotExist()
    }

    @Test fun ownColoursAreMixedInPlace() = page("lights-light", Size(412f, 900f), ThemeMode.LIGHT) { ui ->
        press(button(R.string.text_custom_081ae3))
        stored(ui) { lights.colorSource == LightsColorSource.OWN }
        mainClock.advanceTimeBy(1_000)
        shot("lights-own")
        val hues = onAllNodes(hasContentDescription(appString(R.string.text_hue_7e58a6)))
        assertEquals(2, hues.fetchSemanticsNodes().size)
        hues[0].performSemanticsAction(SemanticsActions.SetProgress) { it(220f) }
        stored(ui) { lights.ownMain != LightsPrefs().ownMain && lights.ownSecond == LightsPrefs().ownSecond }
        press(button(R.string.theme_lights_cover))
        stored(ui) { lights.colorSource == LightsColorSource.COVER }
        onNode(hasText(appString(R.string.theme_lights_cover_hint))).assertExists()
    }

    @Test fun theThemePageLeadsToTheLightsOnlyWithTheirTheme() = page("themes-lights", Size(840f, 1100f), start = Routes.SETTINGS_APPEARANCE_THEMES) { ui ->
        val row = button(R.string.theme_lights_customise)
        onNode(row).assertExists()
        // their accent comes from the lights, the corners stay the user's
        onNode(hasText(appString(R.string.text_accent_233064))).assertDoesNotExist()
        onNode(hasText(appString(R.string.text_corners_f1fb13))).assertExists()
        onNode(hasText(appString(R.string.theme_classic_name)) and radio).performClick()
        stored(ui) { themeStyle == ThemeStyle.AURORA }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        shot("themes-classic")
        onNode(row).assertDoesNotExist()
        onNode(hasText(appString(R.string.text_accent_233064))).assertExists()
        onNode(hasText(appString(R.string.theme_lights_name)) and radio).performClick()
        stored(ui) { themeStyle == ThemeStyle.LIGHTS }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        onNode(row).performClick()
        waitForIdle()
        shot("lights-wide")
        reach(hasText(appString(R.string.theme_lights_where)))
    }

    @Test fun thePlayerPageOffersTheLightsOnlyWithTheirTheme() {
        page("player-lights", Size(412f, 700f), start = Routes.SETTINGS_APPEARANCE_PLAYER) { ui ->
            onNode(button(R.string.theme_lights_seek)).assertIsSelected()
            press(button(R.string.text_waveform_200f14))
            stored(ui) { playerSeekStyle == SeekStyle.WAVEFORM }
        }
        page("player-classic", Size(412f, 700f), start = Routes.SETTINGS_APPEARANCE_PLAYER, seed = { setThemeStyle(ThemeStyle.AURORA) }) { _ ->
            onNode(button(R.string.theme_lights_seek)).assertDoesNotExist()
            onNode(button(R.string.text_waveform_200f14)).assertIsSelected()
        }
    }
}
