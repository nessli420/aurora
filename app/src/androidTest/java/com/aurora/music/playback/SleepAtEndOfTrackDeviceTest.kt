package com.aurora.music.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The sleep timer's "end of this track", with a crossfade that would start the next song before it. */
class SleepAtEndOfTrackDeviceTest {
    private val fixture = PrecisionPlaybackDeviceTest()
    private val asleep get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication).container.sleepAtEndOfTrack

    @Before fun open() = fixture.keepTargetForegroundForAudioFocus()

    @After fun close() {
        asleep.value = false
        fixture.removeFixturesAndFinishActivity()
    }

    @Test fun theNextSongWaitsForPlay() = fixture.withProcessingFixture(crossfadeSeconds = 3) { controller, _ ->
        val song = Uri.fromFile(fixture.tone(44_100, 8))
        fixture.main {
            controller.setMediaItems((0..1).map { MediaItem.Builder().setMediaId("sleep-$it").setUri(song).build() })
            controller.prepare()
            controller.play()
        }
        fixture.await("the first song plays", controller) { fixture.main { controller.isPlaying && controller.currentPosition > 500 } }
        asleep.value = true
        fixture.await("the music ends", controller) { fixture.main { !controller.playWhenReady } }
        fixture.main {
            assertEquals(0, controller.currentMediaItemIndex)
            assertTrue("at the end of the song", controller.currentPosition > 7_500)
        }
        assertFalse("only this once", asleep.value)
        fixture.main { controller.play() }
        fixture.await("play goes on with the next song", controller) { fixture.main { controller.currentMediaItemIndex == 1 && controller.isPlaying } }
    }
}
