package com.aurora.music.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.aurora.music.data.ThemeStyle
import com.aurora.music.ui.playing.contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassAccentTest {
    // rose, violet, blue, coral, teal, green, sky, mono and amber
    private val accents = listOf(0xFFFF2E7E, 0xFFA855F7, 0xFF3B82F6, 0xFFFF7A59, 0xFF14B8A6, 0xFF22C55E, 0xFF38BDF8, 0xFFB8B0B4, 0xFFF7B733).map(::Color)

    @Test fun textOnTintedGlassCanBeRead() {
        for (dark in listOf(true, false)) for (accent in accents) {
            val glass = GlassColors.accent(accent, dark).compositeOver(styleColorScheme(ThemeStyle.GLASS, dark).background)
            val ink = onAccent(accent)
            val contrast = contrast(ink, glass)
            assertTrue("dark=$dark $accent $contrast", contrast >= if (ink == Color.White) 3f else 4.5f)
        }
        // the usual accent stays as clear as it was
        assertEquals(.66f, GlassColors.accent(accents[0], dark = true).alpha, .01f)
    }
}
