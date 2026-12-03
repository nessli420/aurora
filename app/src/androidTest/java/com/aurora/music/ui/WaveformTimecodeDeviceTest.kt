package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.data.SeekStyle
import com.aurora.music.ui.components.LocalPlaybackPosition
import com.aurora.music.ui.screens.player.SeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveformTimecodeDeviceTest {
    @Test fun touchPreviewsTheTimecodeUntilPlaybackAcknowledgesTheSeek() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val position = mutableFloatStateOf(5f)
        val seeks = mutableListOf<Float>()
        var bounds = Rect.Zero
        var downTime = 0L
        fun touch(action: Int, fraction: Float) = instrumentation.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, bounds.left + bounds.width * fraction,
                bounds.top + 12 * activity.resources.displayMetrics.density, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun awaitLabel(expected: String) {
            val deadline = SystemClock.uptimeMillis() + 2000
            var shown = emptyList<String>()
            do {
                instrumentation.runOnMainSync {
                    shown = (activity.window.decorView as ViewGroup).descendants.filterIsInstance<RootForTest>()
                        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
                        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }.toList()
                }
                if (expected in shown) return
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < deadline)
            throw AssertionError("Expected timecode $expected, saw $shown")
        }
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    CompositionLocalProvider(LocalPlaybackPosition provides position) {
                        Box(Modifier.width(240.dp).onGloballyPositioned { bounds = it.boundsInWindow() }) {
                            SeekBar(120, false, Color.Red, 1, SeekStyle.WAVEFORM, 60, onSeek = { seeks += it })
                        }
                    }
                }
            }
            awaitLabel("0:05")
            touch(MotionEvent.ACTION_DOWN, .25f)
            awaitLabel("0:30")
            touch(MotionEvent.ACTION_MOVE, .75f)
            instrumentation.runOnMainSync { position.floatValue = 6f }
            awaitLabel("1:30")
            assertTrue(seeks.isEmpty())
            touch(MotionEvent.ACTION_UP, .75f)
            awaitLabel("1:30")
            assertEquals(listOf(.75f), seeks)
            instrumentation.runOnMainSync { position.floatValue = 91f }
            awaitLabel("1:31")
            touch(MotionEvent.ACTION_DOWN, .5f)
            touch(MotionEvent.ACTION_MOVE, -.1f)
            awaitLabel("0:00")
            touch(MotionEvent.ACTION_CANCEL, -.1f)
            awaitLabel("1:31")
            assertEquals(listOf(.75f), seeks)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
