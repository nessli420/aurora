package com.aurora.music.ui.theme

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.aurora.music.data.ThemeStyle
import com.aurora.music.desktop.resources.DmSans
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightsTypeTest {
    private fun ink(family: FontFamily, weight: Int): Long {
        val scene = ImageComposeScene(900, 120, Density(1f)) {
            Text("Your Library Queue", color = Color.Black, fontFamily = family, fontWeight = FontWeight(weight), fontSize = 60.sp)
        }
        val picture = Bitmap.makeFromImage(scene.render())
        scene.close()
        var sum = 0L
        for (y in 0 until 120) for (x in 0 until 900) sum += picture.getColor(x, y) ushr 24
        return sum
    }

    // skia thickens a font by itself where the text asks for 200 more than the font has
    @Test fun blackTitlesAreNotThickened() {
        val lights = auroraFontFamily(style = ThemeStyle.LIGHTS)
        val real = ink(DmSans, 700)
        assertEquals(ink(DmSans, 600), ink(lights, 700))
        for (weight in listOf(700, 800, 900)) assertTrue("$weight is ${ink(lights, weight)}, bold is $real", ink(lights, weight) <= real * 1.01)
    }
}
