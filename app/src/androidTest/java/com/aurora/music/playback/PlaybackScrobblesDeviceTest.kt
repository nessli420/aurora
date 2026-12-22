package com.aurora.music.playback

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** What scrobblers hear of real players. The thirty seconds a play needs to count are left to ScrobbleTrackerTest. */
@UnstableApi
class PlaybackScrobblesDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = PrecisionPlaybackDeviceTest()

    @Test fun eachPlayIsAnnouncedOnceOnWhicheverPlayerItIs() {
        val announced = CopyOnWriteArrayList<String>()
        val scrobbles = PlaybackScrobbles({ announced += it.id }, { _, _ -> }, allowed = { true }, nativePlaying = { false })
        val players = List(2) { fixture.main { ExoPlayer.Builder(context).build().apply { volume = 0f } } }
        val (player, nextDeck) = players
        val audio = Uri.fromFile(fixture.tone(44_100, 3))
        fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri(audio).build()
        fun await(what: String, vararg ids: String) =
            fixture.await(what) { fixture.main { scrobbles.sample() }; announced.toList() == ids.toList() }
        try {
            fixture.main {
                scrobbles.observe(player)
                player.setMediaItems(listOf(item("one"), item("two")))
                player.prepare()
            }
            SystemClock.sleep(500)
            assertEquals("nothing while paused", emptyList<String>(), announced.toList())
            fixture.main { player.play() }
            await("the first song", "one")
            fixture.main { player.pause(); player.play() }
            await("the next song, and no second time for a pause", "one", "two")
            fixture.main { player.repeatMode = Player.REPEAT_MODE_ONE }
            await("again on repeat", "one", "two", "two")
            // a crossfade starts the next song on the other player
            fixture.main {
                player.pause()
                scrobbles.observe(nextDeck, songStarts = true)
                nextDeck.setMediaItem(item("two"))
                nextDeck.prepare()
                nextDeck.play()
            }
            await("the same song once more after a crossfade", "one", "two", "two", "two")
        } finally {
            fixture.main { scrobbles.close(); players.forEach { it.release() } }
            fixture.removeFixturesAndFinishActivity()
        }
    }
}
