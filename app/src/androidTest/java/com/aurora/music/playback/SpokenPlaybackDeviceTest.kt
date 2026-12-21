package com.aurora.music.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.model.SpokenPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

@UnstableApi
class SpokenPlaybackDeviceTest {
    private val container = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication).container

    @Test fun whatWasHalfHeardKeepsItsPlaceWhenTheQueueReachesItWithCrossfadeOn() {
        val fixture = PrecisionPlaybackDeviceTest()
        try {
            fixture.keepTargetForegroundForAudioFocus()
            fixture.withProcessingFixture(crossfadeSeconds = 3) { player, _ ->
                val file = fixture.tone(44_100, 30)
                val episode = SpokenPart("episode-${UUID.randomUUID()}", 0, 30_000, resumeMs = 22_000, isPodcast = true, totalDurationMs = 30_000)
                val longTrack = "long-${UUID.randomUUID()}"
                container.resumePoints.record(longTrack, 20, LONG_SEC)
                val queue = listOf(
                    item("song", file),
                    item(episode.itemId, file) { putSpokenPart(episode) },
                    item("between", file),
                    item(longTrack, file) { putString("aurora.songId", longTrack); putInt("aurora.durationSec", LONG_SEC) },
                )
                val left = LongArray(queue.size)
                // where each one starts, and how far the one before it got
                fun reach(index: Int): Long {
                    var start = -1L
                    fixture.await("item $index plays", player) {
                        fixture.main {
                            val at = player.currentMediaItemIndex
                            if (at < index) left[at] = player.currentPosition
                            (at == index && player.isPlaying && player.currentPosition > 100).also { if (it) start = player.currentPosition }
                        }
                    }
                    return start
                }
                fixture.main {
                    player.setMediaItems(queue)
                    player.prepare()
                    player.play()
                }
                reach(0)
                fixture.main { player.seekTo(0, 25_000) }
                assertTrue("the episode goes on from its place", reach(1) in 21_900..25_000)
                assertTrue("the song before it isn't cut short: ${left[0]}", left[0] > 29_000)
                fixture.main { player.seekTo(1, 28_000) }
                assertTrue("music after speech starts at its beginning", reach(2) < 3_000)
                assertTrue("the episode plays to its end: ${left[1]}", left[1] > 29_000)
                assertEquals("and starts over next time", 0L, container.resumePoints.spokenPositionMs(episode))
                fixture.main { player.seekTo(2, 25_000) }
                assertTrue("so does a long track", reach(3) in 19_900..23_000)
            }
        } finally { fixture.removeFixturesAndFinishActivity() }
    }

    private fun item(id: String, file: File, extras: Bundle.() -> Unit = {}) = MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(file))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(Bundle().apply(extras)).build()).build()

    private companion object {
        const val LONG_SEC = 1_500
    }
}
