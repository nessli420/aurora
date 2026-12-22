package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.model.Song
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** Search results change while they are being typed for, also under a finger that is already on one. */
class SongRowPressDeviceTest {
    private fun song(title: String) = Song(title.lowercase(), title, "Artist", "Album", "", 180)

    @Test fun aPressDoesntPlayTheSongThatTookThePlaceOfTheOneTouched() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        var songs by mutableStateOf(listOf(song("Before")))
        val played = mutableListOf<String>()
        var row = Rect.Zero
        var downTime = 0L
        fun touch(action: Int) = instrumentation.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, row.left + row.width / 3, row.center.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun awaitTitle(expected: String) {
            val deadline = SystemClock.uptimeMillis() + 3000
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
            throw AssertionError("Expected $expected, saw $shown")
        }
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    AuroraTheme {
                        LazyColumn {
                            items(songs) { song ->
                                SongRow(song, isPlaying = false, isLiked = false, onClick = { played += song.id }, onToggleLike = {},
                                    modifier = Modifier.onGloballyPositioned { row = it.boundsInWindow() })
                            }
                        }
                    }
                }
            }
            awaitTitle("Before")
            touch(MotionEvent.ACTION_DOWN)
            instrumentation.runOnMainSync { songs = listOf(song("After")) }
            awaitTitle("After")
            touch(MotionEvent.ACTION_UP)
            instrumentation.waitForIdleSync()
            assertEquals(emptyList<String>(), played)
            // the next tap is meant for it
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            instrumentation.waitForIdleSync()
            assertEquals(listOf("after"), played)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
