package com.aurora.music.data

import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A book or episode that comes back with a saved queue, or goes on after a long pause, may have been heard further on
 * another device. Its server is asked while it already plays here, so nothing waits for a slow one.
 */
class SpokenCatchUp(
    private val scope: CoroutineScope,
    private val points: ResumePoints,
    private val place: suspend (songId: String, part: SpokenPart) -> SpokenPart?,
) {
    private var question: Job? = null
    private var pausedAt: Long? = null

    /** What plays until the answer is there must not be reported, or the server takes it for the newest place. */
    val asking: Boolean get() = question?.isActive == true

    /** Calls [goOn] with the place in the whole book or episode, unless this device was the last to play it. */
    fun ask(songId: String, part: SpokenPart, positionMs: Long, goOn: suspend (placeMs: Long) -> Unit) {
        val leftAt = points.spokenSavedAtMs(part)
        question?.cancel()
        question = scope.launch {
            val now = try { withTimeoutOrNull(WAIT_MS) { place(songId, part) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            // not reached yet, so the next play asks again however short the pause was
            if (now == null) { if (pausedAt != null) pausedAt = 0 }
            else SpokenPlayback.heardElsewhere(now, positionMs, leftAt)?.let { goOn(it) }
        }
    }

    /** Another item, or another place picked by hand. From here on that counts. */
    fun moved(playing: Boolean, nowMs: Long = System.currentTimeMillis()) {
        question?.cancel()
        pausedAt = if (playing) null else nowMs
    }

    /** Told when playing starts or stops. True when it goes on after a pause long enough to have listened somewhere else. */
    fun goesOn(playing: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val since = pausedAt
        pausedAt = if (playing) null else since ?: nowMs
        return playing && since != null && nowMs - since >= PAUSE_MS
    }

    private companion object {
        const val WAIT_MS = 5_000L
        const val PAUSE_MS = 60_000L
    }
}
