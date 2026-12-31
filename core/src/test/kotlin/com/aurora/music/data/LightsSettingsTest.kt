package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsLandscape
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsShape
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LightsSettingsTest {
    private val directory = Files.createTempDirectory("aurora-lights-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = PreferenceDataStoreFactory.create(scope = scope) { File(directory, "settings.preferences_pb") }
    private val store = SettingsStore(data, directory, directory)
    private val changed = LightsPrefs(LightsColorSource.OWN, LightsPalette.GOLD, 0xFF102030.toInt(), 0xFF405060.toInt(), LightsShape.PILLARS, .7f, 1.3f, .2f, false, LightsLandscape.SEA, false, false, false)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private suspend fun ui() = store.uiPrefs.first()

    @Test fun theThemeOfWhoeverHasNoneStored() {
        assertEquals(ThemeStyle.LIGHTS, ThemeStyle.resolve(null, choseLook = false))
        assertEquals(ThemeStyle.AURORA, ThemeStyle.resolve(null, choseLook = true))
        for (style in ThemeStyle.AURORA..ThemeStyle.LIGHTS) for (chose in listOf(true, false)) assertEquals(style, ThemeStyle.resolve(style, chose))
        assertEquals(ThemeStyle.LIGHTS, ThemeStyle.resolve(99, true))
        assertEquals(ThemeStyle.AURORA, ThemeStyle.resolve(-1, false))
        assertEquals(listOf(ThemeStyle.AURORA, ThemeStyle.LIGHTS), (0..5).filter(::softTheme))
    }

    @Test fun lightsAreNewForEveryoneWhoNeverChoseALook() = runBlocking {
        assertEquals(ThemeStyle.LIGHTS, ui().themeStyle)
        store.setPlayerWaveBars(80)
        assertEquals(ThemeStyle.LIGHTS, ui().themeStyle)
        store.restoreBackupPrefs(PrefsBackup(ints = mapOf("ui_theme_mode" to 1))).getOrThrow()
        assertEquals("light or dark is not a look", ThemeStyle.LIGHTS, ui().themeStyle)
    }

    @Test fun aLookChosenBeforeIsKept() = runBlocking {
        val chosen = listOf(PrefsBackup(ints = mapOf("ui_accent_mode" to 0)), PrefsBackup(ints = mapOf("ui_accent_preset" to 2)),
            PrefsBackup(longs = mapOf("ui_accent_color" to 5L)), PrefsBackup(ints = mapOf("ui_corner_style" to 1)))
        for (old in chosen) {
            store.restoreBackupPrefs(old).getOrThrow()
            assertEquals("$old", ThemeStyle.AURORA, ui().themeStyle)
            assertEquals("$old", SeekStyle.WAVEFORM, ui().playerSeekStyle)
        }
        store.restoreBackupPrefs(PrefsBackup(ints = mapOf("ui_theme_style" to 3, "ui_corner_style" to 1))).getOrThrow()
        assertEquals(ThemeStyle.GLASS, ui().themeStyle)
    }

    @Test fun choosingAModeOrAnAccentKeepsTheThemeOnScreen() = runBlocking {
        for (change in listOf<suspend () -> Unit>({ store.setThemeMode(ThemeMode.LIGHT) }, { store.setAccentMode(1) }, { store.setAccentPreset(3) }, { store.setAccentColor(1) }, { store.setCornerStyle(2) })) {
            data.edit { it.clear() }
            change()
            assertEquals(ThemeStyle.LIGHTS, ui().themeStyle)
        }
        store.restoreBackupPrefs(PrefsBackup(ints = mapOf("ui_corner_style" to 1))).getOrThrow()
        store.setAccentPreset(3)
        assertEquals(ThemeStyle.AURORA, ui().themeStyle)
    }

    @Test fun anOlderVersionNeverTakesTheLightsForPaper() = runBlocking {
        // 4.2.0 reads this key alone, holds it to 0..4 and takes none for aurora
        suspend fun old() = (store.exportPrefs().ints["ui_theme_style"] ?: ThemeStyle.AURORA).coerceIn(ThemeStyle.AURORA, ThemeStyle.PAPER)
        store.setThemeMode(ThemeMode.AMOLED)
        assertEquals(ThemeStyle.AURORA, old())
        for (style in ThemeStyle.AURORA..ThemeStyle.LIGHTS) {
            store.setThemeStyle(style)
            assertEquals(style, ui().themeStyle)
            assertEquals(if (style == ThemeStyle.LIGHTS) ThemeStyle.AURORA else style, old())
        }
        store.setCornerStyle(1)
        val lights = store.exportPrefs()
        store.setThemeStyle(ThemeStyle.RETRO)
        store.restoreBackupPrefs(lights).getOrThrow()
        assertEquals("our own backup keeps them", ThemeStyle.LIGHTS, ui().themeStyle)
        store.restoreBackupPrefs(lights.copy(ints = lights.ints + ("ui_theme_style" to 3))).getOrThrow()
        assertEquals("what was picked over there counts", ThemeStyle.GLASS, ui().themeStyle)
    }

    @Test fun theSeekBarFollowsTheThemeUntilItIsChosen() = runBlocking {
        assertEquals(SeekStyle.LIGHTS, ui().playerSeekStyle)
        store.setThemeStyle(ThemeStyle.RETRO)
        assertEquals(SeekStyle.WAVEFORM, ui().playerSeekStyle)
        store.setPlayerSeekStyle(SeekStyle.LIGHTS)
        assertEquals("only with its own theme", SeekStyle.WAVEFORM, ui().playerSeekStyle)
        store.setThemeStyle(ThemeStyle.LIGHTS)
        assertEquals(SeekStyle.LIGHTS, ui().playerSeekStyle)
        for (style in listOf(SeekStyle.BAR, SeekStyle.WAVEFORM)) { store.setPlayerSeekStyle(style); assertEquals(style, ui().playerSeekStyle) }
        assertEquals(SeekStyle.WAVEFORM, SeekStyle.resolve(9, ThemeStyle.LIGHTS))
    }

    @Test fun everySettingIsStoredAndSurvivesABackup() = runBlocking {
        assertEquals(LightsPrefs(), ui().lights)
        store.setLights(changed)
        assertEquals(changed, ui().lights)
        val backup = store.exportPrefs()
        store.setPlayerSeekStyle(SeekStyle.BAR)
        store.resetLights()
        assertEquals(LightsPrefs(), ui().lights)
        assertEquals(SeekStyle.LIGHTS, ui().playerSeekStyle)
        assertFalse(store.exportPrefs().run { ints.keys + floats.keys + booleans.keys }.any { it.startsWith("ui_lights") })
        store.restoreBackupPrefs(backup).getOrThrow()
        assertEquals(changed, ui().lights)
        assertEquals(13, store.diagnosticValues.first().keys.count { it.startsWith("ui_lights") })
    }

    @Test fun valuesOutOfRangeComeBackIntoIt() = runBlocking {
        store.setLights(LightsPrefs(brightness = 9f, height = 0f, movement = -1f, palette = 77, shape = -2, landscape = 8, colorSource = 3, ownMain = 0x102030))
        assertEquals(LightsPrefs(brightness = 1.5f, height = .5f, movement = 0f, ownMain = 0xFF102030.toInt()), ui().lights)
        data.edit { it[SettingsKeys.LIGHTS_BRIGHTNESS] = Float.NaN; it[SettingsKeys.LIGHTS_HEIGHT] = 40f; it[SettingsKeys.LIGHTS_SHAPE] = 12 }
        ui().lights.let { assertEquals(1f, it.brightness, 0f); assertEquals(1.5f, it.height, 0f); assertEquals(LightsShape.FOLDS, it.shape) }
        assertTrue(LightsPrefs().clamped() == LightsPrefs())
    }
}
