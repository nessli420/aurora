package com.aurora.music.playback

import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.playback.AlarmWatch.Music.NONE
import com.aurora.music.playback.AlarmWatch.Music.PLAYING
import com.aurora.music.playback.AlarmWatch.Music.WAITING
import com.aurora.music.playback.AlarmWatch.Step.END
import com.aurora.music.playback.AlarmWatch.Step.KEEP
import com.aurora.music.playback.AlarmWatch.Step.QUIET
import com.aurora.music.playback.AlarmWatch.Step.RING
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmWatchTest {
    private val watch = AlarmWatch(0)

    /** Asks every quarter of a second until [stop], as the service does. The answers other than [KEEP] with their time. */
    private fun run(start: Long, stop: Long, music: AlarmWatch.Music) =
        (start until stop step 250).map { it to watch.check(it, music) }.filter { it.second != KEEP }

    @Test fun musicThatStartsInTimeNeedsNoAlarmSound() {
        assertEquals(emptyList<Any>(), run(0, 19_000, WAITING))
        assertEquals(emptyList<Any>(), run(19_000, 3_600_000, PLAYING))
    }

    @Test fun aSlowSearchRingsAfterTwentySecondsAndTheMusicTakesOver() {
        assertEquals(listOf(20_000L to RING), run(0, 40_000, WAITING))
        assertEquals(listOf(43_000L to QUIET), run(40_000, 60_000, PLAYING))
    }

    @Test fun nothingToPlayRingsAtOnce() {
        assertEquals(KEEP, watch.check(0, WAITING))
        assertEquals(RING, watch.check(2_000, NONE))
    }

    @Test fun musicThatBreaksAfterItsFirstSecondRings() {
        run(0, 2_000, WAITING)
        run(2_000, 3_000, PLAYING)
        assertEquals(listOf(20_000L to RING), run(3_000, 30_000, WAITING))
    }

    @Test fun aStreamThatStartsAgainAndAgainIsNotHeard() {
        var rang: Long? = null
        for (round in 0L until 20L) {
            run(round * 2_000, round * 2_000 + 1_000, PLAYING)
            run(round * 2_000 + 1_000, round * 2_000 + 2_000, WAITING).firstOrNull()?.let { rang = rang ?: it.first }
        }
        assertEquals(21_000L, rang)
    }

    @Test fun aConnectionLostHoursLaterRingsToo() {
        run(0, 7_200_000, PLAYING)
        assertEquals(listOf(7_219_750L to RING), run(7_200_000, 7_230_000, WAITING))
    }

    @Test fun aGapBetweenTwoSongsIsNoReasonToRing() {
        run(0, 60_000, PLAYING)
        assertEquals(emptyList<Any>(), run(60_000, 75_000, WAITING))
        assertEquals(emptyList<Any>(), run(75_000, 120_000, PLAYING))
    }

    @Test fun nobodyHomeEndsItAfterTenMinutes() {
        assertEquals(RING, watch.check(0, NONE))
        assertEquals(listOf(600_000L to END), run(250, 600_250, NONE))
    }

    @Test fun aCallHearsItSoftlyForOneMinute() {
        assertEquals(AlarmWatch.CALL_GAIN, watch.gain(0, inCall = true), 0f)
        assertEquals(AlarmWatch.CALL_GAIN, watch.gain(59_999, inCall = true), 0f)
        assertEquals(1f, watch.gain(60_000, inCall = true), 0f)
        assertEquals(1f, watch.gain(70_000, inCall = false), 0f)
        assertEquals(AlarmWatch.CALL_GAIN, watch.gain(80_000, inCall = true), 0f)
    }

    @Test fun answeringThePhoneEndsItButBeingOnThePhoneDoesNot() {
        assertFalse(watch.tookCall(onThePhone = true))
        assertFalse(watch.tookCall(onThePhone = true))
        assertFalse(watch.tookCall(onThePhone = false))
        assertTrue(watch.tookCall(onThePhone = true))
    }

    private fun song(id: String, part: SpokenPart? = null) = Song(id, id, "Tester", "", "", 200, streamUrl = "https://music.invalid/$id", spokenPart = part)
    private fun songs(liked: List<Song>, downloads: List<Song> = emptyList(), playable: (Song) -> Boolean = { true }, hidden: String = "") =
        runBlocking { AlarmWatch.songs(liked, { downloads }, playable) { all -> all.filter { it.id != hidden } }.map { it.id } }

    @Test fun booksAndEpisodesNeverWakeAnybody() {
        val spoken = listOf(song("chapter", SpokenPart("book")), song("podcast:feed:1"))
        assertEquals(listOf("song"), songs(emptyList(), spoken + song("song")))
        assertEquals(emptyList<String>(), songs(spoken, spoken))
    }

    @Test fun hiddenSongsStayOutOfLikesAndDownloads() {
        assertEquals(listOf("b"), songs(listOf(song("a"), song("b")), hidden = "a"))
        assertEquals(listOf("c"), songs(listOf(song("a")), listOf(song("a"), song("c")), hidden = "a"))
    }

    @Test fun likesThatCannotPlayLeaveTheDownloads() {
        assertEquals(listOf("local"), songs(listOf(song("stream"), song("local")), listOf(song("download")), { it.id == "local" }))
        assertEquals(listOf("download"), songs(listOf(song("stream")), listOf(song("download")), { false }))
    }

    @Test fun onlyASilencedAlarmVolumeIsRaised() {
        assertEquals(3, AlarmWatch.audibleStep(0, 7))
        assertEquals(6, AlarmWatch.audibleStep(0, 15))
        assertEquals(1, AlarmWatch.audibleStep(0, 1))
        assertNull(AlarmWatch.audibleStep(1, 7))
    }

    @Test fun aSoundThatDoesNotStartLeavesItToTheNext() {
        val tried = ArrayList<String>()
        val started = AlarmWatch.firstThatStarts(listOf("alarm", "ringtone", "notification")) {
            tried += it
            if (it == "alarm") error("set to none") else it
        }
        assertEquals("ringtone", started)
        assertEquals(listOf("alarm", "ringtone"), tried)
        assertNull(AlarmWatch.firstThatStarts(listOf("alarm")) { error("set to none") })
    }
}
