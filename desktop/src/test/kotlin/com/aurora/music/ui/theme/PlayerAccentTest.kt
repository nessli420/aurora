package com.aurora.music.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.aurora.music.ui.playing.contrast
import com.aurora.music.ui.playing.cover
import com.aurora.music.ui.playing.overPicture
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
        for (dark in listOf(true, false)) for (cover in listOf(0xFF101830, 0xFFFFF3B0, 0xFF0A2A12).map(::Color)) {
            val colors = playerColorScheme(cover, dark)
            assertTrue("dark=$dark $cover", contrast(colors.primary, colors.background) >= 3f)
        }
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
