package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.components.ReflowingRow
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailFlowRowTest {
    @Test fun wrappedControlsAndTheFollowingSongsMoveTogetherAndCanReverse() {
        var width by mutableIntStateOf(159)
        lateinit var action: LayoutCoordinates
        lateinit var song: LayoutCoordinates
        EdtScene(320, 240) {
            Column(Modifier.width(width.dp)) {
                ReflowingRow(8.dp, 8.dp) { motion ->
                    repeat(3) { index ->
                        Box(motion.size(48.dp).onGloballyPositioned { if (index == 2) action = it })
                    }
                }
                Box(Modifier.size(40.dp).onGloballyPositioned { song = it })
            }
        }.use { scene ->
            fun frame(millis: Long = 16): Pair<Offset, Float> {
                scene.frame(millis).close()
                return edt { action.localToRoot(Offset.Zero) to song.localToRoot(Offset.Zero).y }
            }
            frame()
            val start = frame(1000)
            width = 160
            val halfway = (1..20).asSequence().map { frame() }
                .firstOrNull { (control, firstSong) -> control.x in 5f..100f && control.y in 4f..50f && firstSong in 52f..100f }
            assertTrue("control or song jumped directly to its new row", halfway != null)
            width = 159
            val returning = List(24) { frame() }
            assertTrue("control skipped the return transition", returning.any { (control, _) -> control.y > halfway!!.first.y && control.y < start.first.y })
            assertEquals(start, frame(1000))
        }
    }
}
