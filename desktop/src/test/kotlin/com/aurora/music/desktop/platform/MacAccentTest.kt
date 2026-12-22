package com.aurora.music.desktop.platform

import com.aurora.music.desktop.mac.MacAccent
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.DefaultKeyboardFocusManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class MacAccentTest {
    private class Windows : DefaultKeyboardFocusManager() {
        fun front(window: Any?) = firePropertyChange("activeWindow", null, window)
        fun back(window: Any) = firePropertyChange("activeWindow", window, null)
    }

    @Test fun theAccentIsReadWhenAWindowComesToTheFrontAndNotInBetween() {
        val windows = Windows()
        val reads = AtomicInteger()
        val shown = CopyOnWriteArrayList<Int>()
        var accent: Int? = 1
        fun settle(expected: Int) {
            val until = System.currentTimeMillis() + 5_000
            while (reads.get() < expected && System.currentTimeMillis() < until) Thread.sleep(5)
            Thread.sleep(50)
            assertEquals(expected, reads.get())
        }
        MacAccent.listen(windows, { reads.incrementAndGet(); accent }, shown::add).use {
            settle(1)
            windows.back("window")
            settle(1)
            windows.front("window")
            settle(2)
            accent = 2
            settle(2)
            windows.front("window")
            settle(3)
            accent = null
            windows.front("window")
            settle(4)
        }
        windows.front("window")
        settle(4)
        assertEquals(listOf(1, 2), shown)
    }
}
