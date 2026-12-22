package com.aurora.music.mix

import com.aurora.music.playback.PlaybackRecovery

/**
 * Gets a mix past clips that can't be played. The others play on, and where only such a clip is due the mix moves to
 * the next one, by the rules the queue has for its songs.
 */
class MixRecovery {
    sealed interface Step {
        data class Skip(val skipped: MixClip, val next: MixClip) : Step
        data class Stop(val failed: MixClip) : Step
    }

    private var rules = PlaybackRecovery()
    private val broken = mutableSetOf<String>()
    private var current: String? = null

    /** The clips to leave out, by id. */
    val failed: Set<String> get() = broken

    fun fail(id: String) { broken += id }

    /** The clip was changed and may play now. */
    fun retry(id: String) { broken -= id }

    /** A clip the mix has left behind gets another try when it comes round again. */
    fun forgetOutside(near: List<MixClip>) { if (broken.isNotEmpty()) broken.retainAll(near.mapTo(HashSet()) { it.id }) }

    /** The listener pressed play or went somewhere else, so every clip is worth another try. */
    fun reset() {
        rules = PlaybackRecovery()
        broken.clear()
        current = null
    }

    /** Clip [id], the last one to start, played for another [ms]. */
    fun heard(id: String, ms: Long) {
        if (id != current) { current = id; rules.songChanged() }
        rules.heard(ms)
    }

    /** What to do at [positionSec], or null to play on. A clip that broke part way is given one more try first. */
    fun step(timeline: MixTimeline, positionSec: Float, loop: Boolean): Step? {
        if (broken.isEmpty()) return null
        val due = timeline.between(positionSec, positionSec)
        if (due.isEmpty() || due.any { it.id !in broken }) return null
        val clip = due.last()
        heard(clip.id, 0)
        val next = timeline.next(positionSec, broken, loop)
        return when (rules.failed(next != null)) {
            PlaybackRecovery.Step.REOPEN -> { due.forEach { retry(it.id) }; null }
            PlaybackRecovery.Step.SKIP -> Step.Skip(clip, checkNotNull(next))
            PlaybackRecovery.Step.STOP -> Step.Stop(clip)
        }
    }
}
