package com.aurora.music.playback.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverSongTest {
    private var now = 0L

    private fun cast(durationMs: Long = 180_000) = CastSong("ours", 0, durationMs) { now }
    private fun CastSong.active(state: Int, positionMs: Long) = update("ours", state, 0, positionMs)
    private fun CastSong.idle(reason: Int) = update("ours", CastSong.STATE_IDLE, reason, 0)

    @Test fun aChromecastSongThatFinishedStaysFinishedWhenTheNextStatusForgetsIt() {
        val song = cast()
        song.active(CastSong.STATE_BUFFERING, 0)
        song.active(CastSong.STATE_PLAYING, 60_000)
        assertNull(song.end)
        song.idle(CastSong.IDLE_FINISHED)
        assertEquals(SongEnd.FINISHED, song.end)
        song.update(null, CastSong.STATE_IDLE, 0, 0)
        assertEquals(SongEnd.FINISHED, song.end)
        assertEquals("for loading it again after a problem", 60_000L, song.positionMs)
    }

    @Test fun aChromecastSongThatCannotBePlayedIsNotTakenForItsEnd() {
        val broken = cast().apply { active(CastSong.STATE_PLAYING, 12_000); idle(CastSong.IDLE_ERROR) }
        assertEquals(SongEnd.FAILED, broken.end)
        assertEquals(12_000L, broken.positionMs)
        for (reason in listOf(CastSong.IDLE_CANCELED, CastSong.IDLE_INTERRUPTED)) {
            assertEquals(SongEnd.TAKEN, cast().apply { active(CastSong.STATE_PLAYING, 12_000); idle(reason) }.end)
        }
        assertNull("nothing is known yet", cast().apply { idle(0) }.end)
    }

    @Test fun somebodyElsesSongOnTheChromecastIsNotOurs() {
        val song = cast().apply { active(CastSong.STATE_PLAYING, 170_000) }
        song.update("theirs", CastSong.STATE_PLAYING, 0, 5_000)
        assertEquals(SongEnd.TAKEN, song.end)
        assertEquals(170_000L, song.positionMs)
    }

    @Test fun aSongThatVanishedFromTheChromecastFinishedOnlyIfItWasDueTo() {
        val due = cast().apply { active(CastSong.STATE_PLAYING, 170_000) }
        now += 8_000
        due.update(null, CastSong.STATE_IDLE, 0, 0)
        assertEquals(SongEnd.FINISHED, due.end)
        val early = cast().apply { active(CastSong.STATE_PLAYING, 60_000) }
        now += 8_000
        early.update(null, CastSong.STATE_IDLE, 0, 0)
        assertEquals(SongEnd.TAKEN, early.end)
    }

    @Test fun aChromecastSongIsHeardOnceItPlayedForAWhile() {
        val brief = cast()
        brief.active(CastSong.STATE_BUFFERING, 0)
        now += 5_000
        brief.active(CastSong.STATE_PLAYING, 0)
        now += 800
        brief.active(CastSong.STATE_PLAYING, 800)
        brief.idle(CastSong.IDLE_ERROR)
        now += 60_000
        assertFalse("it gave up at once, however late that is asked", brief.heard)
        val long = cast()
        repeat(5) { long.active(CastSong.STATE_PLAYING, it * 750L); now += 750 }
        assertTrue(long.heard)
    }

    private fun dlna(startMs: Long = 0, durationMs: Long = 180_000) = DlnaSong(startMs, durationMs) { now }
    private fun DlnaSong.says(state: String, positionMs: Long = 0) = update(DlnaStatus(state, positionMs, 0, null))

    @Test fun aSlowSpeakersLastAnswerBeforeTheEndStillCountsAsTheEnd() {
        val song = dlna().apply { played() }
        song.says("PLAYING", 176_000)
        now += 2_500
        song.says("STOPPED")
        assertEquals(SongEnd.FINISHED, song.end)
    }

    @Test fun theStopButtonOnTheSpeakerKeepsThePlace() {
        val song = dlna().apply { played() }
        song.says("PLAYING", 60_000)
        now += 800
        song.says("STOPPED")
        assertEquals(SongEnd.TAKEN, song.end)
        assertEquals(60_000L, song.positionMs)
        now += 200_000
        song.says("STOPPED")
        assertEquals("waiting doesn't turn it into the end", SongEnd.TAKEN, song.end)
        song.says("PLAYING", 1_000)
        assertNull("started again over there", song.end)
    }

    @Test fun aPauseNearTheEndIsNotTheEnd() {
        val song = dlna().apply { played() }
        song.says("PLAYING", 100_000)
        song.says("PAUSED_PLAYBACK", 101_000)
        now += 600_000
        song.says("STOPPED")
        assertEquals(SongEnd.TAKEN, song.end)
        assertEquals(101_000L, song.positionMs)
    }

    @Test fun aSpeakerThatNeverSaysWhereItIsStillReachesTheEnd() {
        val song = dlna().apply { played() }
        repeat(200) { song.says("PLAYING"); now += 900 }
        assertEquals(179_100L, song.positionMs)
        song.says("NO_MEDIA_PRESENT")
        assertEquals(SongEnd.FINISHED, song.end)
    }

    @Test fun stoppedBeforeTheFirstNoteIsNeitherAPauseNorTheEnd() {
        val song = dlna(startMs = 178_000)
        song.says("STOPPED")
        assertNull("only loaded, never told to play", song.end)
        assertFalse(song.starting)
        val slow = dlna().apply { played() }
        now += 4_000
        slow.says("STOPPED")
        assertNull(slow.end)
        assertTrue(slow.starting)
        slow.says("TRANSITIONING")
        slow.says("PLAYING", 1_000)
        assertFalse(slow.starting)
        val mute = dlna().apply { played() }
        now += 11_000
        mute.says("STOPPED")
        assertEquals("told to play, and nothing came of it", SongEnd.FAILED, mute.end)
    }

    @Test fun aSpeakerThatGivesUpOnAFormatIsNotTakenForItsStopButton() {
        val broken = dlna().apply { played() }
        now += 1_000
        broken.update(DlnaStatus("STOPPED", 0, 0, null, broken = true))
        assertNull("the error may be an old one", broken.end)
        now += 2_500
        broken.update(DlnaStatus("STOPPED", 0, 0, null, broken = true))
        assertEquals(SongEnd.FAILED, broken.end)
        val brief = dlna().apply { played() }
        brief.says("PLAYING")
        assertFalse(brief.heard)
        now += 800
        brief.says("STOPPED")
        assertEquals("it said it plays, and never got anywhere", SongEnd.FAILED, brief.end)
        val button = dlna().apply { played() }
        button.says("PLAYING")
        button.says("PLAYING", 700)
        assertTrue(button.heard)
        button.says("STOPPED")
        assertEquals(SongEnd.TAKEN, button.end)
    }

    @Test fun aSpeakerThatWaitsForPlayInPauseHasNotPlayedYet() {
        val song = dlna()
        song.says("PAUSED_PLAYBACK")
        song.played()
        now += 2_000
        song.says("STOPPED")
        assertNull(song.end)
        assertTrue(song.starting)
    }

    @Test fun aSpeakerThatIsSlowToGoOnAfterAPauseHasNotBeenStopped() {
        for (meanwhile in listOf("STOPPED", "PAUSED_PLAYBACK", "TRANSITIONING")) {
            val song = dlna().apply { played() }
            song.says("PLAYING", 40_000)
            song.paused()
            song.says("PAUSED_PLAYBACK", 41_000)
            assertFalse(song.starting)
            song.played()
            now += 2_000
            song.says(meanwhile, 41_000)
            assertNull(meanwhile, song.end)
            assertTrue(meanwhile, song.starting)
            song.says("PLAYING", 41_500)
            assertFalse(song.starting)
            now += 1_000
            song.says("STOPPED")
            assertEquals("now it was the button", SongEnd.TAKEN, song.end)
        }
    }

    @Test fun aSpeakerThatStaysPausedIsPaused() {
        val song = dlna().apply { played() }
        now += 11_000
        song.says("PAUSED_PLAYBACK", 1_000)
        assertFalse(song.starting)
        val early = dlna().apply { played(); paused() }
        early.says("PAUSED_PLAYBACK")
        assertFalse("paused from here before the first note", early.starting)
        assertNull(early.end)
    }

    @Test fun aSongStartedOnTheSpeakerItselfEndsToo() {
        val song = dlna()
        song.says("PLAYING", 100_000)
        now += 80_000
        song.says("STOPPED")
        assertEquals(SongEnd.FINISHED, song.end)
    }

    @Test fun aJingleCanBeOverBetweenTwoAnswers() {
        val song = dlna(durationMs = 1_200).apply { played() }
        now += 700
        song.says("STOPPED")
        assertNull(song.end)
        now += 800
        song.says("STOPPED")
        assertEquals(SongEnd.FINISHED, song.end)
    }

    @Test fun aSongWoundBackBeforeItStartsIsNotOverWhileTheSpeakerGetsGoing() {
        val song = dlna(startMs = 178_000)
        song.seekTo(0)
        assertNull("it starts there anyway", song.seek)
        song.played()
        now += 3_000
        song.says("STOPPED")
        assertNull(song.end)
    }

    @Test fun theSpeakersOwnLengthOnlyCountsWhereOursMayBeWrong() {
        fun ended(exact: Boolean, ours: Long, theirs: Long, at: Long): SongEnd? {
            val song = DlnaSong(0, ours, exact) { now }.apply { played() }
            song.update(DlnaStatus("PLAYING", at, theirs, null))
            now += 500
            song.says("STOPPED")
            return song.end
        }
        assertEquals(SongEnd.FINISHED, ended(exact = false, ours = 300_000, theirs = 200_000, at = 199_000))
        assertEquals("a file made here is as long as it says", SongEnd.TAKEN, ended(exact = true, ours = 300_000, theirs = 200_000, at = 199_000))
        assertEquals(SongEnd.TAKEN, ended(exact = false, ours = 300_000, theirs = 200_000, at = 100_000))
        assertEquals("nonsense", SongEnd.TAKEN, ended(exact = false, ours = 300_000, theirs = 1_000, at = 100_000))
        assertEquals("nobody else knows it", SongEnd.FINISHED, ended(exact = false, ours = 0, theirs = 200_000, at = 199_000))
    }

    @Test fun aSeekMovesTheExpectedEnd() {
        val song = dlna().apply { played() }
        song.says("PLAYING", 10_000)
        song.seekTo(178_000)
        song.sought(accepted = true)
        now += 500
        song.says("STOPPED")
        assertEquals(SongEnd.FINISHED, song.end)
    }

    @Test fun aSeekThatIsRefusedWhileTheSpeakerStartsIsStillDue() {
        val song = dlna(startMs = 30_000).apply { played() }
        song.sought(accepted = false)
        song.says("PLAYING", 400)
        assertEquals(30_000L, song.seek)
        assertEquals("the place asked for, not the one it passes on the way", 30_000L, song.positionMs)
        song.sought(accepted = true)
        assertNull(song.seek)
        song.says("PLAYING", 31_000)
        assertEquals(31_000L, song.positionMs)
        song.seekTo(0)
        assertEquals("back to the start needs a request once it plays", 0L, song.seek)
    }

    @Test fun aSpeakerThatCannotSeekShowsWhereItReallyIs() {
        val song = dlna().apply { played() }
        song.says("PLAYING", 20_000)
        song.seekTo(90_000)
        repeat(2) { song.sought(accepted = false) }
        assertEquals(90_000L, song.positionMs)
        song.sought(accepted = false)
        assertNull(song.seek)
        assertEquals(20_000L, song.positionMs)
        song.seekTo(60_000)
        song.sought(accepted = false)
        assertEquals("the next one gets all its tries again", 60_000L, song.seek)
    }
}
