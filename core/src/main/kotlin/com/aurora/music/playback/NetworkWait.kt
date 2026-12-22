package com.aurora.music.playback

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/** The time one song waits for a network, about ten minutes however often it's asked for, see [LostConnection]. */
class NetworkWait(private val online: () -> Boolean, private var leftMs: Long = LIMIT_MS) {
    suspend fun await() {
        while (leftMs > 0 && !online()) {
            val step = minOf(POLL_MS, leftMs)
            delay(step)
            leftMs -= step
        }
    }

    private companion object {
        const val LIMIT_MS = 10 * 60_000L
        const val POLL_MS = 2_000L
    }
}

/** Tells the failed tries of a load since the network came back from those without one, which say nothing about the server. */
class OnlineTries {
    private val offline = ConcurrentHashMap<Long, Int>()

    fun count(load: Long, errorCount: Int, online: Boolean): Int {
        if (!online) offline[load] = errorCount
        // a load that got on starts counting again
        val before = offline[load]?.takeIf { it < errorCount } ?: 0
        return if (online) errorCount - before else errorCount
    }

    fun over(load: Long) { offline.remove(load) }
}
