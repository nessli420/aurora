package com.aurora.music.data.remote

import okhttp3.ConnectionPool

/**
 * Drops idle connections when the device moves to another network. The old network can stay up beside the new one, and
 * a YouTube link asked for over it is made out to an address the player no longer opens it from (403).
 */
class NetworkSwitch(private val pool: ConnectionPool) {
    private var current: Any? = null

    /** [network] identifies the network in use; repeats are ignored. */
    @Synchronized fun on(network: Any) {
        if (network == current) return
        if (current != null) pool.evictAll()
        current = network
    }
}
