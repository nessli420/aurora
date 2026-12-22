package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.data.VisualizerPrefs
import com.aurora.music.playback.VisualizerController
import com.aurora.music.ui.screens.visualizer.VisualizerCanvas
import com.aurora.music.ui.screens.visualizer.VizColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VisualizerFrameRateDeviceTest {
    @Test fun theVisualizerIsDrawnAsOftenAsTheSettingAsks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val controller = VisualizerController(CoroutineScope(Dispatchers.Default))
        val drawn = AtomicInteger()
        var cap by mutableIntStateOf(15)
        fun perSecond(): Float {
            SystemClock.sleep(500)
            val from = SystemClock.elapsedRealtime()
            drawn.set(0)
            SystemClock.sleep(4_000)
            return drawn.get() * 1_000f / (SystemClock.elapsedRealtime() - from)
        }
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    VisualizerCanvas(controller, VisualizerPrefs(fpsCap = cap), VizColors(Color.Red, Color.Blue),
                        Modifier.fillMaxSize().drawBehind { drawn.incrementAndGet() })
                }
            }
            val slow = perSecond()
            assertTrue("$slow pictures a second instead of 15", slow in 8f..18f)
            instrumentation.runOnMainSync { cap = 30 }
            val usual = perSecond()
            assertTrue("$usual pictures a second instead of 30", usual in slow * 1.3f..36f)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
