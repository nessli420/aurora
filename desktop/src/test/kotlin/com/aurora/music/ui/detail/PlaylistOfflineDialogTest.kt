package com.aurora.music.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.aurora.music.data.DetailData
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.model.DetailInfo
import com.aurora.music.ui.library.Harness
import com.aurora.music.ui.offline.PlaylistOfflineDialog
import com.aurora.music.ui.testing.pixel
import com.aurora.music.ui.testing.region
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaylistOfflineDialogTest {
    @Test fun glassChecklistBlocksThePageBehindItInDarkAndLightThemes() {
        val detail = DetailData(DetailInfo("Playlist", "", "", 0, false, 0, "Playlist"), emptyList())
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
            var background by mutableStateOf(Color.Red)
            Harness(800, 640) {
                AuroraTheme(UiPrefs(themeMode = mode, themeStyle = ThemeStyle.GLASS), translucent = true) {
                    Box(Modifier.fillMaxSize().background(background)) {
                        PlaylistOfflineDialog(LocalDesktopContainer.current.repository, "playlist", "test", detail, null, false) {}
                    }
                }
            }.use { scene ->
                scene.settle(600).use { before ->
                    background = Color.Blue
                    scene.settle(400).use { after ->
                        assertNotEquals("The backdrop changed", before.pixel(32, 32), after.pixel(32, 32))
                        assertArrayEquals("The dialog obscures the backdrop in $mode", before.region(355, 310, 445, 330),
                            after.region(355, 310, 445, 330))
                    }
                }
            }
        }
    }
}
