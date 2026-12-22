package com.aurora.music.ui.screens.visualizer

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.aurora.music.data.VisualizerPrefs
import com.aurora.music.data.VizColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// the desktop app has the same renderers and also tests what they draw
class VisualizerMotionTest {
    @Test fun theWormholeOnlyGoesForward() {
        val flight = WormholeFlight()
        flight.update(0.5f, 600f) // ten minutes in, a change of the bass used to move the rings by whole lengths
        var before = flight.way
        for (i in 1..600) {
            flight.update(if (i % 2 == 0) 0.2f else 0.9f, 600f + i / 60f)
            val step = (flight.way - before + 1f) % 1f
            assertTrue("moved by $step", step in 0.01f..0.04f)
            before = flight.way
        }
    }

    @Test fun theAccentIsTheThemesAndTheAlbumTheCovers() {
        val cover = Color(0xFFE0A030)
        val primary = Color(0xFF80CBC4)
        val tertiary = Color(0xFFFFAB91)
        fun looks(source: Int, accent: Color = primary) = visualizerColors(VisualizerPrefs(colorSource = source), cover, accent, tertiary)
        assertEquals(VizColors(primary, tertiary), looks(VizColor.ACCENT))
        assertEquals(VizColors(cover, lerp(cover, Color.White, 0.4f)), looks(VizColor.ALBUM_ART))
        assertEquals("the default", looks(VizColor.ALBUM_ART), visualizerColors(VisualizerPrefs(), cover, primary, tertiary))
        assertEquals(Color(VisualizerPrefs().primaryColor), looks(VizColor.CUSTOM).secondary)
        assertEquals(Color(VisualizerPrefs().secondaryColor), looks(VizColor.GRADIENT).secondary)
        val dark = Color(0xFF1A237E) // the accent of a light theme, hardly visible on black
        assertTrue(looks(VizColor.ACCENT, dark).primary.luminance() > dark.luminance() * 3)
    }
}
