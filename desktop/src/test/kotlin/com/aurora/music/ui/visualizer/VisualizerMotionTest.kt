package com.aurora.music.ui.visualizer

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.playback.VisualizerController
import com.aurora.music.ui.screens.visualizer.Cymatic
import com.aurora.music.ui.screens.visualizer.Harmonograph
import com.aurora.music.ui.screens.visualizer.ParticleField
import com.aurora.music.ui.screens.visualizer.StrangeAttractor
import com.aurora.music.ui.screens.visualizer.VizColors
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
}
