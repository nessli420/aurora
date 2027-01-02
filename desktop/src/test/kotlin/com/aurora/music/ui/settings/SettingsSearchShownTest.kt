package com.aurora.music.ui.settings

import com.aurora.music.R
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.screens.settings.SettingsDestinations
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchShownTest {
    private val hidden = setOf(Routes.SETTINGS_LOUDNESS, Routes.SETTINGS_ADVANCED_AUDIO, Routes.SIGNAL_PATH)

    private fun rows(simpleMode: Boolean = false, replay: Boolean = false, tray: Boolean = true, mac: Boolean = false, volumeKeys: Boolean = true, windows: Boolean = true) =
        SettingsSearchIndex.shown(simpleMode, replay, tray, mac, volumeKeys, windows)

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

    @Test fun exclusiveModeIsNotOfferedOnAMac() {
        val names = setOf(R.string.text_exclusive_mode_01d9b2, R.string.text_dac_hardware_volume_752c71, R.string.dop_title)
        assertEquals(names, rows().map { it.title }.filter { it in names }.toSet())
        assertTrue(rows(mac = true).none { it.title in names })
    }

    @Test fun theBitPerfectCheckIsOnlyOfferedOnWindows() {
        assertTrue(rows().any { it.title == R.string.proof_title })
        assertTrue(rows(windows = false).none { it.title == R.string.proof_title })
        assertTrue(rows(mac = true, windows = false).none { it.title == R.string.proof_title })
    }

    @Test fun volumeShortcutsInAnyAppAreOnlyOfferedWhereTheyWork() {
        assertTrue(rows(tray = false).any { it.title == R.string.volume_shortcuts_everywhere })
        assertTrue(rows(volumeKeys = false).none { it.title == R.string.volume_shortcuts_everywhere })
    }
}
