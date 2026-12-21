package com.aurora.music.desktop.audio

import java.net.DatagramSocket
import java.net.InetSocketAddress

// addresses set aside for documentation: only a computer with a way out to the internet has a route to them
private val OUTSIDE = listOf("192.0.2.1", "2001:db8::1")

/** Whether the computer is on a network at all. It only asks the routing table, nothing is sent. */
internal fun hasNetworkRoute(): Boolean = OUTSIDE.any { address ->
    try {
        DatagramSocket().use { it.connect(InetSocketAddress(address, 9)) }
        true
    } catch (_: Exception) {
        false
    }
}
