package com.aurora.music.data

/** The playing queue as it's saved: the order from before shuffling belongs to a shuffled one, the marks to songs still in it. */
fun playingQueue(
    tracks: List<SavedTrack>, currentIndex: Int, positionMs: Long, repeat: Int, shuffle: Boolean, shuffleOrder: List<String>?,
    autoplay: Set<String>, smartShuffle: Boolean, smartPicks: Set<String>, origin: String?,
): SavedQueue {
    fun marked(ids: Set<String>) = ids.takeIf { it.isNotEmpty() }?.let { tracks.mapNotNull { track -> track.id?.takeIf(ids::contains) } }
    return SavedQueue(
        tracks = tracks,
        currentIndex = currentIndex.coerceAtLeast(0),
        positionSec = (positionMs / 1000).toInt().coerceAtLeast(0),
        shuffle = shuffle,
        repeat = repeat,
        shuffleOrder = shuffleOrder?.takeIf { shuffle },
        autoplay = marked(autoplay),
        smartShuffle = (smartShuffle && shuffle).takeIf { it },
        smartPicks = marked(smartPicks),
        origin = origin,
    )
}

/** The songs of a saved queue that can be delivered again. */
val SavedQueue.playable: List<SavedTrack> get() = tracks.orEmpty().filter { !it.id.isNullOrEmpty() && !it.streamUrl.isNullOrEmpty() }

/** Whether [ids] are only as much of this queue, from [first] on, as reached the player so far. Saving them alone would lose the rest. */
fun List<SavedTrack>.holds(ids: List<String>, first: Int): Boolean =
    first >= 0 && ids.isNotEmpty() && ids.size < size && first + ids.size <= size && ids.indices.all { ids[it] == this[first + it].id }

/** Saves a changed queue at once, but a place that only moves on with the music every few seconds and exactly on pause. */
class QueueSaver(private val store: QueueStore, private val clock: () -> Long = System::currentTimeMillis) {
    private var last: Pair<String, SavedQueue>? = null
    private var savedAtMs = 0L

    fun save(account: String, queue: SavedQueue, playing: Boolean, force: Boolean = false) {
        val now = clock()
        val saved = last?.takeIf { it.first == account }?.second
        if (!force && saved != null && saved.copy(positionSec = queue.positionSec) == queue) {
            if (saved.positionSec == queue.positionSec) return
            if (playing && now - savedAtMs < POSITION_MS) return
        }
        savedAtMs = now
        last = account to queue
        store.save(account, queue)
    }

    private companion object {
        const val POSITION_MS = 15_000L
    }
}
