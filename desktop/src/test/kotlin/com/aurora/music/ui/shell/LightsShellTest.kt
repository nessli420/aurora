package com.aurora.music.ui.shell

import com.aurora.music.data.PlayerStyle
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.testing.pixel
import com.aurora.music.ui.testing.region
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// the window under the northern lights, at 1280 x 800
class LightsShellTest {
    private fun scene(name: String, width: Int = 1280, height: Int = 800, lights: LightsPrefs = LightsPrefs(movement = 0f)) = ShellScene("lights-$name", ShellPlayer(ShellFixtures.playing), width, height, seed = {
        settingsStore.setThemeStyle(ThemeStyle.LIGHTS)
        settingsStore.setLights(lights)
        applySession(authenticator.local())
    })

    private fun Image.colours(x0: Int, y0: Int, x1: Int, y1: Int) = region(x0, y0, x1, y1).distinct().size

    @Test fun everyControlOfTheDockAnswers() = scene("dock").use { scene ->
        scene.awaitRoute(Routes.HOME)
        scene.click(638f, 766f)
        scene.click(582f, 766f)
        scene.click(694f, 766f)
        assertEquals(listOf("togglePlay", "previous", "next"), scene.player.calls.filter { it != "refreshLikes" })
        // the line runs from 72 to 1208
        scene.click(640f, 706f)
        assertEquals(.5f, scene.player.seekedTo!!, .04f)
        scene.player.seekedTo = null
        // the times beside the line are no part of it
        scene.click(1250f, 703f)
        scene.click(30f, 703f)
        assertEquals(null, scene.player.seekedTo)
        // a page ends above the lights, so its last row can be clicked there
        scene.click(640f, 620f)
        assertEquals(null, scene.player.seekedTo)
        scene.click("Signal Path")
        scene.awaitRoute(Routes.SIGNAL_PATH)
    }

    @Test fun theSidebarLeadsToEveryPage() = scene("sidebar").use { scene ->
        scene.awaitRoute(Routes.HOME)
        scene.click("Your Library")
        scene.awaitRoute(Routes.LIBRARY)
        scene.click("Settings")
        scene.awaitRoute(Routes.SETTINGS)
        scene.press(Shortcut.BACK)
        scene.click("Home")
        scene.awaitRoute(Routes.HOME)
    }

    @Test fun oneGroundCarriesTheSidebarAndThePage() = scene("ground").use { scene ->
        scene.awaitRoute(Routes.HOME)
        val image = scene.shot("home")
        // just above the lights the sidebar and the page have become the same ground
        assertEquals(image.pixel(228, 652), image.pixel(236, 652))
        assertFalse(image.pixel(228, 300) == image.pixel(236, 300))
    }

    @Test fun withoutTheirSwitchesHomeHasNoCurtainAndTheDockAPlainBar() {
        val lit = scene("on").use { it.awaitRoute(Routes.HOME); it.shot("home") }
        val plain = scene("off", lights = LightsPrefs(onHome = false, inMiniPlayer = false, stars = false)).use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.shot("home").also { scene.click(640f, 777f) }.also { assertEquals(.5f, scene.player.seekedTo!!, .04f) }
        }
        assertTrue("the sky is ${plain.colours(400, 10, 900, 90)} colours without a curtain", plain.colours(400, 10, 900, 90) * 4 < lit.colours(400, 10, 900, 90))
    }

    @Test fun theOpenPlayerSeeksWithTheWideCurtain() = scene("player").use { scene ->
        scene.awaitRoute(Routes.HOME)
        scene.player.setExpanded(true)
        scene.settle(1_200)
        val image = scene.shot("player")
        // nothing of the page is left at the top
        assertTrue(image.colours(0, 0, 1280, 4) < 12)
        scene.click(640f, 640f)
        assertEquals(.5f, scene.player.seekedTo!!, .04f)
        scene.press(Shortcut.BACK)
        assertFalse(scene.player.state.value.expanded)
    }

    @Test fun theSmallestWindowKeepsTheDockAndItsKeys() = scene("small", 960, 600).use { scene ->
        scene.awaitRoute(Routes.HOME)
        scene.shot("home")
        scene.click(478f, 566f)
        assertEquals(listOf("togglePlay"), scene.player.calls.filter { it != "refreshLikes" })
        scene.click("Library")
        scene.awaitRoute(Routes.LIBRARY)
    }

    @Test fun theSkyOfEveryPlayerRunsOnBehindTheTitleBar() {
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) for (style in 0..PlayerStyle.COVER) ShellScene("lights-top-$mode-$style", ShellPlayer(ShellFixtures.playing), seed = {
            settingsStore.setThemeStyle(ThemeStyle.LIGHTS)
            settingsStore.setThemeMode(mode)
            settingsStore.setPlayerStyle(style)
            settingsStore.setLights(LightsPrefs(movement = 0f))
            applySession(authenticator.local())
        }, titleBar = true).use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.player.setExpanded(true)
            scene.settle(1_200)
            val image = scene.shot("player")
            val above = image.pixel(8, 34)
            val below = image.pixel(8, 38)
            assertTrue("player $style in mode $mode goes from ${above.toUInt().toString(16)} to ${below.toUInt().toString(16)}", listOf(16, 8, 0).all { kotlin.math.abs((above shr it and 255) - (below shr it and 255)) <= 6 })
        }
    }
}
