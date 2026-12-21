package com.aurora.music.desktop.platform

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.awt.GraphicsEnvironment
import java.awt.Point

/** Where tests open real windows: the second monitor when there is one, so a run doesn't cover the screen someone is working on. */
internal object TestScreen {
    private const val INSET = 80

    val location: Point
        get() = GraphicsEnvironment.getLocalGraphicsEnvironment().run {
            val screen = screenDevices.firstOrNull { it != defaultScreenDevice } ?: defaultScreenDevice
            screen.defaultConfiguration.bounds.let { Point(it.x + INSET, it.y + INSET) }
        }

    val position: WindowPosition get() = location.let { WindowPosition(it.x.dp, it.y.dp) }
}
