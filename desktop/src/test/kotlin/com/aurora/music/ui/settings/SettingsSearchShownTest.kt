package com.aurora.music.ui.settings

import com.aurora.music.R
import com.aurora.music.data.ThemeStyle
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.screens.settings.SettingsDestinations
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchShownTest {
    private val hidden = setOf(Routes.SETTINGS_LOUDNESS, Routes.SETTINGS_ADVANCED_AUDIO, Routes.SIGNAL_PATH)

    private fun rows(simpleMode: Boolean = false, replay: Boolean = false, tray: Boolean = true, mac: Boolean = false, volumeKeys: Boolean = true) =
        SettingsSearchIndex.shown(simpleMode, replay, tray, mac, volumeKeys)

    @Test fun simpleModeOffersNothingOnThePagesItHides() {
        assertTrue(rows().any { it.route in hidden })
        assertTrue(rows(simpleMode = true).none { it.route in hidden })
        assertTrue(SettingsDestinations.shown(simpleMode = false).map { it.route }.containsAll(hidden))
        assertTrue(SettingsDestinations.shown(simpleMode = true).none { it.route in hidden })
        assertTrue(SettingsDestinations.shown(simpleMode = true).any { it.route == Routes.SETTINGS_OUTPUT })
    }

    @Test fun theTourIsOnlyOfferedWhereItCanBeReplayed() {
        assertFalse(rows().any { it.title == R.string.onboarding_replay_title })
        assertTrue(rows(replay = true).any { it.title == R.string.onboarding_replay_title })
    }

    @Test fun closingToTheTrayIsNamedAsOnThePage() {
        val names = setOf(R.string.text_close_to_tray_f91cc6, R.string.text_close_to_menu_bar_mac)
        assertEquals(listOf(R.string.text_close_to_tray_f91cc6), rows().map { it.title }.filter { it in names })
        assertEquals(listOf(R.string.text_close_to_menu_bar_mac), rows(mac = true).map { it.title }.filter { it in names })
        assertTrue(rows(tray = false).none { it.title in names })
    }

    @Test fun theLightsAreOnlyOfferedWithTheirTheme() {
        val page = Routes.SETTINGS_APPEARANCE_LIGHTS
        assertTrue(rows().any { it.route == page })
        assertTrue(SettingsSearchIndex.shown(simpleMode = false, replay = false, tray = true, style = ThemeStyle.AURORA).none { it.route == page })
    }

    @Test fun aThemeIsOnlyAskedForItsOwnSettings() {
        val follow = R.string.text_follow_the_playing_cover_5d2e91; val corners = R.string.text_corners_f1fb13; val hue = R.string.text_hue_7e58a6
        fun offered(style: Int) = SettingsSearchIndex.shown(simpleMode = false, replay = false, tray = true, style = style).map { it.title }.filter { it in setOf(follow, corners, hue) }.toSet()
        assertEquals(setOf(corners), offered(ThemeStyle.LIGHTS))
        assertEquals(setOf(follow, corners, hue), offered(ThemeStyle.AURORA))
        assertEquals(setOf(follow, hue), offered(ThemeStyle.GLASS))
        for (style in listOf(ThemeStyle.RETRO, ThemeStyle.AERO, ThemeStyle.PAPER)) assertEquals(emptySet<Int>(), offered(style))
    }

    @Test fun volumeShortcutsInAnyAppAreOnlyOfferedWhereTheyWork() {
        assertTrue(rows(tray = false).any { it.title == R.string.volume_shortcuts_everywhere })
        assertTrue(rows(volumeKeys = false).none { it.title == R.string.volume_shortcuts_everywhere })
    }
}
