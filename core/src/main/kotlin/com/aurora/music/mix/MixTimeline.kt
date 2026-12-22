package com.aurora.music.mix

import kotlin.math.max

/** The clips of a project in the order they start, so a player finds the few it needs without walking a mix of thousands. */
class MixTimeline(val project: MixProject) {
    private val clips = project.clips.sortedBy { it.startSec }
    private val longest = clips.maxOfOrNull { it.durationSec } ?: 0f
    private val soloed = clips.any { it.solo }
    private val master = MixMath.amplitude(project.masterDb)
    val durationSec = project.durationSec

    /** Every clip with a part between the two positions, in the order they start. */
    fun between(fromSec: Float, toSec: Float): List<MixClip> =
        clips.subList(startedBy(fromSec - longest - 1f), startedBy(toSec)).filter { it.endSec > fromSec }

    /** The level of each clip that is due at [positionSec], by its id. Those [without] a sound don't take from the others. */
    fun levels(positionSec: Float, without: Set<String> = emptySet()): Map<String, Float> {
        val raw = between(positionSec, positionSec).filter { it.id !in without }
            .associate { it.id to if (soloed && !it.solo) 0f else MixMath.envelope(it, positionSec) }
        val divisor = if (project.protectPeaks) max(1f, raw.values.sum()) else 1f
        return raw.mapValues { it.value / divisor * master }
    }

    /** Whether a clip fades at [positionSec], or one starts, ends or begins to fade within [aheadSec] of it. */
    fun changing(positionSec: Float, aheadSec: Float): Boolean = between(positionSec - aheadSec, positionSec + aheadSec).any {
        positionSec - it.startSec < it.fadeInSec + aheadSec || it.endSec - positionSec < it.fadeOutSec + aheadSec
    }

    /** The first clip after [positionSec] that isn't one of [failed], from the top again when the mix comes back to it. */
    fun next(positionSec: Float, failed: Set<String>, loop: Boolean): MixClip? =
        clips.firstOrNull { it.startSec > positionSec && it.id !in failed } ?: if (loop) clips.firstOrNull { it.id !in failed } else null

    private fun startedBy(positionSec: Float) = clips.binarySearch { if (it.startSec <= positionSec) -1 else 1 }.inv()
}
