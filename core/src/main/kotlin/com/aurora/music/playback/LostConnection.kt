package com.aurora.music.playback

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * How long a stream waits before it asks again. A lost connection is waited out with the song in place, as skipping
 * on would only fail the next song too; every other error keeps the player's own few quick tries.
 */
object LostConnection {
    /** The wait before try number [errorCount] + 1, or null when the connection isn't the problem or stays away. */
    fun retryDelayMs(error: Throwable, errorCount: Int, online: Boolean, status: Int? = null): Long? {
        if (online && !isTemporary(status) && !isConnectionLoss(error)) return null
        val tries = if (online) ONLINE_TRIES else OFFLINE_TRIES
        return if (errorCount > tries) null else (errorCount * 1_000L).coerceIn(1_000L, MAX_DELAY_MS)
    }

    /** A bare [EOFException] comes from reading the song itself: a file cut short on the server stays that way. */
    fun isConnectionLoss(error: Throwable): Boolean = error !is EOFException && generateSequence(error) { it.cause }.take(8).any {
        it is UnknownHostException || it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException ||
            it is SocketException || it is EOFException || it is ProtocolException ||
            it is IOException && it.javaClass.simpleName in HTTP2_RESETS
    }

    /** A server, or the proxy before it, saying "not now". */
    fun isTemporary(status: Int?): Boolean = status in TEMPORARY

    private val TEMPORARY = setOf(408, 429, 502, 503, 504)
    private val HTTP2_RESETS = setOf("StreamResetException", "ConnectionShutdownException")
    private const val MAX_DELAY_MS = 5_000L
    /** About half a minute: a server restarting, or a phone moving from Wi-Fi to mobile data. */
    private const val ONLINE_TRIES = 8
    /** About ten minutes without any network, such as a train in a tunnel. */
    private const val OFFLINE_TRIES = 120
}
