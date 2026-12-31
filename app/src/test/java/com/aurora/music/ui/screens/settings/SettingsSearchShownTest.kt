package com.aurora.music.ui.screens.settings

import com.aurora.music.navigation.Routes
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchShownTest {
    private val hidden = setOf(Routes.SETTINGS_LOUDNESS, Routes.SETTINGS_ADVANCED_AUDIO, Routes.SIGNAL_PATH)

    @Test fun simpleModeOffersNothingOnThePagesItHides() {
        assertTrue(SettingsSearchIndex.shown(simpleMode = false).any { it.route in hidden })
        assertTrue(SettingsSearchIndex.shown(simpleMode = true).none { it.route in hidden })
        assertTrue(SettingsDestinations.shown(simpleMode = false).map { it.route }.containsAll(hidden))
        assertTrue(SettingsDestinations.shown(simpleMode = true).none { it.route in hidden })
        assertTrue(SettingsDestinations.shown(simpleMode = true).any { it.route == Routes.SETTINGS_OUTPUT })
    }

    @Test fun theLightsAreOnlyOfferedWithTheirTheme() {
        val page = Routes.SETTINGS_APPEARANCE_LIGHTS
        assertTrue(SettingsSearchIndex.shown(simpleMode = false).any { it.route == page })
        assertTrue(SettingsSearchIndex.shown(simpleMode = false, lights = false).none { it.route == page })
    }
}
