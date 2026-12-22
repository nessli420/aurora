package com.aurora.music.desktop.platform

import java.awt.desktop.QuitResponse

/** Quit requests from macOS. It waits for each answer and calls off a log-out or restart when one is refused, so all are granted once Aurora has closed. */
internal class QuitRequests {
    private val waiting = mutableListOf<QuitResponse>()

    fun add(response: QuitResponse) {
        synchronized(waiting) { waiting += response }
    }

    // granting one ends the process, so this comes last
    fun answer() {
        val granted = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        granted.forEach(QuitResponse::performQuit)
    }
}
