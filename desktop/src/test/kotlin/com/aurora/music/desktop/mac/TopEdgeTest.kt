package com.aurora.music.desktop.mac

import com.aurora.music.desktop.platform.HostPlatform
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Rectangle

class TopEdgeTest {
    private val screen = Rectangle(1512, 0, 1512, 982)

    @Test fun thePlayerIsCentredAndLeavesTheNotchFree() {
        val notched = TopEdge(screen, 32, 185)
        assertEquals(Rectangle(2135, 0, 265, 32), notched.bounds(false))
        // nothing of the open controls may hide behind the camera
        assertEquals(32, notched.openTop)
        val plain = TopEdge(screen, 24, 0)
        assertEquals(screen.centerX, plain.bounds(false).centerX, 1.0)
        assertEquals(screen.centerX, plain.bounds(true).centerX, 1.0)
    }

    @Test fun readsThisMacsScreen() {
        assumeTrue(HostPlatform.isMac)
        val edge = runBlocking { withTimeout(5_000) { TopEdge.read() } }
        assertTrue("$edge", edge.height in 24..80 && edge.notch in 0..400)
    }
}
