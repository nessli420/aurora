package com.aurora.music.playback

import android.content.ComponentName
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** The car sends framework transport commands with browse IDs, without stream URIs. */
class AndroidAutoPlaybackDeviceTest {
    @Test fun browserSelectionAndEmptyPlayerResumeProduceDecodedAudio() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (context.applicationContext as AuroraApplication).container
        val settings = container.settingsStore
        val previous = runBlocking { settings.exportPrefs() }
        val oldSession = runBlocking { settings.session.first() }
        val unique = UUID.randomUUID().toString()
        val session = Session("auto-$unique", "Fixture", "", "local", ServerType.LOCAL)
        val fixture = PrecisionPlaybackDeviceTest()
        val downloadId = "auto-download-$unique"
        try {
            runBlocking {
                settings.setUnifiedLibrary(false)
                settings.setMobileDataDownloads(true)
                settings.setOfflineMode(false)
                container.applySession(session)
            }
            fixture.keepTargetForegroundForAudioFocus()
            fixture.withProcessingFixture(0) { player, _ ->
                val wav = fixture.tone(44_100, 20)
                val song = SavedTrack(id = downloadId, title = "Car audio fixture", artist = "Aurora",
                    durationSec = 20, streamUrl = Uri.fromFile(wav).toString(), suffix = "wav")
                assertTrue(container.downloadManager.downloadSong(song.toSong()))
                runBlocking { withTimeout(12_000) { container.downloadManager.downloads.first { downloadId in it } } }
                val ready = CompletableFuture<Unit>()
                val browser = fixture.main {
                    MediaBrowser(context, ComponentName(context, PlaybackService::class.java),
                        object : MediaBrowser.ConnectionCallback() {
                            override fun onConnected() { ready.complete(Unit) }
                            override fun onConnectionFailed() { ready.completeExceptionally(AssertionError("Car browser connection failed")) }
                        }, null).also { it.connect() }
                }
                try {
                    ready.get(12, TimeUnit.SECONDS)
                    val rows = CompletableFuture<List<MediaBrowser.MediaItem>>()
                    val controls = fixture.main {
                        browser.subscribe("cat_downloads", object : MediaBrowser.SubscriptionCallback() {
                            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                                rows.complete(children)
                            }
                            override fun onError(parentId: String) { rows.completeExceptionally(AssertionError("Downloads unavailable")) }
                        })
                        MediaController(context, browser.sessionToken).transportControls
                    }
                    val row = rows.get(12, TimeUnit.SECONDS).single { it.description.title == song.title }
                    assertTrue(row.isPlayable)
                    fun assertAudio(title: String, after: Long, position: Long) {
                        fixture.await("car playing $title from $position ms", player) {
                            fixture.main { player.isPlaying && player.mediaMetadata.title == title && player.currentPosition >= position } &&
                                container.signalPath.value.measurements?.after?.let { it.measuredAtNanos > after && it.leftRms > 0.000001 } == true
                        }
                    }
                    var started = System.nanoTime()
                    fixture.main { controls.playFromMediaId(row.mediaId, null) }
                    assertAudio(requireNotNull(song.title), started, 200)
                    fixture.main { player.stop(); player.clearMediaItems() }
                    fixture.await("car player emptied", player) { fixture.main { player.mediaItemCount == 0 } }
                    val resumed = song.copy(id = "resume-$unique", title = "Resumed in the car")
                    val saved = SavedQueue(listOf(song, resumed), currentIndex = 1, positionSec = 5)
                    container.queueStore.save(container.currentAccountKey(), saved)
                    started = System.nanoTime()
                    fixture.main { controls.play() }
                    assertAudio(requireNotNull(resumed.title), started, 5_000)
                } finally { fixture.main { browser.disconnect() } }
            }
        } finally {
            container.downloadManager.removeDownload(downloadId)
            fixture.removeFixturesAndFinishActivity()
            runBlocking {
                if (oldSession == null) container.signOut() else container.applySession(oldSession)
                settings.removeSavedSession(session)
                settings.restoreBackupPrefs(previous).getOrThrow()
            }
        }
    }
}
