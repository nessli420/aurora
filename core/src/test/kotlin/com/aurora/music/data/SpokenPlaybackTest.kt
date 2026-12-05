package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import org.junit.Assert.*
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class SpokenPlaybackTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(id: String, start: Long, resume: Long? = 72_500L, item: String = "book") =
        Song(id, id, "", "", "", 60, spokenPart = SpokenPart(item, start, 60_000,
            chapters = listOf(SpokenChapter("Chapter $id", start + 1_200)), resumeMs = resume,
            resumeUpdatedAtMs = 100, totalDurationMs = 120_000))
    private val first = file("first", 0)
    private val second = file("second", 60_000)
    private val other = file("episode", 0, item = "another-book")

    @Test fun headerResumesInCorrectFileAndAnExplicitRowStaysInItsFile() {
        val queue = listOf(first, second)
        assertEquals(SpokenSeek("second", 12_500), SpokenPlayback.start(queue, null, 72_500))
        assertEquals(SpokenSeek("first", 0), SpokenPlayback.start(queue, 0, 72_500))
        assertEquals(SpokenSeek("second", 0), SpokenPlayback.start(queue, null, 60_000))
        assertEquals(SpokenSeek("first", 0), SpokenPlayback.start(queue, null, 120_000))
        assertEquals(SpokenSeek("episode", 15_000), SpokenPlayback.start(listOf(other, first, second), 0, 15_000))
        assertEquals(SpokenSeek("first", 0), SpokenPlayback.start(listOf(first, other, second), null, 72_500))
    }

    @Test fun chapterDestinationsOnlyUseAvailableFilesFromTheCurrentBook() {
        val queue = listOf(second, other, first)
        val chapters = SpokenPlayback.chapters(queue, second)
        assertEquals(listOf("Chapter first", "Chapter second"), chapters.map { it.chapter.title })
        assertEquals(listOf(SpokenSeek("first", 1_200), SpokenSeek("second", 1_200)), chapters.map { it.target })
        assertEquals(listOf("Chapter second"), SpokenPlayback.chapters(listOf(second), second).map { it.chapter.title })
    }

    @Test fun newerLocalProgressSurvivesReopenAndNewerRemoteProgressWins() {
        val store = ResumePoints(folder.root)
        val part = second.spokenPart!!
        store.recordSpoken(part, 18_000, 200)
        store.flushNow()
        val reopened = ResumePoints(folder.root)
        assertEquals(78_000L, reopened.spokenPositionMs(part))
        assertEquals(80_000L, reopened.spokenPositionMs(part.copy(resumeMs = 80_000, resumeUpdatedAtMs = 300)))
        reopened.recordSpoken(part, 60_000, 400)
        assertEquals(0L, reopened.spokenPositionMs(part))
    }

    @Test fun spokenMetadataSurvivesQueueSerializationAndNeverSeedsMusicAutoplay() {
        assertEquals(second.spokenPart, second.toSavedTrack().toSong().spokenPart)
        assertFalse(Autoplay.follows(second))
    }
}
