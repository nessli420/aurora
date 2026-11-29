package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An in-memory replacement keeps the original Songs and millisecond playhead intact. */
data class ReplacedQueue(
    val songs: List<Song>,
    val settings: SavedQueue,
    val positionMs: Long,
    val playWhenReady: Boolean,
)

/** One previous queue per playback owner. An older notification cannot undo a newer replacement. */
class QueueUndo {
    private val offered = MutableStateFlow<Long?>(null)
    val token = offered.asStateFlow()
    private var sequence = 0L
    private var epoch = 0
    private var previous: ReplacedQueue? = null

    fun offer(queue: ReplacedQueue, accountEpoch: Int) {
        previous = queue
        epoch = accountEpoch
        offered.value = ++sequence
    }

    fun take(token: Long, accountEpoch: Int): ReplacedQueue? {
        if (offered.value != token) return null
        val queue = previous.takeIf { epoch == accountEpoch }
        clear()
        return queue
    }

    fun clear() {
        previous = null
        offered.value = null
    }
}
