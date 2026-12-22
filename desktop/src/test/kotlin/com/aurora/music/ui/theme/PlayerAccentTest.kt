package com.aurora.music.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.UiPrefs
import com.aurora.music.ui.playing.contrast
import com.aurora.music.ui.playing.cover
import com.aurora.music.ui.playing.overPicture
import com.aurora.music.ui.testing.EdtScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAccentTest {
    private val players = mapOf<String, (Color, Boolean) -> ColorScheme>("aurora" to ::playerColorScheme, "glass" to ::glassPlayerColorScheme)

    // what the palette gives for covers without colour, near black to white
    private val colourless = listOf(0xFF141414, 0xFF4C4C4C, 0xFF7A7A7A, 0xFFC7C7C7, 0xFFFFFFFF).map(::Color)

    @Test fun aSwitchedOnButtonIsStrongerThanOneThatIsOffOnColourlessCovers() {
        for ((name, player) in players) for (dark in listOf(true, false)) for (cover in colourless) {
            val colors = player(cover, dark)
            val on = contrast(colors.primary, colors.background)
            val off = contrast(colors.onSurfaceVariant, colors.background)
            // glass writes what is off in light ink already, there on is plain white
            assertTrue("$name dark=$dark $cover on $on off $off", on > off * if (name == "glass" && dark) 1.45f else 1.7f)
            assertTrue("$name dark=$dark $cover", contrast(colors.onPrimary, colors.primary) >= 4.5f)
            // the wash behind the controls keeps the cover's own colour
            assertEquals(cover, colors.cover)
        }
    }

    @Test fun aColourfulCoverKeepsItsColour() {
        for (cover in listOf(0xFFD02020, 0xFF3B82F6, 0xFFFF2E7E).map(::Color)) assertEquals(cover, playerColorScheme(cover, dark = true).primary)
        assertEquals(Color(0xFFD02020), playerColorScheme(Color(0xFFD02020), dark = false).primary)
    }

    @Test fun aColourTooCloseToTheBackgroundMovesAwayFromIt() {
        val covers = listOf(0xFF101830, 0xFFFFF3B0, 0xFF0A2A12, 0xFFF59E0B, 0xFF38BDF8, 0xFF22C55E).map(::Color)
        for ((name, player) in players) for (dark in listOf(true, false)) for (cover in covers) {
            val colors = player(cover, dark)
            assertTrue("$name dark=$dark $cover", contrast(colors.primary, colors.background) >= 3f)
        }
    }

    @Test fun theFadeFromOneCoverToTheNextDoesNotFlash() {
        // halfway between the two lies a grey
        val next = Color(0xFF06B6D4)
        var cover by mutableStateOf(Color(0xFFFF2E7E))
        val shown = mutableListOf<Color>()
        EdtScene(40, 40) { AuroraTheme(UiPrefs(themeMode = ThemeMode.DARK)) { shown += rememberPlayerColorScheme("", cover).primary } }.use { scene ->
            scene.frame(16).close()
            cover = next
            repeat(60) { scene.frame(16).close() }
        }
        assertEquals(next, shown.last())
        assertTrue("$shown", shown.distinct().size > 3)
        assertTrue("$shown", shown.all { contrast(it, DarkBackground) < 9f })
    }

    @Test fun controlsOverAPictureAreLightInEveryTheme() {
        for (player in players.values) for (dark in listOf(true, false)) for (cover in colourless + Color(0xFF101830) + Color(0xFFD02020)) {
            val colors = player(cover, dark).overPicture()
            assertTrue("dark=$dark $cover", contrast(colors.primary, Color.Black) >= 3f)
            assertTrue("dark=$dark $cover", contrast(colors.onPrimary, colors.primary) >= 4.5f)
        }
    }

    @Test fun accentButtonsHaveReadableText() {
        for (preset in AccentPresets) assertTrue(preset.name, contrast(onAccent(preset.seed), preset.seed) >= 3f)
        // white stays wherever it can be read
        assertEquals(Color.White, onAccent(AccentPresets[0].seed))
    }
}
