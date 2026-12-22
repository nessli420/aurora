package com.aurora.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.UiPrefs
import com.aurora.music.ui.testing.EdtScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayingAccentTest {
    private fun primary(playing: Color?): Color {
        var primary = Color.Unspecified
        EdtScene(40, 40) { AuroraTheme(UiPrefs(), playingAccent = playing) { primary = MaterialTheme.colorScheme.primary } }.use { it.frame(16) }
        return primary
    }

    @Test fun theSystemsSwitchToDarkIsFollowedOnlyWhenThatIsChosen() {
        fun switched(mode: Int): Pair<Color, Color> {
            var systemDark by mutableStateOf(false)
            var background = Color.Unspecified
            return EdtScene(40, 40) { AuroraTheme(UiPrefs(themeMode = mode), systemDark = systemDark) { background = MaterialTheme.colorScheme.background } }.use { scene ->
                scene.frame(16)
                val before = background
                systemDark = true
                scene.frame(16)
                before to background
            }
        }
        val (light, dark) = switched(ThemeMode.SYSTEM)
        assertTrue(light.luminance() > 0.5f)
        assertTrue(dark.luminance() < 0.5f)
        assertEquals(light to light, switched(ThemeMode.LIGHT))
        assertEquals(dark to dark, switched(ThemeMode.DARK))
    }

    @Test fun pickedAccentRulesUnlessACoverIsFollowed() {
        assertEquals(AccentPresets[0].seed, primary(null))
        assertEquals(Color(0xFFE8C21A), primary(Color(0xFFE8C21A)))
        assertEquals(readableAccent(Color(0xFF101830), darkBackground = true), primary(Color(0xFF101830)))
    }
}
