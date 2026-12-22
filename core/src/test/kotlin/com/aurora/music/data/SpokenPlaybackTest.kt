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

    @Test fun onlyAPageThatIsOneWholeBookCanBeMarkedFinishedFromItsHeader() {
        assertEquals("first", SpokenPlayback.book(listOf(first, second))?.id)
        assertNull("two books", SpokenPlayback.book(listOf(first, second, other)))
        assertNull("a show has many episodes", SpokenPlayback.book(listOf(first.copy(spokenPart = first.spokenPart!!.copy(isPodcast = true)))))
        assertNull("music", SpokenPlayback.book(listOf(first.copy(spokenPart = null))))
        assertNull(SpokenPlayback.book(emptyList()))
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

    @Test fun movingOnGoesBackToWhereABookWasLeftAndAPickedLaterFileStays() {
        val store = ResumePoints(folder.root)
        val prefs = PlaybackPrefs()
        val queue = listOf(other, first, second).map { it.spokenPart }
        fun enter(index: Int, left: Int?, parts: List<SpokenPart?> = queue, with: PlaybackPrefs = prefs) =
            SpokenPlayback.entering(parts.size, index, left?.let(parts::get), store, with) { parts[it] }
        assertEquals("a book goes on in the file it was left in", SpokenPlayback.QueueStart(2, 12_500), enter(1, left = 0))
        assertNull("the next file of the same book starts at its beginning", enter(2, left = 1))
        assertEquals(SpokenPlayback.QueueStart(2, 12_500), enter(2, left = 0))
        val earlier = queue.map { it?.copy(resumeMs = 20_000) }
        assertNull("a later file was picked, so it isn't left for an earlier one", enter(2, left = 0, parts = earlier))
        assertNull("nothing heard yet", enter(1, left = 0, parts = queue.map { it?.copy(resumeMs = null) }))
        assertNull("the place is in a file that isn't queued", enter(1, left = 0, parts = queue.dropLast(1)))
        assertNull(enter(1, left = 0, with = prefs.copy(resumeLongTracks = false)))
        assertNull("music", enter(0, left = null, parts = listOf(null)))
        store.recordSpoken(first.spokenPart!!, 30_000, now = 200)
        assertEquals("a newer place on this device wins", SpokenPlayback.QueueStart(1, 30_000), enter(1, left = 0))
    }

    @Test fun onlyANewerPlaceSomewhereElseIsWorthAJump() {
        val part = second.spokenPart!!
        fun jump(resumeMs: Long?, updatedAt: Long, positionMs: Long = 12_500, leftAt: Long = 1_000) =
            SpokenPlayback.heardElsewhere(part.copy(resumeMs = resumeMs, resumeUpdatedAtMs = updatedAt), positionMs, leftAt)
        assertEquals(110_000L, jump(110_000, updatedAt = 2_000))
        assertEquals("the chapter was played again there", 20_000L, jump(20_000, updatedAt = 2_000))
        assertNull("this device played it last", jump(110_000, updatedAt = 900))
        assertNull("the last this device told, a few seconds behind", jump(60_000, updatedAt = 2_000))
        assertNull("finished there", jump(0, updatedAt = 2_000))
        assertNull(jump(null, updatedAt = 0, leftAt = 0))
    }

    @Test fun onlySpeechIsKeptOutOfCrossfades() {
        assertTrue(SpokenPlayback.alone("anything", spoken = true))
        assertTrue(SpokenPlayback.alone("podcast:feed:1", spoken = false))
        assertTrue(SpokenPlayback.alone("radio:aurora-dj:1", spoken = false))
        assertFalse(SpokenPlayback.alone("local:1", spoken = false))
    }

    @Test fun heardPartCountsTheNewestPlaceAndAFinishedItemStartsOver() {
        val store = ResumePoints(folder.root)
        val part = first.spokenPart!!
        assertEquals(72_500 / 120_000.0, SpokenPlayback.heard(part, store), 0.0001)
        assertEquals(0.0, SpokenPlayback.heard(part.copy(resumeMs = null), null), 0.0)
        assertEquals(1.0, SpokenPlayback.heard(part.copy(resumeMs = 0, finished = true), null), 0.0)
        assertEquals(0.0, SpokenPlayback.heard(part.copy(totalDurationMs = 0), null), 0.0)
        store.recordSpoken(part, 30_000, now = 200)
        assertEquals("played again after it was finished", 0.25, SpokenPlayback.heard(part.copy(resumeMs = 0, finished = true), store), 0.0001)
        assertEquals(1.0, SpokenPlayback.heard(part.copy(resumeMs = 500_000, resumeUpdatedAtMs = 300), store), 0.0)
    }

    @Test fun spokenMetadataSurvivesQueueSerializationAndNeverSeedsMusicAutoplay() {
        assertEquals(second.spokenPart, second.toSavedTrack().toSong().spokenPart)
        assertFalse(Autoplay.follows(second))
    }
}
