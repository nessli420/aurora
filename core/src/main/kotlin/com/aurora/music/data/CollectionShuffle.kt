package com.aurora.music.data

enum class CollectionShuffle {
    OFF, SHUFFLE, SMART;

    fun next(smartAvailable: Boolean = true): CollectionShuffle = when (this) {
        OFF -> SHUFFLE
        SHUFFLE -> if (smartAvailable) SMART else OFF
        SMART -> OFF
    }

    companion object {
        fun from(shuffle: Boolean, smartShuffle: Boolean): CollectionShuffle = when {
            !shuffle -> OFF
            smartShuffle -> SMART
            else -> SHUFFLE
        }
    }
}

/** Taps can arrive faster than the player reports its new queue order. */
class ShuffleTaps(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var pending = 0
    private var waitingFor: Boolean? = null
    private var sentAtMs = 0L
    var commandId = 0L
        private set

    fun enqueue() {
        // A command superseded on the transport may never publish its requested state.
        // Only another tap retries, starting from the mode the player actually reports.
        if (waitingFor != null && nowMs() - sentAtMs >= ACK_TIMEOUT_MS) clear()
        pending++
    }

    fun awaitMode(shuffled: Boolean): Long {
        waitingFor = shuffled
        sentAtMs = nowMs()
        return ++commandId
    }

    fun commandFailed(id: Long) {
        if (waitingFor != null && commandId == id) clear()
    }

    fun clear() {
        pending = 0
        waitingFor = null
    }

    fun next(shuffle: Boolean, smart: Boolean, smartAvailable: Boolean): CollectionShuffle? {
        if (waitingFor != null && waitingFor != shuffle) return null
        waitingFor = null
        if (pending == 0) return null
        pending--
        val mode = CollectionShuffle.from(shuffle, smart).next(smartAvailable)
        val enable = mode != CollectionShuffle.OFF
        if (enable != shuffle) awaitMode(enable)
        return mode
    }

    private companion object { const val ACK_TIMEOUT_MS = 5_000L }
}

/** A row starts that occurrence first. The collection's Play button lets any track lead. */
fun <T> List<T>.shuffledStartingAt(pickedIndex: Int?): List<T> {
    if (pickedIndex == null || pickedIndex !in indices) return shuffled()
    val order = toMutableList()
    val picked = order.removeAt(pickedIndex)
    order.shuffle()
    order.add(0, picked)
    return order
}
