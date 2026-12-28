package com.aurora.music.desktop.mac

import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// macos keeps the accent as a numbered choice in the global defaults; no key means the default blue (multicolour)
object MacAccent {
    private val colors = mapOf(
        -1 to 0xFF8C8C8C.toInt(), // graphite
        0 to 0xFFFF5257.toInt(),  // red
        1 to 0xFFF7821B.toInt(),  // orange
        2 to 0xFFFFC600.toInt(),  // yellow
        3 to 0xFF62BA46.toInt(),  // green
        4 to 0xFF007AFF.toInt(),  // blue
        5 to 0xFFA550A7.toInt(),  // purple
        6 to 0xFFF74F9E.toInt(),  // pink
    )

    fun read(): Int? {
        val process = ProcessBuilder("/usr/bin/defaults", "read", "-g", "AppleAccentColor").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroy()
        val choice = if (process.exitValue() == 0) output.toIntOrNull() else 4
        return colors[choice ?: 4]
    }

    // it's only ever changed in system settings, so it's read again whenever a window of aurora comes back to the front
    fun listen(onChange: (Int) -> Unit): AutoCloseable = listen(KeyboardFocusManager.getCurrentKeyboardFocusManager(), ::read, onChange)

    internal fun listen(windows: KeyboardFocusManager, read: () -> Int?, onChange: (Int) -> Unit): AutoCloseable {
        val reader = Executors.newSingleThreadExecutor { Thread(it, "mac-accent").apply { isDaemon = true } }
        var last: Int? = null
        fun check() = reader.execute {
            val now = runCatching(read).getOrNull()
            if (now != null && now != last) {
                last = now
                onChange(now)
            }
        }
        val listener = PropertyChangeListener { if (it.newValue != null) check() }
        windows.addPropertyChangeListener(ACTIVE_WINDOW, listener)
        check()
        return AutoCloseable {
            windows.removePropertyChangeListener(ACTIVE_WINDOW, listener)
            reader.shutdown()
        }
    }

    private const val ACTIVE_WINDOW = "activeWindow"
}
