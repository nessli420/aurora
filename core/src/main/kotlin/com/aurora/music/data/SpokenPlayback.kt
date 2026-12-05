package com.aurora.music.data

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

    fun chapters(queue: List<Song>, current: Song): List<QueuedChapter> {
        val id = current.spokenPart?.itemId ?: return emptyList()
        return queue.flatMap { song ->
            val part = song.spokenPart?.takeIf { it.itemId == id } ?: return@flatMap emptyList()
            part.chapters.filter { part.contains(it.startMs) }.map { chapter ->
                QueuedChapter(chapter, SpokenSeek(song.id, chapter.startMs - part.startMs))
            }
        }.distinctBy { it.chapter.startMs }.sortedBy { it.chapter.startMs }
    }

    fun resumeEnabled(part: SpokenPart, prefs: PlaybackPrefs): Boolean =
        if (part.isPodcast) prefs.resumePodcasts else prefs.resumeLongTracks

    private fun SpokenPart.contains(time: Long) =
        time >= startMs && (durationMs <= 0 || time - startMs < durationMs)
}
