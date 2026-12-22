package com.aurora.music.data

import com.aurora.music.ai.DJ_SPEECH_PREFIX
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart

data class SpokenSeek(val songId: String, val positionMs: Long)
data class QueuedChapter(val chapter: SpokenChapter, val target: SpokenSeek)

object SpokenPlayback {
    data class QueueStart(val index: Int, val positionMs: Long)

    fun queueStart(queue: List<Song>, index: Int, resumeWholeItem: Boolean, points: ResumePoints?, prefs: PlaybackPrefs): QueueStart {
        val part = queue[index].spokenPart ?: return QueueStart(index, 0)
        if (!resumeEnabled(part, prefs)) return QueueStart(index, 0)
        val saved = points?.spokenPositionMs(part) ?: part.resumeMs
        val target = start(queue, index.takeUnless { resumeWholeItem }, saved) ?: return QueueStart(index, 0)
        val at = if (target.songId == queue[index].id) index else queue.indexOfFirst { it.id == target.songId }
        return QueueStart(at, target.positionMs)
    }

    /** A book's Play button can resume in another file. A tapped row always plays that file. */
    fun start(queue: List<Song>, picked: Int?, resumeMs: Long?): SpokenSeek? {
        val selected = queue.getOrNull(picked ?: 0) ?: return null
        val item = selected.spokenPart ?: return null
        val saved = resumeMs ?: 0
        val wholeBook = picked == null && queue.all { it.spokenPart?.itemId == item.itemId }
        val target = if (!wholeBook) selected else queue.firstOrNull { song ->
            song.spokenPart?.let { it.itemId == item.itemId && it.contains(saved) } == true
        } ?: selected
        val part = target.spokenPart ?: return null
        return SpokenSeek(target.id, if (part.contains(saved)) saved - part.startMs else 0)
    }

    /**
     * Where to go on when the queue moves into another book or episode, or null to stay. Reaching a book's first file goes to
     * the file it was left in; a later file was picked, so it stays. [left] is what played before.
     */
    fun entering(count: Int, index: Int, left: SpokenPart?, points: ResumePoints?, prefs: PlaybackPrefs, partAt: (Int) -> SpokenPart?): QueueStart? {
        val part = partAt(index) ?: return null
        if (part.itemId == left?.itemId || !resumeEnabled(part, prefs)) return null
        val saved = (points?.spokenPositionMs(part) ?: part.resumeMs ?: 0).takeIf { it > 0 } ?: return null
        if (part.contains(saved)) return QueueStart(index, saved - part.startMs)
        return if (part.startMs > 0) null else fileAt(count, part.itemId, saved, partAt)
    }

    /** The queued file of a book or episode that has [placeMs] in it. */
    fun fileAt(count: Int, itemId: String, placeMs: Long, partAt: (Int) -> SpokenPart?): QueueStart? {
        for (i in 0 until count) partAt(i)?.let { if (it.itemId == itemId && it.contains(placeMs)) return QueueStart(i, placeMs - it.startMs) }
        return null
    }

    /**
     * Where a book or episode was last heard when that was on another device, or null to stay at [positionMs] of its file.
     * [now] is fresh from the server, and here it was left at [leftAtMs].
     */
    fun heardElsewhere(now: SpokenPart, positionMs: Long, leftAtMs: Long): Long? = now.resumeMs?.takeIf {
        // the server's last word from this device is a little behind it
        it > 0 && now.resumeUpdatedAtMs > leftAtMs && kotlin.math.abs(it - now.startMs - positionMs) > REPORT_EVERY_MS
    }

    /** How much of a book or episode has been heard, from 0 to 1. A finished one keeps its place at the start until it's played again. */
    fun heard(part: SpokenPart, points: ResumePoints?): Double {
        val at = points?.spokenPositionMs(part) ?: part.resumeMs ?: 0
        return when {
            at <= 0 -> if (part.finished) 1.0 else 0.0
            part.totalDurationMs <= 0 -> 0.0
            else -> (at.toDouble() / part.totalDurationMs).coerceIn(0.0, 1.0)
        }
    }

    /** The first file when [songs] are the files of one book. Marking that file marks the whole book. */
    fun book(songs: List<Song>): Song? = songs.firstOrNull()?.takeIf { first ->
        val part = first.spokenPart
        part != null && !part.isPodcast && songs.all { it.spokenPart?.itemId == part.itemId }
    }

    fun chapters(queue: List<Song>, current: Song): List<QueuedChapter> {
        val id = current.spokenPart?.itemId ?: return emptyList()
        return queue.flatMap { song ->
            val part = song.spokenPart?.takeIf { it.itemId == id } ?: return@flatMap emptyList()
            part.chapters.filter { part.contains(it.startMs) }.map { chapter ->
                QueuedChapter(chapter, SpokenSeek(song.id, chapter.startMs - part.startMs))
            }
        }.distinctBy { it.chapter.startMs }.sortedBy { it.chapter.startMs }
    }

    /** Speech plays whole and alone, a crossfade would cut its last words or bury its first. */
    fun alone(id: String, spoken: Boolean): Boolean = spoken || id.startsWith("podcast:") || id.startsWith(DJ_SPEECH_PREFIX)

    fun resumeEnabled(part: SpokenPart, prefs: PlaybackPrefs): Boolean =
        if (part.isPodcast) prefs.resumePodcasts else prefs.resumeLongTracks

    private const val REPORT_EVERY_MS = 30_000L

    private fun SpokenPart.contains(time: Long) =
        time >= startMs && (durationMs <= 0 || time - startMs < durationMs)
}
