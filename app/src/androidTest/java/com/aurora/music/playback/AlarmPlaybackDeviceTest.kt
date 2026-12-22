package com.aurora.music.playback

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.data.AppContainer
import com.aurora.music.data.LocalBackend
import com.aurora.music.data.LocalStore
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Song
import com.aurora.music.viewmodel.PlayerViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/** Exercises the real service actions with a local PCM fixture; the library stays untouched and the saved queue is put back. */
class AlarmPlaybackDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun <T> main(block: () -> T): T {
        val task = FutureTask(Callable(block))
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private val container get() = (context.applicationContext as AuroraApplication).container
    private val audio get() = context.getSystemService(AudioManager::class.java)

    private fun sounds(contentType: Int) = audio.activePlaybackConfigurations.any {
        it.audioAttributes.usage == AudioAttributes.USAGE_ALARM && it.audioAttributes.contentType == contentType
    }
    // the phone's own sound; the alarm's music is an alarm to Android as well
    private fun ringing() = sounds(AudioAttributes.CONTENT_TYPE_SONIFICATION)

    @Suppress("DEPRECATION")
    private fun inForeground() = context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
        .any { it.service.className == PlaybackService::class.java.name && it.foreground }

    private fun queue(controller: MediaController) = main { List(controller.mediaItemCount) { controller.getMediaItemAt(it).mediaId } }

    private fun await(label: String, check: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 8_000
        while (SystemClock.elapsedRealtime() < until) {
            if (check()) return
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out: $label")
    }

    private fun send(action: String) = main {
        context.startService(PlaybackActions.intent(context, action))
    }

    private fun pressKey(keyCode: Int) = main {
        context.startService(Intent(Intent.ACTION_MEDIA_BUTTON, null, context, PlaybackService::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode)))
    }

    private fun pressHeadsetButton() = pressKey(KeyEvent.KEYCODE_HEADSETHOOK)

    private fun startAlarm(fixture: FixtureBackend, controller: MediaController) {
        send(PlaybackService.ACTION_ALARM)
        await("alarm fixture plays") { main { controller.currentMediaItem?.mediaId == fixture.song.id && controller.isPlaying } }
    }

    // autoplay may have added others after it
    private fun ownSongIsBack(controller: MediaController) =
        !AlarmState.on.value && main { controller.currentMediaItem?.mediaId == OWN && !controller.holdsAlarm() }

    private fun startPhonesSound() {
        assumeFalse("The library here has downloads to play", container.repository.downloadedSongs().isNotEmpty())
        assertFalse(ringing())
        send(PlaybackService.ACTION_ALARM)
        await("the alarm sound") { ringing() }
    }

    @Test fun alarmActionStartsLocalMusicAndDismissKeepsItStopped() = withFixture { fixture, controller ->
        startAlarm(fixture, controller)
        main {
            assertEquals(1, controller.mediaItemCount)
            // The wake fade should still be in its first seconds, not immediately full volume.
            assertTrue(controller.volume < 0.5f)
        }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("alarm dismissed") { main { !controller.playWhenReady && !controller.holdsAlarm() } }
        assertStoppedFor(controller, 800)
        assertFalse(inForeground())
        assertFalse(context.getSystemService(NotificationManager::class.java).activeNotifications.any {
            it.notification.channelId == "aurora_alarm"
        })
    }

    @Test fun anotherAppCanNeitherDismissNorSetOffTheAlarm() = withFixture { fixture, controller ->
        // the names of the actions are known to everybody, the key is not
        fun stranger(action: String) = main { context.startForegroundService(Intent(context, PlaybackService::class.java).setAction(action)) }
        send(PlaybackService.ACTION_ALARM)
        await("alarm fixture plays") { main { controller.currentMediaItem?.mediaId == fixture.song.id && controller.isPlaying } }
        stranger(PlaybackService.ACTION_ALARM_DISMISS)
        SystemClock.sleep(800)
        main { assertTrue(controller.isPlaying); assertEquals(1, controller.mediaItemCount) }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("alarm dismissed") { main { !controller.playWhenReady && controller.mediaItemCount == 0 } }
        stranger(PlaybackService.ACTION_ALARM)
        // as long as android waits before it ends an app that was started in the foreground and shows nothing
        assertStoppedFor(controller, 31_000)
    }

    @Test fun theAlarmGivesBackTheQueueAndTheRepeatModeItFound() = withFixture { fixture, controller ->
        main {
            controller.setMediaItem(own(fixture), 3_000)
            controller.repeatMode = Player.REPEAT_MODE_OFF
            controller.prepare()
        }
        await("the listener's queue is ready") { main { controller.playbackState == Player.STATE_READY } }
        startAlarm(fixture, controller)
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("the listener's own queue is back where it was") {
            main { controller.currentMediaItem?.mediaId == OWN && controller.repeatMode == Player.REPEAT_MODE_OFF &&
                controller.currentPosition in 2_900..3_100 }
        }
        SystemClock.sleep(600)
        main { assertFalse(controller.playWhenReady) }
    }

    @Test fun aSongPickedWhileTheAlarmRingsPlaysOnceAndSurvivesTheDismissal() = withFixture { fixture, controller ->
        main { controller.repeatMode = Player.REPEAT_MODE_OFF }
        startAlarm(fixture, controller)
        main { controller.setMediaItem(own(fixture)); controller.prepare(); controller.play() }
        await("the picked song plays without repeating, as loud as ever") {
            main { controller.currentMediaItem?.mediaId == OWN && controller.isPlaying && controller.repeatMode == Player.REPEAT_MODE_OFF &&
                controller.volume > 0.9f && controller.audioAttributes.usage == C.USAGE_MEDIA }
        }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        SystemClock.sleep(600)
        main { assertEquals(OWN, controller.currentMediaItem?.mediaId); assertTrue(controller.isPlaying) }
    }

    @Test fun withoutAnyMusicThePhonesAlarmSoundPlaysUntilItIsDismissed() = withFixture(empty = true) { _, _ ->
        startPhonesSound()
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("silence") { !ringing() }
    }

    @Test fun theAlarmsMusicNeedsNoMediaVolume() = withFixture { fixture, controller ->
        val media = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            startAlarm(fixture, controller)
            await("the music sounds as an alarm") { sounds(AudioAttributes.CONTENT_TYPE_MUSIC) }
            // longer than an alarm nobody hears would wait
            SystemClock.sleep(AlarmWatch.WAIT_MS + 2_000)
            assertFalse(ringing())
            assertTrue(main { controller.isPlaying && controller.volume > 0.5f })
            send(PlaybackService.ACTION_ALARM_DISMISS)
            await("music is only music again") { main { controller.audioAttributes.usage == C.USAGE_MEDIA } }
        } finally { audio.setStreamVolume(AudioManager.STREAM_MUSIC, media, 0) }
    }

    @Test fun theWidgetAndAHeadsetButtonEndThePhonesSound() = withFixture(empty = true) { fixture, controller ->
        main { controller.setMediaItem(own(fixture)) }
        // earbuds send play while the player is paused
        for (press in listOf({ send(PlaybackService.ACTION_PLAY_PAUSE) }, ::pressHeadsetButton, { pressKey(KeyEvent.KEYCODE_MEDIA_PLAY) })) {
            startPhonesSound()
            press()
            await("silence") { !ringing() && !AlarmState.on.value }
            SystemClock.sleep(600)
            main { assertEquals(OWN, controller.currentMediaItem?.mediaId); assertFalse(controller.playWhenReady) }
        }
    }

    @Test fun aPauseEndsTheAlarmAndGivesTheQueueBack() = withFixture { fixture, controller ->
        for (press in listOf({ main { controller.pause() } }, { send(PlaybackService.ACTION_PLAY_PAUSE) }, ::pressHeadsetButton)) {
            main { controller.setMediaItem(own(fixture)) }
            startAlarm(fixture, controller)
            press()
            await("the listener's own queue is back") { queue(controller) == listOf(OWN) && !AlarmState.on.value }
            main { assertFalse(controller.playWhenReady) }
        }
    }

    @Test fun aSecondTapDoesNotStartTheMusicAgain() = withFixture { fixture, controller ->
        // the second is what earbuds send
        for ((first, second) in listOf(KeyEvent.KEYCODE_HEADSETHOOK to KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PAUSE to KeyEvent.KEYCODE_MEDIA_PLAY)) {
            main { controller.setMediaItem(own(fixture)) }
            startAlarm(fixture, controller)
            pressKey(first)
            pressKey(second)
            await("the listener's own queue is back") { ownSongIsBack(controller) }
            // longer than media3 waits for one more tap
            assertStoppedFor(controller, 1_200)
        }
    }

    // media3 reports the evening's pause once more when the alarm takes the sound
    @Test fun aSongAnotherAppStoppedInTheEveningLeavesTheAlarmOn() = visibly {
        for (empty in listOf(false, true)) withFixture(empty = empty) { fixture, controller ->
            main { controller.setMediaItem(own(fixture)); controller.prepare(); controller.play() }
            await("the evening's song plays") { main { controller.isPlaying } }
            val other = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).build()
            audio.requestAudioFocus(other)
            try { await("another app stops it") { main { !controller.playWhenReady } } } finally { audio.abandonAudioFocusRequest(other) }
            if (empty) startPhonesSound() else startAlarm(fixture, controller)
            SystemClock.sleep(1_500)
            assertTrue(AlarmState.on.value)
            assertTrue(if (empty) ringing() else sounds(AudioAttributes.CONTENT_TYPE_MUSIC) && main { controller.holdsAlarm() })
            send(PlaybackService.ACTION_ALARM_DISMISS)
            await("the evening's song is back") { ownSongIsBack(controller) && main { !controller.playWhenReady } }
        }
    }

    @Test fun songsThatCannotPlayLeaveThePhonesSoundInTheForeground() = withFixture(broken = true) { _, _ ->
        send(PlaybackService.ACTION_ALARM)
        await("the alarm sound") { ringing() }
        SystemClock.sleep(1_000)
        assertTrue("Android would soon silence it", inForeground())
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("silence") { !ringing() && !inForeground() }
    }

    @Test fun musicStartedWhileThePhoneRingsKeepsItsForeground() = withFixture(empty = true) { fixture, controller ->
        startPhonesSound()
        main { controller.setMediaItem(own(fixture)); controller.prepare(); controller.play() }
        await("the listener's music ends the alarm") { !ringing() && !AlarmState.on.value && main { controller.isPlaying } }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        SystemClock.sleep(600)
        assertTrue(main { controller.isPlaying })
        assertTrue(inForeground())
    }

    @Test fun aSongAddedToTheAlarmPlaysOnAmongTheListenersOwn() = withFixture { fixture, controller ->
        main { controller.setMediaItems(listOf(own(fixture), own(fixture, "next"))); controller.repeatMode = Player.REPEAT_MODE_OFF }
        startAlarm(fixture, controller)
        main { controller.addMediaItem(1, own(fixture, "added")); controller.seekTo(1, 0) }
        await("the added song plays") { main { controller.currentMediaItem?.mediaId == "added" && controller.isPlaying } }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("only the alarm's songs are gone") { queue(controller) == listOf(OWN, "added", "next") }
        SystemClock.sleep(600)
        main {
            assertEquals("added", controller.currentMediaItem?.mediaId)
            assertEquals(Player.REPEAT_MODE_OFF, controller.repeatMode)
            assertTrue(controller.isPlaying)
        }
    }

    @Test fun aPauseKeyStopsTheAddedSongAsWell() = withFixture { fixture, controller ->
        for (press in listOf({ send(PlaybackService.ACTION_PLAY_PAUSE) }, ::pressHeadsetButton)) {
            main { controller.setMediaItem(own(fixture)) }
            startAlarm(fixture, controller)
            main { controller.addMediaItem(1, own(fixture, "added")); controller.seekTo(1, 0) }
            await("the added song plays") { main { controller.currentMediaItem?.mediaId == "added" && controller.isPlaying } }
            press()
            await("silence") { !AlarmState.on.value && main { !controller.playWhenReady } }
            assertEquals(listOf(OWN, "added"), queue(controller).take(2))
        }
    }

    @Test fun shuffleForTheAlarmEndsWithIt() = withFixture { fixture, controller ->
        val ids = listOf(OWN, "b", "c", "d", "e")
        main { controller.setMediaItems(ids.map { own(fixture, it) }, 2, 0) }
        startAlarm(fixture, controller)
        main { controller.sendCustomCommand(SessionCommand(PlaybackService.CMD_SHUFFLE, Bundle().apply { putInt("target", 1) }), Bundle.EMPTY) }
        await("shuffle is on") { main { controller.shuffleModeEnabled } }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("the listener's queue is back in its order") {
            queue(controller) == ids && main { !controller.shuffleModeEnabled && controller.currentMediaItemIndex == 2 }
        }
    }

    @Test fun anEmptyPlayerGetsLastNightsQueueBack() = withFixture { fixture, controller ->
        assumeTrue("Needs an open library", container.sessionReady.value == true)
        val songs = listOf(OWN, "second").map { fixture.song.copy(id = it).toSavedTrack() }
        container.queueStore.save(container.currentAccountKey(), SavedQueue(songs, currentIndex = 1, positionSec = 5, repeat = 2))
        startAlarm(fixture, controller)
        send(PlaybackService.ACTION_ALARM_DISMISS)
        await("the queue from before the app was closed") {
            queue(controller) == listOf(OWN, "second") && main { controller.currentMediaItemIndex == 1 && controller.currentPosition in 4_900..5_100 &&
                controller.repeatMode == Player.REPEAT_MODE_ONE && !controller.playWhenReady }
        }
    }

    @Test fun theAppKeepsTheListenersQueueApartFromTheAlarms() = withViewModel { fixture, controller, vm ->
        val evening = listOf(OWN, "b", "c")
        main { vm.playAll(evening.map { fixture.song.copy(id = it) }, 1) }
        await("the evening's queue") { queue(controller) == evening && main { controller.isPlaying } }
        main { controller.pause(); vm.toggleShuffle(); vm.toggleShuffle(); vm.setSleepEndOfTrack() }
        await("shuffle with autoplay") { vm.state.value.smartShuffle && vm.state.value.sleepEndOfTrack }
        // autoplay may still add songs from this phone in between
        fun own() = queue(controller).filter { it in evening }
        val shuffled = own()
        startAlarm(fixture, controller)
        await("the evening's sleep timer is off") { !vm.state.value.sleepEndOfTrack }
        main { vm.playNext(fixture.song.copy(id = "added")); controller.seekToNextMediaItem() }
        await("the added song plays") { main { controller.currentMediaItem?.mediaId == "added" && controller.isPlaying } }
        SystemClock.sleep(300)
        assertFalse("the alarm was saved as a queue", fixture.song.id in savedIds())
        assertTrue(savedIds().containsAll(evening))
        main { controller.pause() }
        await("the evening's queue is back, with the added song") { own() == shuffled && "added" in queue(controller) && fixture.song.id !in queue(controller) }
        await("with its shuffle") { vm.state.value.smartShuffle && vm.state.value.queue.map { it.id }.containsAll(evening) }
    }

    @Test fun aSongPickedDuringTheAlarmCanBeUndone() = withViewModel { fixture, controller, vm ->
        val evening = listOf(OWN, "b", "c")
        main { vm.playAll(evening.map { fixture.song.copy(id = it) }, 1) }
        await("the evening's queue") { queue(controller) == evening && main { controller.isPlaying } }
        main { controller.pause() }
        await("it is saved") { savedIds() == evening }
        startAlarm(fixture, controller)
        main { vm.play(fixture.song.copy(id = "picked")) }
        await("the picked song ends the alarm") { queue(controller) == listOf("picked") && !AlarmState.on.value }
        main { vm.undoQueueReplacement(requireNotNull(vm.queueUndo.value)) }
        await("Undo leads back to the evening") { queue(controller) == evening && main { controller.currentMediaItemIndex == 1 && !controller.playWhenReady } }
    }

    @Test fun theWakeUpScreenOpensOverAuroraWhileThePhoneRings() {
        val lifecycle = PrecisionPlaybackDeviceTest()
        lifecycle.keepTargetForegroundForAudioFocus()
        val screens = instrumentation.addMonitor(AlarmActivity::class.java.name, null, false)
        try {
            withFixture(empty = true) { _, _ ->
                startPhonesSound()
                val screen = requireNotNull(instrumentation.waitForMonitorWithTimeout(screens, 8_000)) { "No way to end it on the screen" }
                pressHeadsetButton()
                await("it closes with the alarm") { screen.isFinishing || screen.isDestroyed }
            }
        } finally {
            instrumentation.removeMonitor(screens)
            lifecycle.removeFixturesAndFinishActivity()
        }
    }

    // what an approximate alarm does on android 12
    @Test fun anAlarmAndroidDoesNotStartRingsUntilItsScreenStartsIt() = withFixture { fixture, controller ->
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val notifications = context.getSystemService(NotificationManager::class.java)
        fun rings() = notifications.activeNotifications.any {
            it.notification.channelId == AlarmReceiver.RINGING_CHANNEL && it.notification.flags and Notification.FLAG_INSISTENT != 0
        }
        AlarmReceiver.ring(context)
        await("the notification rings") { rings() }
        val screen = instrumentation.startActivitySync(AlarmActivity.starting(context))
        await("the alarm takes over") { main { controller.currentMediaItem?.mediaId == fixture.song.id && controller.isPlaying } && !rings() }
        assertFalse(screen.isFinishing)
        pressHeadsetButton()
        await("its screen closes with it") { screen.isFinishing || screen.isDestroyed }
    }

    private fun savedIds() = container.queueStore.get(container.currentAccountKey())?.tracks.orEmpty().map { it.id }

    // Android gives music of one's own the audio focus only while the app is visible
    private fun visibly(check: () -> Unit) {
        val lifecycle = PrecisionPlaybackDeviceTest()
        lifecycle.keepTargetForegroundForAudioFocus()
        try { check() } finally { lifecycle.removeFixturesAndFinishActivity() }
    }

    private fun withViewModel(check: (FixtureBackend, MediaController, PlayerViewModel) -> Unit) = visibly {
        withFixture { fixture, controller ->
            val vm = main { ViewModelProvider(context.applicationContext as AuroraApplication)[PlayerViewModel::class.java] }
            main { controller.setMediaItem(own(fixture)) }
            await("the view model follows the player") { vm.state.value.current.id == OWN }
            try { check(fixture, controller, vm) } finally {
                // shuffle outlives the queue, and would be on in the next test as well
                main { if (vm.state.value.smartShuffle) vm.toggleShuffle(); vm.stopPlayback() }
            }
        }
    }

    private fun own(fixture: FixtureBackend, id: String = OWN) =
        MediaItem.Builder().setMediaId(id).setUri(fixture.song.streamUrl).setMimeType("audio/wav").build()

    @Test fun dismissDuringLibraryLookupCannotRestartMusicLater() = withFixture(delayed = true) { fixture, controller ->
        send(PlaybackService.ACTION_ALARM)
        runBlocking { withTimeout(5_000) { fixture.lookupStarted.await() } }
        send(PlaybackService.ACTION_ALARM_DISMISS)
        // Let the service process the dismiss before the delayed library response is released.
        instrumentation.waitForIdleSync()
        SystemClock.sleep(200)
        fixture.lookupGate?.complete(Unit)
        assertStoppedFor(controller, 1_200)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun alarmStopsNetworkPlaybackAndUsesTheLocalSession() {
        val lifecycle = PrecisionPlaybackDeviceTest()
        lifecycle.keepTargetForegroundForAudioFocus()
        val savedPrefs = runBlocking { container.settingsStore.exportPrefs() }
        try {
            runBlocking {
                container.settingsStore.setDspMode(com.aurora.music.data.DspMode.OFF)
                container.settingsStore.setDspConvEnabled(false)
            }
            withFixture { fixture, controller ->
                com.aurora.music.playback.network.NetworkOutputServiceDeviceTest.FakeDlna().use { receiver ->
                    try {
                        main {
                            controller.setMediaItem(MediaItem.Builder().setMediaId("remote-alarm-fixture")
                                .setUri(fixture.song.streamUrl).setMimeType("audio/wav").build())
                            controller.prepare()
                            controller.play()
                            container.networkOutput.connect(com.aurora.music.playback.network.NetworkTarget.Dlna(receiver.renderer))
                        }
                        await("network fixture playing") { receiver.playing }
                        send(PlaybackService.ACTION_ALARM)
                        await("alarm takes local playback") {
                            main { container.networkOutput.state.value.receiverName == null &&
                                controller.currentMediaItem?.mediaId == fixture.song.id && controller.isPlaying }
                        }
                        assertFalse(receiver.playing)
                        send(PlaybackService.ACTION_ALARM_DISMISS)
                        await("the queue from before the alarm is back, paused") {
                            main { controller.currentMediaItem?.mediaId == "remote-alarm-fixture" && !controller.playWhenReady }
                        }
                        SystemClock.sleep(800)
                        main { assertFalse("Dismissed alarm restarted playback", controller.playWhenReady) }
                    } finally {
                        main { container.networkOutput.disconnect() }
                        await("network fixture disconnected") { container.networkOutput.state.value.receiverName == null }
                    }
                }
            }
        } finally {
            runBlocking { container.settingsStore.importPrefs(savedPrefs) }
            lifecycle.removeFixturesAndFinishActivity()
        }
    }

    private fun assertStoppedFor(controller: MediaController, durationMs: Long) {
        val until = SystemClock.elapsedRealtime() + durationMs
        do {
            main {
                assertFalse("Dismissed alarm restarted playback", controller.playWhenReady)
                assertFalse("Dismissed alarm restored its queue", controller.holdsAlarm())
            }
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < until)
    }

    private fun withFixture(delayed: Boolean = false, empty: Boolean = false, broken: Boolean = false, check: (FixtureBackend, MediaController) -> Unit) {
        runBlocking { withTimeout(5_000) { container.sessionReady.first { it != null } } }
        assumeFalse("Leave an active exclusive USB route untouched", runBlocking { container.settingsStore.playbackPrefs.first().bitPerfectUsb })
        assumeFalse("Leave an active Mix session untouched", container.mixController.activeProject != null)
        val future = main {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        val controller = future.get(10, TimeUnit.SECONDS)
        if (main { controller.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE }) {
            main { controller.release() }
            assumeFalse("Leave a remote Cast session untouched", true)
        }
        val previous = main {
            QueueSnapshot(
                (0 until controller.mediaItemCount).map(controller::getMediaItemAt),
                controller.currentMediaItemIndex, controller.currentPosition,
                controller.playWhenReady, controller.repeatMode, controller.playbackParameters, controller.volume,
            )
        }
        val backendField = AppContainer::class.java.getDeclaredField("backend").apply { isAccessible = true }
        val originalBackend = container.backend
        val wave = wav()
        val fallback = originalBackend ?: LocalBackend(
            container.localLibrary, LocalStore(context.filesDir),
            Session("Alarm fixture", "Fixture", "", "local", ServerType.LOCAL),
        )
        val fixture = FixtureBackend(fallback, Song(
            "alarm-qa-${System.nanoTime()}", "Alarm fixture", "Aurora QA", "", "", 12,
            streamUrl = wave.toURI().toString() + if (broken) ".missing" else "",
        ), if (delayed) CompletableDeferred() else null, empty)
        backendField.set(container, fixture)
        val account = container.currentAccountKey()
        val savedQueue = container.queueStore.get(account)
        try {
            main { controller.pause(); controller.clearMediaItems() }
            check(fixture, controller)
        } finally {
            send(PlaybackService.ACTION_ALARM_DISMISS)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
            fixture.lookupGate?.complete(Unit)
            SystemClock.sleep(150)
            // Also clear a late lookup if running against the pre-fix service.
            send(PlaybackService.ACTION_ALARM_DISMISS)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
            backendField.set(container, originalBackend)
            runBlocking { container.queueStore.restoreAccount(account, savedQueue) }
            main {
                controller.pause()
                if (previous.items.isNotEmpty()) {
                    controller.setMediaItems(previous.items, previous.index.coerceIn(previous.items.indices), previous.position)
                    controller.prepare()
                } else controller.clearMediaItems()
                controller.repeatMode = previous.repeatMode
                controller.playbackParameters = previous.parameters
                controller.volume = previous.volume
                if (previous.playing && previous.items.isNotEmpty()) controller.play()
                controller.release()
            }
            wave.delete()
        }
    }

    private data class QueueSnapshot(
        val items: List<MediaItem>, val index: Int, val position: Long, val playing: Boolean,
        val repeatMode: Int, val parameters: PlaybackParameters, val volume: Float,
    )

    private class FixtureBackend(
        private val delegate: MediaBackend,
        val song: Song,
        val lookupGate: CompletableDeferred<Unit>?,
        private val empty: Boolean = false,
    ) : MediaBackend by delegate {
        val lookupStarted = CompletableDeferred<Unit>()
        override suspend fun starredSongs(): List<Song> {
            lookupStarted.complete(Unit)
            lookupGate?.await()
            return if (empty) emptyList() else listOf(song)
        }
        override suspend fun songFor(id: String): Song? = song.takeIf { id == it.id }
        override suspend fun scrobble(id: String) { /* The test fixture must not be scrobbled to a server. */ }
    }

    private fun wav(): File {
        val file = File(context.cacheDir, "alarm-qa-${System.nanoTime()}.wav")
        val rate = 44_100
        val count = rate * 12
        val size = count * 4
        file.outputStream().buffered().use { out ->
            fun le(value: Int, bytes: Int) { repeat(bytes) { out.write(value ushr (it * 8) and 255) } }
            out.write("RIFF".toByteArray()); le(size + 36, 4); out.write("WAVEfmt ".toByteArray()); le(16, 4)
            le(1, 2); le(2, 2); le(rate, 4); le(rate * 4, 4); le(4, 2); le(16, 2)
            out.write("data".toByteArray()); le(size, 4)
            for (i in 0 until count) {
                val sample = (sin(2 * PI * 440 * i / rate) * 0.03 * 32767).toInt()
                le(sample, 2); le(sample, 2)
            }
        }
        return file
    }

    private companion object { const val OWN = "alarm-own-song" }
}
