package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.natives.OutputTap
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.proof.NoProof
import com.aurora.music.playback.proof.ProofFlags
import com.aurora.music.playback.proof.ProofPlan
import com.aurora.music.playback.proof.ProofPoint
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofRing
import com.aurora.music.playback.proof.ProofSong
import com.aurora.music.playback.proof.ProofSource
import com.aurora.music.playback.proof.ProofTaps
import com.aurora.music.playback.proof.ProofTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReferenceArray

/** a song that plays. each has a higher number than those before it, also in other outputs, and keeps it through a seek. */
internal class ProofTrack(val number: Int, val obstacle: ProofReason?)

/** what is known of the samples; [floats] when they come as 32-bit floats, which hold 24 bits. */
internal fun StreamInfo.proofSong(floats: Boolean): ProofSong {
    val format = sampleFormat
    return if (format.kind != SampleKind.INTEGER || dsd) ProofSong() else ProofSong(format.bits, format.bits <= 24 || !floats)
}

/** tells the bit-perfect check where each decoded sample has to come out, in frames of the engine's stream. only its thread is used, as by [run]. */
internal class EngineProof(private val run: (() -> Unit) -> Unit) {
    private class Join(val frame: Long, val song: Int)

    private val current = MutableStateFlow<ProofTarget>(NoProof(ProofReason.NOTHING_PLAYING))
    val target: StateFlow<ProofTarget> = current.asStateFlow()

    // also asked for by the check
    private val songs = AtomicReferenceArray<Pair<Int, ProofSong>>(KEPT_SONGS)
    private var lastSong = 0
    private var song = 0
    private val joins = ArrayDeque<Join>()

    private var source: Source? = null
    private var barrier: ProofReason? = null
    private var reference: ProofRing? = null
    private var tap: OutputTap? = null
    // marks that found no room
    private var owed = false

    // all frames the output took, and how many there were when the engine's stream began
    private var handed = 0L
    private var base = 0L
    private var epoch = 0
    private var epochFrom = 0L
    private var starts = false
    // the newest song that the output took something of
    private var reached = 0
    // where two graphs of the chain stop to overlap
    private var blendedTo = 0L
    // a pause let go of the output, and the same one comes back
    private var resting = false

    fun opened(output: AudioOutput, bufferMs: Int) {
        closed()
        val point = output.proofPoint
        barrier = when {
            point == null -> ProofReason.NO_OUTPUT
            !output.exclusive -> ProofReason.SHARED
            output.dop -> ProofReason.DSD
            else -> null
        }
        if (point != null && barrier == null) source = Source(output, point, bufferMs)
    }

    /** [resting] is an output that a pause let go of, so what was found still holds. */
    fun closed(resting: Boolean = false) {
        reach()
        this.resting = resting
        source = null
        barrier = null
        detach()
        handed = 0
        base = 0
    }

    fun wrote(frames: Int) { handed += frames }

    /** what the output still had is dropped, and the engine's stream begins at 0 again. */
    fun restart() {
        reach()
        epoch++
        base = handed
        epochFrom = base
        joins.clear()
        blendedTo = 0
        starts = true
    }

    /** [heard] is the same song, which goes on, but a later one may have been compared already and there is no way back. */
    fun number(track: OpenTrack, deck: Deck, heard: ProofTrack?): ProofTrack {
        val info = track.info
        val obstacle = when {
            info.dsd || info.dsdRate > 0 -> ProofReason.DSD
            info.channels > 2 -> ProofReason.SURROUND
            deck.pace != Pace.NONE -> ProofReason.SPEED
            info.decimatedFrom > 0 || deck.chain.format?.resampling == true -> ProofReason.RATE
            else -> null
        }
        if (heard != null && heard.number >= maxOf(reached, joins.lastOrNull()?.song ?: 0)) return ProofTrack(heard.number, obstacle)
        val number = ++lastSong
        songs.set(number % KEPT_SONGS, number to info.proofSong(track.decoder.floats))
        return ProofTrack(number, obstacle)
    }

    /** [track] is what is decoded from here on, and its sound begins at [frame]. */
    fun join(frame: Long, track: ProofTrack) {
        song = track.number
        // what comes before the first song is its silence
        val join = Join(if (joins.isEmpty()) epochFrom else base + frame, song)
        if (joins.size == KEPT_JOINS) joins.removeFirst()
        joins.addLast(join)
        mark(join)
    }

    /** what comes out from [frame] on is [added] frames later, so what was read before can't be found there any more. both mix for up to [blend] frames. */
    fun delayed(frame: Long, added: Int, blend: Int) {
        epoch++
        epochFrom = base + frame
        blendedTo = maxOf(blendedTo, frame + blend)
        val before = songAt(epochFrom)
        val later = joins.filter { it.frame > epochFrom }
        joins.clear()
        joins.addLast(Join(epochFrom, before))
        for (join in later) joins.addLast(Join(maxOf(epochFrom, join.frame + added), join.song))
        markAll()
    }

    fun blending(at: Long) = at < blendedTo

    /** before they are processed. */
    fun decoded(samples: DoubleArray, frames: Int, at: Long) = push(samples, frames, at, song)

    /** the song before it has the silence of a gap. */
    fun silent(at: Long, frames: Int) = push(SILENCE, frames, at, songAt(base + at))

    private fun push(samples: DoubleArray, frames: Int, at: Long, song: Int) {
        val ring = reference ?: return
        if (owed) markAll()
        ring.push(samples, frames, 2, epoch, song, base + at, if (starts) ProofFlags.STARTS else 0)
        starts = false
    }

    /** fades change these, so nothing is said about them. has to come before they go out. */
    fun leftOut(at: Long, frames: Int) {
        val ring = reference ?: return
        val from = base + at
        val song = songAt(from)
        val before = (epochFrom - from).coerceIn(0, frames.toLong()).toInt()
        if (before > 0) ring.note(from, before, epoch - 1, song, ProofFlags.LEFT_OUT)
        if (before < frames) ring.note(from + before, frames - before, epoch, song, ProofFlags.LEFT_OUT)
    }

    /** with a [heard] song of null or without an output one of them is being opened, and only a pause [waits] with that. */
    fun tell(idle: Boolean, waits: Boolean, heard: ProofTrack?) {
        val source = source
        val reason = when {
            idle -> ProofReason.NOTHING_PLAYING
            source == null && barrier == null -> if (waits && !(resting && current.value is Source)) ProofReason.NOTHING_PLAYING else return
            heard == null -> return
            else -> barrier ?: heard.obstacle
        }
        if (reason != null) {
            if ((current.value as? NoProof)?.reason != reason) current.value = NoProof(reason)
        } else if (source != null) current.value = source
    }

    private fun songAt(frame: Long) = (joins.lastOrNull { it.frame <= frame } ?: joins.firstOrNull())?.song ?: song

    private fun reach() { joins.lastOrNull { it.frame < handed }?.let { reached = maxOf(reached, it.song) } }

    private fun attach(ring: ProofRing, tap: OutputTap) {
        reference = ring
        this.tap = tap
        // the decoder is in the middle of something
        starts = false
        markAll()
    }

    private fun detach() {
        reference = null
        tap = null
        owed = false
    }

    private fun markAll() {
        owed = false
        for (join in joins) mark(join)
    }

    private fun mark(join: Join) {
        if (tap?.mark(join.frame, epoch, join.song) == false) owed = true
    }

    private inner class Source(private val output: AudioOutput, override val point: ProofPoint, private val bufferMs: Int) : ProofSource {
        override val rate = output.sampleRate
        override val channels = 2
        override val queuedFrames: Long get() {
            val ring = runCatching { output.status().ringFrames }.getOrDefault(0)
            return maxOf(ring.toLong(), bufferMs.toLong() * rate / 1000) + DECK_FRAMES
        }

        override fun song(number: Int) = songs.get(number % KEPT_SONGS)?.takeIf { it.first == number }?.second ?: ProofSong()

        override fun open(plan: ProofPlan): ProofTaps? {
            val ring = ProofRing(plan.referenceBytes)
            val tap = output.openProof(plan.outputBytes) ?: return null
            run { if (source === this) attach(ring, tap) }
            return ProofTaps(ring, tap) {
                tap.stop()
                run { if (reference === ring) detach() }
            }
        }
    }

    private companion object {
        const val KEPT_SONGS = 64
        // an output takes 16 marks at once
        const val KEPT_JOINS = 8
        // what the decks hold between the decoder and the output
        const val DECK_FRAMES = 8L * BLOCK_FRAMES
        val SILENCE = DoubleArray(maxOf(BLOCK_FRAMES, DECODE_FRAMES) * 2)
    }
}
