package com.aurora.music.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.SeekStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.LocalPlaybackPosition
import com.aurora.music.ui.screens.player.SeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SeekBarDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val position = mutableFloatStateOf(30f)
    private val seeks = CopyOnWriteArrayList<Float>()
    private val dragging = CopyOnWriteArrayList<Boolean>()
    private var bounds = Rect.Zero

    @Test fun aScreenReaderHearsThePlaceAndMovesItInBothStyles() {
        for (style in listOf(SeekStyle.WAVEFORM, SeekStyle.BAR)) withSeekBar(style) {
            seeks.clear()
            val seek = seekNode()
            assertTrue("A screen reader passes it by", AccessibilityNodeInfoCompat.wrap(seek).isScreenReaderFocusable)
            assertEquals(.25f, seek.rangeInfo.current, .01f)
            val half = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, .5f) }
            assertTrue(seek.performAction(AccessibilityAction.ACTION_SET_PROGRESS.id, half))
            await("one seek to the middle") { seeks.toList() == listOf(.5f) }
        }
    }

    @Test fun aDragOnThePlainBarSeeksOnceWhenItIsLetGo() = withSeekBar(SeekStyle.BAR) { activity ->
        seekNode()
        var downTime = 0L
        fun touch(action: Int, fraction: Float) = instrumentation.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, bounds.left + bounds.width * fraction,
                bounds.top + 22 * activity.resources.displayMetrics.density, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, .25f)
        for (step in 6..15) {
            touch(MotionEvent.ACTION_MOVE, step / 20f)
            SystemClock.sleep(20)
        }
        await("the thumb under the finger") { seekNode().rangeInfo.current > .6f }
        // the video controls stay for as long as this says so
        await("the drag to be told") { dragging.last() }
        assertTrue("Sought on the way: $seeks", seeks.isEmpty())
        touch(MotionEvent.ACTION_UP, .75f)
        await("one seek on release") { seeks.size == 1 }
        await("the end of the drag") { !dragging.last() }
        assertEquals(.75f, seeks.single(), .1f)
    }

    private fun withSeekBar(style: Int, test: (MainActivity) -> Unit) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    CompositionLocalProvider(LocalPlaybackPosition provides position) {
                        // the player around the bar takes taps too
                        Box(Modifier.width(240.dp).clickable {}.onGloballyPositioned { bounds = it.boundsInWindow() }) {
                            SeekBar(120, false, Color.Red, 1, style, 60, onSeek = { seeks += it }, onSeekingChanged = { dragging += it })
                        }
                    }
                }
            }
            test(activity)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun seekNode(): AccessibilityNodeInfo {
        val label = appString(R.string.tablet_seek)
        // compose hands the name of a control that has parts to a child of its own
        fun named(node: AccessibilityNodeInfo?) = node?.contentDescription?.toString() == label
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            if (node.rangeInfo != null && (named(node) || (0 until node.childCount).any { named(node.getChild(it)) })) node
            else (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
        var found: AccessibilityNodeInfo? = null
        await("a seek bar with a range") { found = instrumentation.uiAutomation.rootInActiveWindow?.let(::find); found != null }
        // not the copy the system keeps between two events
        return requireNotNull(found).also { it.refresh() }
    }

    private fun await(what: String, done: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 5_000
        while (!done()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Expected $what, sought $seeks")
            SystemClock.sleep(30)
        }
    }
}
