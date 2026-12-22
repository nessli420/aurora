package com.aurora.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.MotionDurationScale
import com.aurora.music.ui.screens.stats.runSlide
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class RecapSlideTimerTest {
    private fun millisOnScreen(scale: Float, from: Float = 0f): Long = runBlocking {
        val clock = BroadcastFrameClock()
        val progress = Animatable(from)
        val setting = object : MotionDurationScale { override val scaleFactor = scale }
        val slide = launch(clock + setting) { runSlide(progress) }
        var time = 0L
        while (true) {
            yield()
            if (slide.isCompleted || time > 20_000) break
            clock.sendFrame(time * 1_000_000)
            time += 20
        }
        slide.cancel()
        time
    }

    @Test fun aSlideStaysUpEquallyLongWhateverThePhonesAnimationSpeed() {
        for (scale in listOf(1f, 0f, 0.5f, 10f)) assertEquals("scale $scale", 7_000.0, millisOnScreen(scale).toDouble(), 60.0)
    }

    @Test fun aSlideThatWasHeldGoesOnFromThere() = assertEquals(2_800.0, millisOnScreen(0f, from = 0.6f).toDouble(), 60.0)
}
