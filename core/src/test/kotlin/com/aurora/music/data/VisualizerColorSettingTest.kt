package com.aurora.music.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class VisualizerColorSettingTest {
    private val directory = Files.createTempDirectory("aurora-visualizer-color-").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = PreferenceDataStoreFactory.create(scope = scope) { File(directory, "settings.preferences_pb") }
    private val store = SettingsStore(data, directory, directory)

    @After fun clean() { scope.cancel(); directory.deleteRecursively() }

    private suspend fun source() = store.visualizerPrefs.first().colorSource

    @Test fun whatOlderVersionsStoredLooksTheWayItDid() = runBlocking {
        assertEquals("never set", VizColor.ALBUM_ART, source())
        for ((stored, shown) in listOf(0 to VizColor.ALBUM_ART, 1 to VizColor.CUSTOM, 2 to VizColor.GRADIENT, 3 to VizColor.ALBUM_ART)) {
            data.edit { it[SettingsKeys.VIZ_COLOR_SOURCE] = stored }
            assertEquals("stored as $stored", shown, source())
        }
    }

    @Test fun theAccentIsKeptOnceItIsChosen() = runBlocking {
        for (chosen in listOf(VizColor.ACCENT, VizColor.CUSTOM, VizColor.GRADIENT, VizColor.ALBUM_ART)) {
            store.setVisualizer(VisualizerPrefs(colorSource = chosen))
            assertEquals(chosen, source())
            store.setVisualizer(store.visualizerPrefs.first().copy(style = VisualizerStyle.ORB))
            assertEquals("after another change", chosen, source())
            val backup = store.exportPrefs()
            store.setVisualizer(VisualizerPrefs(colorSource = VizColor.GRADIENT))
            store.restoreBackupPrefs(backup).getOrThrow()
            assertEquals("after a restored backup", chosen, source())
        }
    }
}
