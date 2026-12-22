package com.aurora.music.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class ResumePointsTest {
    private val root: File = Files.createTempDirectory("aurora-resume").toFile()

    @After fun tearDown() {
        root.deleteRecursively()
    }

    @Test fun episodesAndAudiobooksAreLongFormButSongsRadioAndMixesAreNot() {
        assertTrue(LongForm.applies("podcast:ep1", 0))
        assertTrue(LongForm.applies("plex-book", 45 * 60))
        assertFalse(LongForm.applies("song", 4 * 60))
        assertFalse(LongForm.applies("radio:fip", 0))
        assertFalse(LongForm.applies("aurora-mix:1", 90 * 60))
    }

    @Test fun shortSpokenWordChaptersGetSkipButtonsButShortSongsDoNot() {
        assertTrue(LongForm.skips("plex-chapter", 12 * 60, "Audiobook"))
        assertTrue(LongForm.skips("plex-chapter", 8 * 60, "Books & Spoken"))
        assertTrue(LongForm.skips("local-chapter", 5 * 60, "Fantasy\u0000Hörbuch"))
        assertTrue(LongForm.skips("plex-book", 45 * 60, ""))
        assertFalse(LongForm.skips("song", 4 * 60, "Pop"))
        assertFalse(LongForm.skips("song", 4 * 60, "Spoken Rock Anthems Vol 2"))
        assertFalse(LongForm.skips("radio:talk", 0, "Podcast"))
    }

    @Test fun eachKindFollowsItsOwnSetting() {
        val podcastsOnly = PlaybackPrefs(resumePodcasts = true, resumeLongTracks = false)
        assertTrue(LongForm.resumes("podcast:ep1", 0, podcastsOnly))
        assertFalse(LongForm.resumes("plex-book", 45 * 60, podcastsOnly))
        val booksOnly = PlaybackPrefs(resumePodcasts = false, resumeLongTracks = true)
        assertFalse(LongForm.resumes("podcast:ep1", 50 * 60, booksOnly))
        assertTrue(LongForm.resumes("plex-book", 45 * 60, booksOnly))
    }

    @Test fun aSlowWriteNeverLandsOnTopOfANewerPosition() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = AtomicBoolean(true)
        val points = ResumePoints(root) { file, bytes ->
            if (slow.getAndSet(false)) { writing.countDown(); release.await() }
            persistBackupFileAtomically(file, bytes)
        }
        points.record("podcast:ep1", 100, 1800)
        val first = thread { points.flushNow() }
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        points.record("podcast:ep1", 200, 1800)
        val second = thread { points.flushNow() }
        second.join(300)
        release.countDown()
        first.join()
        second.join()
        assertEquals(200, ResumePoints(root).positionSec("podcast:ep1"))
    }

    @Test fun aPointSurvivesARestartAndFinishedOrBarelyStartedOnesAreForgotten() {
        val points = ResumePoints(root)
        points.record("podcast:ep1", 754, 1800)
        points.record("podcast:ep2", 1790, 1800)
        points.record("podcast:ep3", 6, 1800)
        points.flushNow()

        val reopened = ResumePoints(root)
        assertEquals(754, reopened.positionSec("podcast:ep1"))
        assertNull(reopened.positionSec("podcast:ep2"))
        assertNull(reopened.positionSec("podcast:ep3"))

        reopened.record("podcast:ep1", 1785, 1800)
        assertNull(reopened.positionSec("podcast:ep1"))
    }

    @Test fun aSavedQueueThatIsClosedAgainWithoutPlayingDoesNotMakeItsPlaceTheNewest() {
        val points = ResumePoints(root)
        val part = com.aurora.music.model.SpokenPart("book", 60_000, 60_000, totalDurationMs = 120_000)
        assertEquals(0L, points.spokenSavedAtMs(part))
        points.recordSpoken(part, 12_640, now = 1_000)
        // the queue only knows the second
        points.recordSpoken(part, 12_000, now = 90_000)
        assertEquals(1_000L, points.spokenSavedAtMs(part))
        assertEquals(72_640L, points.spokenPositionMs(part))
        points.recordSpoken(part, 14_000, now = 95_000)
        assertEquals(95_000L, points.spokenSavedAtMs(part))
        // the last second still ends it
        points.recordSpoken(part, 59_500, now = 96_000)
        points.recordSpoken(part, 60_000, now = 97_000, finished = true)
        assertEquals(0L, points.spokenPositionMs(part))
    }
}
