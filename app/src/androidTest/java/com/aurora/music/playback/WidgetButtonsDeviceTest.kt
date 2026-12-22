package com.aurora.music.playback

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.data.AppContainer
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID

/** The widget and the quick settings tile with Aurora closed: the player is empty and only the service looks after the queue. */
@UnstableApi
class WidgetButtonsDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = context.applicationContext as AuroraApplication
    private val container get() = app.container
    private val fixture = PrecisionPlaybackDeviceTest()

    @Test fun playGoesOnInTheSavedQueueAndItsPlaceIsKept() = withSavedQueue(repeat = 1) { player, account ->
        press(PlaybackService.ACTION_PLAY_PAUSE)
        fixture.await("the saved queue plays on", player) { fixture.main {
            player.isPlaying && player.currentMediaItemIndex == 1 && player.currentPosition >= 5_000 && player.repeatMode == Player.REPEAT_MODE_ALL
        } }
        press(PlaybackService.ACTION_NEXT)
        fixture.await("next moves on", player) { fixture.main { player.isPlaying && player.currentMediaItemIndex == 0 } }
        press(PlaybackService.ACTION_PLAY_PAUSE)
        fixture.await("the place is saved without the app", player) {
            !fixture.main { player.playWhenReady } &&
                container.queueStore.get(account)?.let { it.currentIndex == 0 && it.tracks?.size == 2 && it.repeat == 1 } == true
        }
    }

    @Test fun nextMovesTheSavedQueueOnPausedAndTheAppLivesOn() = withSavedQueue(repeat = 1) { player, _ ->
        press(PlaybackService.ACTION_NEXT)
        fixture.await("the saved queue is back, one song further", player) { fixture.main { player.mediaItemCount == 2 && player.currentMediaItemIndex == 0 } }
        // android ends an app whose service was started in the foreground and hasn't got there ten seconds later
        SystemClock.sleep(12_000)
        assertFalse(fixture.main { player.playWhenReady })
        assertFalse(context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == BUTTON_NOTIFICATION })
    }

    @Test fun nextFollowsASavedQueueThatWasShuffled() = withSavedQueue(repeat = 0, songs = 8, shuffle = true) { player, _ ->
        press(PlaybackService.ACTION_NEXT)
        fixture.await("the song after the one it was left in", player) { fixture.main {
            player.mediaItemCount == 8 && player.shuffleModeEnabled && player.currentMediaItemIndex == 2
        } }
    }

    @Test fun autoplayGoesOnAfterTheLastSong() = withSavedQueue(repeat = 0) { player, account ->
        val field = AppContainer::class.java.getDeclaredField("backend").apply { isAccessible = true }
        val original = requireNotNull(container.backend)
        field.set(container, Station(original, song("more").toSong()))
        try {
            press(PlaybackService.ACTION_PLAY_PAUSE)
            fixture.await("more follows the last song", player) { fixture.main { player.isPlaying && player.mediaItemCount == 3 } }
            fixture.await("the saved queue knows it from the listener's own", player) {
                container.queueStore.get(account)?.let { it.tracks?.size == 3 && it.autoplay == listOf("widget-more") } == true
            }
            assertEquals("widget-more", fixture.main { player.getMediaItemAt(2).mediaId })
        } finally { field.set(container, original) }
    }

    private class Station(delegate: MediaBackend, private val pick: Song) : MediaBackend by delegate {
        override suspend fun radio(seedId: String): List<Song> = listOf(pick)
    }

    private fun press(action: String) = fixture.main {
        ContextCompat.startForegroundService(context, PlaybackActions.intent(context, action))
    }

    private fun song(name: String) = SavedTrack(id = "widget-$name", title = name, artist = "Aurora $name", durationSec = 20,
        streamUrl = Uri.fromFile(fixture.tone(44_100, 20)).toString(), suffix = "wav")

    // left five seconds into the second song
    private fun withSavedQueue(repeat: Int, songs: Int = 2, shuffle: Boolean = false, check: (MediaController, String) -> Unit) {
        val settings = container.settingsStore
        val previous = runBlocking { settings.exportPrefs() }
        val oldSession = runBlocking { settings.session.first() }
        val session = Session("widget-${UUID.randomUUID()}", "Fixture", "", "local", ServerType.LOCAL)
        try {
            runBlocking {
                settings.setUnifiedLibrary(false)
                settings.setPrivateSession(true)
                container.applySession(session)
            }
            fixture.withProcessingFixture(0) { player, _ ->
                runBlocking { settings.setAutoplayRadio(true) }
                // what is left of the app when it is swiped away
                fixture.main { app.viewModelStore.clear() }
                val account = container.currentAccountKey()
                container.queueStore.save(account, SavedQueue(List(songs) { song("song$it") }, currentIndex = 1, positionSec = 5, shuffle = shuffle, repeat = repeat))
                check(player, account)
            }
        } finally {
            fixture.removeFixturesAndFinishActivity()
            runBlocking {
                if (oldSession == null) container.signOut() else container.applySession(oldSession)
                settings.removeSavedSession(session)
                settings.restoreBackupPrefs(previous).getOrThrow()
            }
        }
    }

    private companion object {
        const val BUTTON_NOTIFICATION = 0xA1C
    }
}
