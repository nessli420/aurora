package com.aurora.music.playback

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.data.ResumePoints
import com.aurora.music.model.SpokenPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** A book in two files, left five seconds into the first here and at 1:12 on another device since. Its server is faked. */
@UnstableApi
class ResumeTrackerDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = PrecisionPlaybackDeviceTest()
    private val asked = CopyOnWriteArrayList<String>()
    private val answer = CompletableDeferred<SpokenPart?>()
    private val files = listOf(SpokenPart(BOOK, 0, 60_000, totalDurationMs = 120_000), SpokenPart(BOOK, 60_000, 60_000, totalDurationMs = 120_000))

    private fun serverAnswers() = answer.complete(files[0].copy(resumeMs = 72_500, resumeUpdatedAtMs = Long.MAX_VALUE))

    @Test fun aSavedBookGoesOnWhereAnotherDeviceLeftIt() = withPlayer { player, points, items ->
        fixture.main { player.setMediaItems(items(newRestoredToken()), 0, 5_000); player.prepare(); player.play() }
        fixture.await("plays from here while the server is asked") { fixture.main { asked.size == 1 && player.isPlaying && player.currentPosition > 6_500 } }
        assertEquals("a place from back then isn't the newest", 0L, points.spokenSavedAtMs(files[0]))
        serverAnswers()
        fixture.await("goes on in the second file") { fixture.main { player.currentMediaItemIndex == 1 && player.isPlaying && player.currentPosition > 12_500 } }
        assertTrue("saved as the newest", points.spokenPositionMs(files[0])!! >= 72_500)
    }

    @Test fun theFileItWasLeftInMayReachTheQueueLater() = withPlayer { player, _, items ->
        val queue = items(newRestoredToken())
        fixture.main { player.setMediaItems(queue.take(1), 0, 5_000); player.prepare() }
        fixture.await("the server is asked") { asked.size == 1 }
        serverAnswers()
        SystemClock.sleep(1_000)
        fixture.main { assertEquals(0, player.currentMediaItemIndex); player.addMediaItem(queue[1]) }
        fixture.await("paused at the new place") { fixture.main { player.currentMediaItemIndex == 1 && player.currentPosition == 12_500L && !player.playWhenReady } }
    }

    @Test fun aPlacePickedMeanwhileCounts() = withPlayer { player, _, items ->
        fixture.main { player.setMediaItems(items(newRestoredToken()), 0, 5_000); player.prepare() }
        fixture.await("the server is asked") { asked.size == 1 }
        fixture.main { player.seekTo(30_000) }
        serverAnswers()
        SystemClock.sleep(1_000)
        fixture.main { assertEquals(0, player.currentMediaItemIndex); assertEquals(30_000L, player.currentPosition) }
    }

    @Test fun leavingItBeforeTheAnswerDoesNotMakeTheOldPlaceTheNewest() = withPlayer { player, points, items ->
        val queue = items(newRestoredToken())
        val song = queue[0].buildUpon().setMediaId("song").setMediaMetadata(MediaMetadata.EMPTY).build()
        fixture.main { player.setMediaItems(queue + song, 0, 5_000); player.prepare(); player.play() }
        fixture.await("plays from here while the server is asked") { fixture.main { asked.size == 1 && player.currentPosition > 6_500 } }
        fixture.main { player.seekTo(2, 0) }
        assertEquals(0L, points.spokenSavedAtMs(files[0]))
    }

    @Test fun aQueueThatWasJustPickedAsksNothing() = withPlayer { player, _, items ->
        fixture.main { player.setMediaItems(items("picked"), 0, 0); player.prepare(); player.play() }
        fixture.await("plays") { fixture.main { player.isPlaying } }
        assertTrue(asked.isEmpty())
    }

    @Test fun aPlayerThatPlaysAlreadyHasItsPlaceSavedWhileItGoesOn() = withPlayer { player, points, items ->
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            fixture.main { player.setMediaItems(items("picked"), 0, 0); player.prepare(); player.play() }
            fixture.await("plays") { fixture.main { player.isPlaying } }
            val tracker = fixture.main { ResumeTracker(points, scope, flowOf(PlaybackPrefs())) }
            // what a crossfade does: the tracker gets a player in the middle of a song
            fixture.main { tracker.observe(player); player.seekTo(1_000) }
            val before = points.spokenPositionMs(files[0]) ?: 0L
            SystemClock.sleep(17_000)
            assertTrue("saved without a pause", points.spokenPositionMs(files[0])!! >= before + 10_000)
        } finally { scope.cancel() }
    }

    private fun withPlayer(check: (ExoPlayer, ResumePoints, items: (token: String) -> List<MediaItem>) -> Unit) {
        val folder = File(context.cacheDir, "resume-${System.nanoTime()}").apply { mkdirs() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val points = ResumePoints(folder)
        val player = fixture.main { ExoPlayer.Builder(context).build().apply { volume = 0f } }
        try {
            fixture.main { ResumeTracker(points, scope, flowOf(PlaybackPrefs()), serverPlace = { id, _ -> asked += id; answer.await() }).observe(player) }
            val audio = Uri.fromFile(fixture.tone(8_000, 60))
            check(player, points) { token ->
                files.mapIndexed { index, part ->
                    MediaItem.Builder().setMediaId("file$index").setUri(audio).setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply {
                        putSpokenPart(part)
                        putString(PlaybackService.QUEUE_TOKEN, token)
                    }).build()).build()
                }
            }
        } finally {
            scope.cancel()
            fixture.main { player.release() }
            fixture.removeFixturesAndFinishActivity()
            folder.deleteRecursively()
        }
    }

    private companion object {
        const val BOOK = "book"
    }
}
