package com.aurora.music.data

import com.aurora.music.ai.DjSonic
import com.aurora.music.foryou.MixBuilder
import com.aurora.music.model.Song
import kotlin.math.abs
import kotlin.math.min

/** A provider can return several editions of a recording or recommend it from several seeds. */
internal class AutoplayPool(avoid: Collection<Song>, private val seedCount: Int, private val hides: (Song) -> Boolean) {
    private class Candidate(val song: Song, val artist: String, val ranks: DoubleArray)
    private val byRecording = LinkedHashMap<String, Candidate>()
    private val recordingById = HashMap<String, String>()
    private val blockedIds = avoid.mapTo(HashSet()) { it.id }
    private val blockedRecordings = avoid.mapTo(HashSet()) { Autoplay.recording(it.id, it.artist, it.title) }

    private fun eligibleRecording(song: Song): String? {
        if (song.id in blockedIds || !Autoplay.follows(song) || hides(song)) return null
        val recording = recordingById[song.id] ?: Autoplay.recording(song.id, song.artist, song.title)
        return recording.takeUnless { it in blockedRecordings }
    }

    fun accepts(song: Song): Boolean = eligibleRecording(song) != null

    fun add(seed: Int, list: List<Song>) {
        for ((position, song) in list.withIndex()) {
            val recording = eligibleRecording(song) ?: continue
            recordingById[song.id] = recording
            val candidate = byRecording.getOrPut(recording) {
                Candidate(song, Autoplay.artist(song.artist), DoubleArray(seedCount))
            }
            // Separate seed stations can corroborate a recording. Editions within one station get one vote.
            val rank = 1.0 / (1.0 + 0.13 * position + 0.025 * seed)
            candidate.ranks[seed] = maxOf(candidate.ranks[seed], rank)
        }
    }

    fun isEmpty(): Boolean = byRecording.isEmpty()

    fun capacity(): Int = byRecording.values.groupingBy { it.artist }.eachCount()
        .entries.sumOf { (artist, count) -> if (artist.isEmpty()) count else min(count, PER_ARTIST) }

    fun sequence(
        seeds: List<Song>, transitionsFrom: List<Song>, limit: Int,
        taste: AutoplayTaste, sonic: (String) -> FloatArray?,
    ): List<Song> {
        if (limit <= 0 || byRecording.isEmpty()) return emptyList()
        val remaining = byRecording.values.toMutableList()
        val vectors = buildMap {
            val ids = (seeds + transitionsFrom).mapTo(LinkedHashSet()) { it.id }
            remaining.mapTo(ids) { it.song.id }
            for (id in ids) {
                sonic(id)?.let { put(id, it) }
            }
        }
        val signals = DjSonic.signals(vectors)
        val styleWeights = mutableMapOf<String, Double>()
        seeds.forEachIndexed { index, seed ->
            for (style in MixBuilder.styles(seed.genre).keys) styleWeights.merge(style, 1.0 / (index + 1), Double::plus)
        }
        val strongestStyle = styleWeights.values.maxOrNull() ?: 1.0
        val seedWeight = seeds.indices.sumOf { 1.0 / (it + 1) }.coerceAtLeast(1.0)
        // A station's top result starts at 1. Agreement across stations and a matching style can
        // lift a deeper cut above it. Taste breaks close calls and cools down recent repeats.
        val base = remaining.associateWith { candidate ->
            val song = candidate.song
            val bestRank = candidate.ranks.max()
            val consensus = candidate.ranks.sum() - bestRank
            val style = MixBuilder.styles(song.genre).keys.maxOfOrNull { styleWeights.getOrDefault(it, 0.0) } ?: 0.0
            val acousticFit = seeds.mapIndexed { index, seed ->
                transition(signals[seed.id], signals[song.id]) / (index + 1)
            }.sum() / seedWeight
            bestRank + 0.48 * consensus + 0.72 * style / strongestStyle + acousticFit + taste.score(song)
        }
        val picked = mutableListOf<Song>()
        val counts = mutableMapOf<String, Int>()
        while (picked.size < limit && remaining.isNotEmpty()) {
            val previous = transitionsFrom.getOrNull(picked.size) ?: picked.lastOrNull() ?: seeds.firstOrNull()
            val previousArtist = previous?.let { Autoplay.artist(it.artist) }
            val previousSignal = signals[previous?.id]
            val next = remaining.maxBy { c ->
                val uses = counts.getOrDefault(c.artist, 0)
                val repeat = if (c.artist.isNotEmpty() && c.artist == previousArtist) 1.5 else 0.0
                base.getValue(c) + transition(previousSignal, signals[c.song.id]) - repeat - 0.13 * uses
            }
            picked += next.song
            remaining.remove(next)
            if (next.artist.isNotEmpty() && counts.merge(next.artist, 1, Int::plus) == PER_ARTIST) {
                remaining.removeAll { it.artist == next.artist }
            }
        }
        return picked
    }

    private companion object {
        const val PER_ARTIST = 2

        // Unknown measurements stay neutral. Half-time and double-time estimates can describe the same pulse.
        fun transition(a: DjSonic.Signal?, b: DjSonic.Signal?): Double {
            if (a == null || b == null) return 0.0
            val slow = min(a.bpm, b.bpm)
            val fast = maxOf(a.bpm, b.bpm)
            val tempoGap = min(fast - slow, abs(fast - 2 * slow)).toDouble() / slow
            return 0.48 * (0.5 - abs(a.energy - b.energy)) + 0.24 * (0.5 - (tempoGap / 0.3).coerceAtMost(1.0))
        }
    }
}
