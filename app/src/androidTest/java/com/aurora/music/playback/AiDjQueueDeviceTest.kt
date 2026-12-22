package com.aurora.music.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The DJ takes its time to think of a set, and the one before may run out in the meantime. */
class AiDjQueueDeviceTest {
    private val fixture = PrecisionPlaybackDeviceTest()
    private val queue get() =
        checkNotNull((InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication).container.aiDjQueue)

    @Before fun setUp() = fixture.keepTargetForegroundForAudioFocus()
    @After fun tearDown() = fixture.removeFixturesAndFinishActivity()

    @Test fun everySetStartsWithItsFirstItem() = fixture.withProcessingFixture(crossfadeSeconds = 0) { player, _ ->
        val address = fixture.tone(44_100, 2).toURI().toString()
        fun set(vararg ids: String) = ids.map { Song(it, it, "Artist", "Album", "", 2, streamUrl = address) }
        fun plays(id: String) = fixture.await("$id plays", player) { fixture.main { player.isPlaying && player.currentMediaItem?.mediaId == id } }
        fun runsOut() = fixture.await("the set runs out", player) { fixture.main { player.playbackState == Player.STATE_ENDED } }
        fixture.main {
            player.setMediaItem(MediaItem.Builder().setMediaId("before").setUri(address).build())
            player.prepare()
            player.play()
        }
        plays("before")
        runsOut()
        fixture.main { queue.append(set("line 1", "a")) }
        plays("line 1")
        plays("a")
        runsOut()
        fixture.main { queue.playInstead(set("line 2", "b", "c")) }
        plays("line 2")
        plays("b")
        fixture.main { queue.playInstead(set("line 3", "d")) }
        plays("line 3")
        fixture.main { assertEquals(listOf("d"), queue.upcoming.map { it.id }) }
    }
}
