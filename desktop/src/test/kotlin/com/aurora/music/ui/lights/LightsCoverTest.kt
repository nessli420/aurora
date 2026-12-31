package com.aurora.music.ui.lights

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsColors
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsScheme
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class LightsCoverTest {
    @Test fun aSongWithoutACoverShowsThePalette() = runSkikoComposeUiTest(size = Size(40f, 40f)) {
        val file = File.createTempFile("aurora-cover", ".png").apply { deleteOnExit() }
        val red = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 64) for (y in 0 until 64) setRGB(x, y, 0xD5442E) }
        ImageIO.write(red, "png", file)
        val palette = LightsColors.palette(LightsPalette.ICE, true)
        val prefs = LightsPrefs(colorSource = LightsColorSource.COVER, palette = LightsPalette.ICE)
        var cover by mutableStateOf(file.absolutePath)
        var scheme: LightsScheme? = null
        setContent { scheme = lightsTarget(prefs, cover, dark = true, amoled = false) }
        waitUntil(timeoutMillis = 10_000) { scheme != null && scheme != palette }
        cover = ""
        waitForIdle()
        assertEquals(palette, scheme)
    }
}
