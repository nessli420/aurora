package com.aurora.music.ui.visualizer

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.data.VisualizerPrefs
import com.aurora.music.data.VizColor
import com.aurora.music.playback.VisualizerController
import com.aurora.music.ui.screens.visualizer.Cymatic
import com.aurora.music.ui.screens.visualizer.DriftField
import com.aurora.music.ui.screens.visualizer.Harmonograph
import com.aurora.music.ui.screens.visualizer.ParticleField
import com.aurora.music.ui.screens.visualizer.StrangeAttractor
import com.aurora.music.ui.screens.visualizer.VizColors
import com.aurora.music.ui.screens.visualizer.WormholeFlight
import com.aurora.music.ui.screens.visualizer.visualizerColors
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class VisualizerMotionTest {
    private val colors = VizColors(Color(0xFF7C4DFF), Color(0xFF00E5FF))

    private fun picture(size: Int, block: DrawScope.() -> Unit): Bitmap {
        val image = ImageBitmap(size, size)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(size.toFloat(), size.toFloat()), block)
        return image.asSkiaBitmap()
    }

    // how bright each of 20 x 20 fields is
    private fun Bitmap.fields(): List<Float> {
        val field = width / 20
        return List(400) { i ->
            var sum = 0
            for (y in 0 until field step 2) for (x in 0 until field step 2) {
                val c = getColor(i % 20 * field + x, i / 20 * field + y)
                sum += (c ushr 24) * ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 255
            }
            sum.toFloat()
        }
    }

    // 0 for the same picture, 1 for one that has nothing in common with it
    private fun Bitmap.differenceTo(other: Bitmap): Float {
        val a = fields()
        val b = other.fields()
        return a.indices.sumOf { abs(a[it] - b[it]).toDouble() }.toFloat() / (a.sum() + b.sum())
    }

    // how far from the middle something is drawn
    private fun Bitmap.reach(): Float {
        var far = 0f
        for (y in 0 until height step 2) for (x in 0 until width step 2)
            if (getColor(x, y) ushr 24 > 40) far = maxOf(far, hypot(x - width / 2f, y - height / 2f))
        return far
    }

    private fun music(level: Float = 0.6f) = VisualizerController.Frame().apply {
        bands = FloatArray(64) { level * (1f - it / 100f) }
        rms = 0.35f
        bass = 0.5f
        this.level = level
    }

    @Test fun particlesFlyAsFarOnEveryScreen() {
        fun halfASecondAt(fps: Int) = ParticleField(600).let { field ->
            for (i in 0..fps / 2) field.update(bass = 0.4f, level = 0.5f, time = i / fps.toFloat(), 1600f, 1600f)
            picture(1600) { field.draw(this, colors) }
        }
        val usual = halfASecondAt(60)
        for (fps in listOf(30, 144, 240)) {
            val other = halfASecondAt(fps)
            assertEquals("$fps a second", usual.reach(), other.reach(), usual.reach() * 0.15f)
            assertEquals("$fps a second", usual.fields().sum(), other.fields().sum(), usual.fields().sum() * 0.25f)
        }
    }

    // these scatter their points, so the numbers behind the shape are compared instead of the pictures
    private fun Any.shape(vararg names: String) = names.map { name ->
        "${javaClass.simpleName}.$name" to javaClass.getDeclaredField(name).apply { isAccessible = true }.getFloat(this)
    }

    @Test fun shapesFollowTheMusicAsQuicklyOnEveryScreen() {
        val music = music()
        fun halfASecondAt(fps: Int): List<Pair<String, Float>> {
            val attractor = StrangeAttractor(500)
            val sand = Cymatic(100)
            val line = Harmonograph()
            for (i in 0..fps / 2) {
                val time = i / fps.toFloat()
                attractor.update(music, time, 600f, 600f)
                sand.update(music, time, 600f, 600f)
                line.update(music, time, 600f, 600f)
            }
            return attractor.shape("a", "b", "cc", "dd") + sand.shape("m", "n") + line.shape("a", "b", "amp")
        }
        val usual = halfASecondAt(60)
        for (fps in listOf(30, 144, 240)) halfASecondAt(fps).zip(usual) { (name, other), (_, value) ->
            assertEquals("$name at $fps a second", value, other, 0.02f)
        }
    }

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

    @Test fun aLouderMomentLeavesTheCloudsWhereTheyAre() {
        val field = DriftField(40)
        fun at(time: Float, level: Float): Bitmap {
            field.update(music(level), time, 600f, 600f)
            return picture(600) { field.draw(this, colors) }
        }
        val quiet = at(600f, 0.6f)
        val louder = at(600f + 1 / 60f, 0.8f)
        val difference = louder.differenceTo(quiet)
        println("nebula: $difference")
        assertTrue("the clouds jumped ($difference)", difference < 0.1f)
        var later = louder
        for (i in 2..1_200) later = at(600f + i / 60f, 0.6f)
        assertTrue("and they do drift", later.differenceTo(quiet) > 0.1f)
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
