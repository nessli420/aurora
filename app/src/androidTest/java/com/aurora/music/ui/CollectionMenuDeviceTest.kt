package com.aurora.music.ui

import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.ViewGroup
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.aurora.music.AuroraApplication
import com.aurora.music.BuildConfig
import com.aurora.music.R
import com.aurora.music.data.Session
import com.aurora.music.data.LibraryTabs
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.playback.PrecisionPlaybackDeviceTest
import com.aurora.music.viewmodel.PlayerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CollectionMenuDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun likedSongsUsesTheThemeHeartInTheLibraryAndDetailWithAnIllustratedTrack() = withLibrary { app, fixture ->
        fun requireCover(stage: String, minimumSizeDp: Int) {
            fixture.await("theme heart on $stage") { fixture.main {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).any { activity ->
                    (activity.window.decorView as ViewGroup).descendants.filterIsInstance<RootForTest>().any { root ->
                        root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).any { node ->
                            node.config.getOrNull(SemanticsProperties.TestTag) == "liked-songs-artwork" &&
                                node.boundsInWindow.width >= minimumSizeDp * root.density.density &&
                                node.boundsInWindow.height >= minimumSizeDp * root.density.density
                        }
                    }
                }
            } }
        }
        val songs = requireNotNull(app.container.repository.detail("liked", "liked")).tracks
        assertTrue("The fixture track supplies its own cover", songs.single().artworkUrl.isNotBlank())
        click(appString(R.string.text_library_b8100f))
        click(appString(R.string.text_playlists_77b69f))
        node(appString(R.string.text_liked_songs_58c3a9))
        requireCover("playlist list", 32)
        click(appString(R.string.text_liked_songs_58c3a9))
        node("Liked fixture track")
        requireCover("collection header", 150)
    }

    @Test fun likedSongsOpensTheOfflineChecklistOnlyFromTheMenu() = withLibrary { _, _ ->
        openLikedSongs()
        val ready = appString(R.string.playlist_offline)
        val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
        assertFalse(root.findAccessibilityNodeInfosByText(ready).any { it.isVisibleToUser })
        click(appString(R.string.text_more_4bab2d))
        click(ready)
        node(appString(R.string.playlist_offline_count, 0, 1))
        click(appString(R.string.text_close_bbfa77))
        node("Liked fixture track")
    }

    @Test fun likedSongsHeaderDownloadCanBeStoppedInTheChecklist() {
        val streamStarted = CountDownLatch(1)
        withLibrary(streamStarted) { _, _ ->
            openLikedSongs()
            click(appString(R.string.text_download_a479c9))
            assertTrue("The header started a track download", streamStarted.await(10, TimeUnit.SECONDS))
            click(appString(R.string.text_more_4bab2d))
            click(appString(R.string.playlist_offline))
            val stop = appString(R.string.playlist_offline_stop)
            click(stop)
            node(appString(R.string.playlist_offline_count, 0, 1))
            node(appString(R.string.playlist_offline_download_missing))
            val dialog = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            assertFalse(dialog.findAccessibilityNodeInfosByText(stop).any { it.isVisibleToUser })
            click(appString(R.string.text_close_bbfa77))
        }
    }

    @Test fun holdingAPlaylistInTheLibraryOpensItsMenu() = withLibrary { _, _ ->
        click(appString(R.string.text_library_b8100f))
        click(appString(R.string.text_playlists_77b69f))
        node("Find fixture") { match ->
            var row: AccessibilityNodeInfo? = match
            while (row != null && !row.isLongClickable) row = row.parent
            row?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
        }
        node(appString(R.string.text_pin_to_library_7b01e2))
        click(appString(R.string.text_delete_playlist_b55b18))
        node(appString(R.string.text_delete_137cdc, "Find fixture"))
        click(appString(R.string.text_cancel_77dfd2))
    }

    private fun openLikedSongs() {
        click(appString(R.string.text_library_b8100f))
        click(appString(R.string.text_playlists_77b69f))
        click(appString(R.string.text_liked_songs_58c3a9))
        node("Liked fixture track")
    }

    @Test fun playlistSongArtworkAnimatesWhilePlayingAndReturnsToItsCoverOnPause() = withLibrary(playable = true) { _, fixture ->
        org.junit.Assume.assumeTrue("System animations are enabled", android.animation.ValueAnimator.areAnimatorsEnabled())
        fixture.withProcessingFixture(0) { controller, _ ->
            openLikedSongs()
            click("Liked fixture track")
            fixture.await("playlist row is playing", controller) { fixture.main { controller.isPlaying } }
            val activity = fixture.main { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single() }
            fun indicatorBounds(): Rect? = fixture.main {
                (activity.window.decorView as ViewGroup).descendants.filterIsInstance<RootForTest>().flatMap { root ->
                    root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).asSequence()
                }.firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "song-row-playing-bars" }
                    ?.boundsInWindow?.let { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
                    ?.takeUnless { it.isEmpty }
            }
            fixture.await("playing bars over the song artwork") { indicatorBounds() != null }
            val area = requireNotNull(indicatorBounds())
            fun frame(): IntArray {
                val bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
                try {
                    val result = CompletableFuture<Int>()
                    PixelCopy.request(activity.window, area, bitmap, { result.complete(it) }, Handler(Looper.getMainLooper()))
                    assertEquals(PixelCopy.SUCCESS, result.get(3, TimeUnit.SECONDS))
                    return IntArray(area.width() * area.height()).also {
                        bitmap.getPixels(it, 0, area.width(), 0, 0, area.width(), area.height())
                    }
                } finally { bitmap.recycle() }
            }
            // Capture only the bars. The playhead and miniplayer can change elsewhere in the window.
            val playingFrames = List(6) { SystemClock.sleep(97); frame().contentHashCode() }
            assertTrue("The playing indicator should render multiple distinct frames", playingFrames.distinct().size >= 3)
            fixture.main { controller.pause() }
            fixture.await("paused artwork", controller) { fixture.main { !controller.isPlaying } && indicatorBounds() == null }
            // The fixture serves a solid green cover, so this also verifies the same row is still in view.
            fixture.await("the original green cover shows through") {
                val pixels = frame()
                pixels.count { android.graphics.Color.green(it) > 230 && android.graphics.Color.red(it) < 25 &&
                    android.graphics.Color.blue(it) < 25 } > pixels.size * 0.9
            }
            val paused = frame()
            repeat(3) {
                SystemClock.sleep(97)
                assertTrue("The paused artwork should stay still", paused.contentEquals(frame()))
            }
        }
    }

    @Test fun switchingSongsKeepsUndoInQueueWithoutShowingASnackbar() = withLibrary(playable = true) { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val previous = requireNotNull(app.container.repository.detail("playlist", "find")).tracks.take(3)
        val originalIds = previous.map { it.id }
        fixture.withProcessingFixture(0) { controller, _ ->
            fixture.main { player.playCollection("playlist", "find", previous, 1, previous.size); player.setExpanded(false) }
            fun queueIds() = (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId }
            fixture.await("middle song in the original queue plays", controller) { fixture.main {
                controller.isPlaying && controller.currentMediaItem?.mediaId == previous[1].id && queueIds() == originalIds
            } }
            openLikedSongs()
            click("Liked fixture track")
            fixture.await("the tapped track replaces the queue", controller) { fixture.main {
                controller.isPlaying && controller.mediaItemCount == 1 &&
                    player.state.value.current.title == "Liked fixture track" && player.queueUndo.value != null
            } }
            node(appString(R.string.tablet_now_playing))
            val snackbarLabels = listOf("Queue replaced", appString(R.string.text_undo_39fc72))
            repeat(5) {
                val window = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
                assertFalse("A queue replacement should not show an Undo snackbar",
                    snackbarLabels.any { label -> window.findAccessibilityNodeInfosByText(label).any { it.isVisibleToUser } })
                SystemClock.sleep(80)
            }
            fixture.main { player.setExpanded(true) }
            click(appString(R.string.text_queue_d325fc))
            click(appString(R.string.undo_queue_replacement))
            fixture.await("Undo in Queue restores the original songs and playing index", controller) { fixture.main {
                controller.isPlaying && controller.currentMediaItemIndex == 1 && queueIds() == originalIds
            } }
        }
    }

    @Test fun stagingShuffleKeepsTheOtherSongPlayingUntilPlayAndMarksTheActivePlaylist() = withLibrary(playable = true) { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val file = fixture.wav("unrelated", 8_000, 8_000 * 45) { _, _ -> 0 }
        val unrelated = Song("unrelated", "Already playing", "Artist", "", "", 45, streamUrl = file.toURI().toString())
        fixture.withProcessingFixture(0) { controller, _ ->
            fixture.main { player.play(unrelated); player.setExpanded(false) }
            fixture.await("unrelated song is playing", controller) { fixture.main { controller.isPlaying } }
            openLikedSongs()
            fun assertUnchanged() = fixture.main {
                assertEquals(unrelated.id, controller.currentMediaItem?.mediaId)
                assertEquals(1, controller.mediaItemCount)
                assertFalse(controller.shuffleModeEnabled)
                assertTrue(controller.isPlaying)
            }
            click(appString(R.string.playlist_shuffle_off))
            node(appString(R.string.playlist_shuffle_on))
            assertUnchanged()
            click(appString(R.string.playlist_shuffle_on))
            node(appString(R.string.shuffle_autoplay))
            assertUnchanged()
            click(appString(R.string.shuffle_autoplay))
            click(appString(R.string.playlist_shuffle_off))
            node(appString(R.string.playlist_shuffle_on))
            assertUnchanged()
            click(appString(R.string.text_play_5d12bd))
            node("Now Playing")
            fixture.await("liked track is playing", controller) { fixture.main {
                controller.isPlaying && player.state.value.current.title == "Liked fixture track"
            } }
            fixture.await("Media3 applies shuffle to ${player.state.value.origin}", controller) { fixture.main { controller.shuffleModeEnabled } }
            assertTrue("The detail supplied this queue, origin=${player.state.value.origin}", player.state.value.origin?.startsWith("liked:") == true)
            click("Now Playing")
            fixture.await("playlist paused", controller) { fixture.main { !controller.playWhenReady } }
            node(appString(R.string.text_play_5d12bd))
            click("Liked fixture track")
            node("Now Playing")
            fixture.main { assertEquals("Liked fixture track", player.state.value.current.title); player.stopPlayback() }
        }
    }

    @Test fun headerShuffleChangesThePlayingQueueAndOnlyStagesWhilePaused() = withLibrary(playable = true) { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val off = appString(R.string.playlist_shuffle_off)
        val on = appString(R.string.playlist_shuffle_on)
        val smart = appString(R.string.shuffle_autoplay)
        val play = appString(R.string.text_play_5d12bd)
        fixture.withProcessingFixture(0) { controller, _ ->
            click(appString(R.string.text_library_b8100f))
            click(appString(R.string.text_playlists_77b69f))
            click("Find fixture")
            node(off)
            click(play)
            fun queueIds() = (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId }
            fixture.await("playlist starts in order", controller) { fixture.main {
                controller.isPlaying && !controller.shuffleModeEnabled && controller.mediaItemCount == 75
            } }
            val original = fixture.main { queueIds() }
            fixture.main { controller.seekToNextMediaItem() }
            fixture.await("second track plays past the start", controller) { fixture.main {
                controller.currentMediaItem?.mediaId == original[1] && controller.isPlaying && controller.currentPosition >= 2_000
            } }
            val position = fixture.main { controller.currentPosition }
            fun assertStillPlaying() = fixture.main {
                assertEquals(original[1], controller.currentMediaItem?.mediaId)
                assertTrue(controller.isPlaying)
                assertTrue("Shuffle restarted the song", controller.currentPosition >= position)
            }

            click(off)
            node(on)
            fixture.await("shuffle moves the current track to the head of the real queue", controller) { fixture.main {
                controller.shuffleModeEnabled && player.state.value.shuffle && !player.state.value.smartShuffle &&
                    queueIds().let { it.firstOrNull() == original[1] && it.sorted() == original.sorted() }
            } }
            assertStillPlaying()
            click(on)
            node(smart)
            fixture.await("smart shuffle places a pick at every third queue track", controller) { fixture.main {
                val picks = queueIds().withIndex().filter { it.value in player.state.value.smartPicks }
                controller.shuffleModeEnabled && player.state.value.smartShuffle && picks.size >= 2 &&
                    picks.map { it.index } == (1..picks.size).map { controller.currentMediaItemIndex + 3 * it }
            } }
            assertStillPlaying()
            click(smart)
            node(off)
            fixture.await("turning shuffle off restores the actual playlist", controller) { fixture.main {
                !controller.shuffleModeEnabled && !player.state.value.shuffle && !player.state.value.smartShuffle && queueIds() == original
            } }
            assertStillPlaying()

            click(appString(R.string.tablet_now_playing))
            node(play)
            fixture.await("playlist is paused", controller) { fixture.main { !controller.playWhenReady } }
            val pausedAt = fixture.main { controller.currentPosition }
            click(off)
            node(on)
            fixture.main {
                assertFalse(controller.playWhenReady)
                assertFalse(controller.shuffleModeEnabled)
                assertFalse(player.state.value.shuffle)
                assertEquals(original, queueIds())
                assertEquals(original[1], controller.currentMediaItem?.mediaId)
                assertTrue("Staging moved the paused song", kotlin.math.abs(controller.currentPosition - pausedAt) < 200)
            }
            click(play)
            fixture.await("Play applies the staged shuffle", controller) { fixture.main {
                controller.isPlaying && controller.shuffleModeEnabled && player.state.value.shuffle
            } }
        }
    }

    @Test fun downloadsTileOpensTracksDirectlyAndPlaysTheirSortedOrder() = withLibrary(playable = true, allTab = true) { app, fixture ->
        val manager = app.container.downloadManager
        val base = requireNotNull(app.container.repository.detail("playlist", "find")).tracks.first()
        val suffix = UUID.randomUUID().toString()
        val first = base.copy(id = "z-$suffix", title = "Zulu offline")
        val second = base.copy(id = "a-$suffix", title = "Alpha offline")
        try {
            assertTrue(manager.downloadAll(listOf(first, second)))
            withTimeout(15_000) { manager.downloads.first { first.id in it && second.id in it } }
            fixture.withProcessingFixture(0) { controller, _ ->
                click(appString(R.string.text_library_b8100f))
                click(appString(R.string.text_downloads_a862c2))
                node(first.title)
                node(second.title)
                click(appString(R.string.track_sort_button))
                click(appString(R.string.track_sort_title))
                fun top(label: String) = Rect().also(node(label)::getBoundsInScreen).top
                assertTrue("Downloads sorted by title", top(second.title) < top(first.title))
                click(second.title)
                fixture.await("queue uses visible download order", controller) { fixture.main {
                    controller.currentMediaItem?.mediaId == second.id &&
                        (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it).mediaId } == listOf(second.id, first.id)
                } }
            }
        } finally {
            manager.removeDownload(first.id)
            manager.removeDownload(second.id)
        }
    }

    private fun withLibrary(streamStarted: CountDownLatch? = null,
                            playable: Boolean = false, allTab: Boolean = false,
                            block: suspend (AuroraApplication, PrecisionPlaybackDeviceTest) -> Unit) = runBlocking {
        val app = instrumentation.targetContext.applicationContext as AuroraApplication
        val container = app.container
        val settings = container.settingsStore
        val previous = settings.exportPrefs()
        val previousSession = settings.session.first()
        val fixture = PrecisionPlaybackDeviceTest()
        val favoriteId = "menu-test-${UUID.randomUUID()}"
        val albumCover = Buffer().also { buffer ->
            val cover = Bitmap.createBitmap(intArrayOf(android.graphics.Color.GREEN), 1, 1, Bitmap.Config.ARGB_8888)
            cover.compress(Bitmap.CompressFormat.PNG, 100, buffer.outputStream())
            cover.recycle()
        }
        val audio = if (playable) fixture.wav("collection-songs", 8_000, 8_000 * 40) { _, _ -> 0 }.readBytes() else null
        val entries = (0 until 75).joinToString(",") {
            """{"id":"track-$it","title":"Locate track $it","duration":60,"suffix":"wav"}"""
        }
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.requestUrl?.pathSegments?.last() == "getCoverArt.view" &&
                        request.requestUrl?.queryParameter("id") == favoriteId) {
                        return MockResponse().setHeader("Content-Type", "image/png").setBody(albumCover.clone())
                    }
                    if (audio != null && request.requestUrl?.pathSegments?.last() == "stream.view") {
                        return MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(audio))
                    }
                    if (request.requestUrl?.pathSegments?.last() == "stream.view" &&
                        request.requestUrl?.queryParameter("id") == favoriteId) {
                        streamStarted?.countDown()
                        return MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(ByteArray(64 * 1024)))
                            .throttleBody(256, 250, TimeUnit.MILLISECONDS)
                    }
                    val data = when (request.requestUrl?.pathSegments?.last()) {
                        "getPlaylists.view" -> ""","playlists":{"playlist":[{"id":"find","name":"Find fixture","songCount":75}]}"""
                        "getPlaylist.view" -> ""","playlist":{"id":"find","name":"Find fixture","songCount":75,"entry":[$entries]}"""
                        "getSimilarSongs2.view" -> when (val id = request.requestUrl?.queryParameter("id").orEmpty()) {
                            "autoplay-seed" -> ""","similarSongs2":{"song":[
                                {"id":"contrast","title":"Overdrive","artist":"Relay","genre":"Metal","duration":40,"suffix":"wav"},
                                {"id":"discovery","title":"After Dark","artist":"Transit","genre":"Ambient","duration":40,"suffix":"wav"}
                            ]}"""
                            else -> if (id.startsWith("track-")) {
                                val picks = (1..2).joinToString(",") { n ->
                                    """{"id":"pick-$id-$n","title":"Discovery $id-$n","artist":"Guest $id","duration":40,"suffix":"wav"}"""
                                }
                                ""","similarSongs2":{"song":[$picks]}"""
                            } else ""
                        }
                        "getStarred2.view" -> ""","starred2":{"song":[{"id":"$favoriteId","title":"Liked fixture track","coverArt":"$favoriteId","suffix":"wav"}]}"""
                        else -> ""
                    }
                    return MockResponse().setBody("""{"subsonic-response":{"status":"ok"$data}}""")
                }
            }
            val session = Session(server.url("/").toString(), "find-test", "salt", "token")
            try {
                settings.setUnifiedLibrary(false)
                if (allTab) settings.setLibraryTabs(LibraryTabs())
                settings.setOfflineMode(false)
                settings.setMobileDataDownloads(true)
                settings.setOnboardingSeen()
                settings.setStarPromptSeen()
                settings.setWhatsNewSeen(BuildConfig.VERSION_NAME)
                container.applySession(session)
                fixture.keepTargetForegroundForAudioFocus()
                block(app, fixture)
            } finally {
                fixture.removeFixturesAndFinishActivity()
                if (previousSession == null) container.signOut() else container.applySession(previousSession)
                settings.removeSavedSession(session)
                settings.restoreBackupPrefs(previous).getOrThrow()
            }
        }
        Unit
    }

    @Test fun autoplayContinuesIntoANewArtistInTheSeedsGenre() = withLibrary(playable = true) { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val audio = fixture.wav("autoplay-seed", 8_000, 8_000 * 10) { _, _ -> 0 }
        val seed = Song("autoplay-seed", "Nightfall", "Dusk", "", "", 10, genre = "Ambient", streamUrl = audio.toURI().toString())
        fixture.withProcessingFixture(0) { controller, _ ->
            runBlocking { app.container.settingsStore.setAutoplayRadio(true) }
            fixture.main { player.playAll(listOf(seed)) }
            fixture.await("the same-genre discovery leads the appended queue", controller) { fixture.main {
                controller.mediaItemCount == 3 && controller.getMediaItemAt(1).mediaId == "discovery"
            } }
            fixture.main { controller.seekTo(9_700) }
            fixture.await("Media3 naturally advances to the recommended track", controller) { fixture.main {
                controller.currentMediaItem?.mediaId == "discovery" && controller.isPlaying
            } }
        }
    }

    @Test fun smartShuffleReplenishesAfterTheLastAvailablePick() = withLibrary(playable = true) { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val songs = requireNotNull(app.container.repository.detail("playlist", "find")).tracks
        fixture.withProcessingFixture(0) { controller, _ ->
            fun picks() = (0 until controller.mediaItemCount).filter { controller.getMediaItemAt(it).mediaId in player.state.value.smartPicks }
            fixture.main {
                player.playCollection("playlist", "find", songs, 0, songs.size, com.aurora.music.data.CollectionShuffle.SMART)
            }
            fixture.await("first batch reaches the playlist", controller) { fixture.main { picks().size >= 2 } }
            val firstBatch = fixture.main { picks() }
            val last = firstBatch.last()
            fixture.main { controller.seekTo(last, 0) }
            fixture.await("new picks follow the exhausted batch at the same spacing", controller) { fixture.main {
                controller.currentMediaItemIndex == last && picks().drop(firstBatch.size).take(2) == listOf(last + 3, last + 6)
            } }
        }
    }

    @Test fun bookResumesInTheSecondFileAndChapterMenuCanSeekBackWhilePaused() = withLibrary { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val item = UUID.randomUUID().toString()
        val files = (0..1).map { i ->
            val source = fixture.wav("spoken-part-$i", 8_000, 8_000 * 40) { _, _ -> 0 }
            val start = 40_000L * i
            Song("book-file-$i", "Part $i", "Reader", "Book", "", 40, streamUrl = source.toURI().toString(),
                spokenPart = SpokenPart(item, start, 40_000,
                    chapters = listOf(SpokenChapter("Chapter $i", start + 6_000)),
                    resumeMs = 55_000, totalDurationMs = 80_000))
        }
        fixture.withProcessingFixture(0) { controller, _ ->
            fixture.main { player.playCollection("album", item, files, null, 2); player.setExpanded(true) }
            fixture.await("book resumed at the saved position", controller) { fixture.main {
                controller.isPlaying && controller.currentMediaItem?.mediaId == files[1].id && controller.currentPosition >= 15_000
            } }
            fixture.main { controller.pause() }
            click(appString(R.string.text_more_4bab2d))
            click(appString(R.string.spoken_chapters))
            click("Chapter 0")
            fixture.await("chapter opened in its own file and remained paused", controller) { fixture.main {
                controller.currentMediaItem?.mediaId == files[0].id && !controller.playWhenReady &&
                    kotlin.math.abs(controller.currentPosition - 6_000L) < 250
            } }
        }
    }

    @Test fun playerMenuSeeksWithinTheSameRegularSong() = withLibrary { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val audio = fixture.wav("menu-seek", 8_000, 8_000 * 40) { _, _ -> 0 }
        val song = requireNotNull(app.container.repository.detail("playlist", "find")).tracks.first()
            .copy(streamUrl = audio.toURI().toString(), durationSec = 40)
        fixture.withProcessingFixture(0) { controller, _ ->
            fixture.main { player.play(song); player.setExpanded(true) }
            fixture.await("regular song playing", controller) { fixture.main {
                controller.currentMediaItem?.mediaId == song.id && controller.isPlaying
            } }
            fixture.main { controller.pause(); controller.seekTo(6_000) }
            fun awaitPosition(seconds: Int) = fixture.await("song at ${seconds}s", controller) { fixture.main {
                controller.currentMediaItem?.mediaId == song.id && !controller.playWhenReady &&
                    kotlin.math.abs(controller.currentPosition - seconds * 1000L) < 250 &&
                    kotlin.math.abs(player.position.value - seconds) < 0.25f
            } }
            awaitPosition(6)
            fun seekFromMenu(label: Int, expectedSeconds: Int) {
                click(appString(R.string.text_more_4bab2d))
                click(appString(label, 10))
                awaitPosition(expectedSeconds)
            }
            seekFromMenu(R.string.skip_forward_seconds, 16)
            seekFromMenu(R.string.skip_back_seconds, 6)
            seekFromMenu(R.string.skip_back_seconds, 0)
        }
    }

    @Test fun playerAndCollectionMenusBothLocateThePausedTrack() = withLibrary { app, fixture ->
        val player = fixture.main { ViewModelProvider(app)[PlayerViewModel::class.java] }
        val audio = fixture.wav("find-in-playlist", 8_000, 8_000 * 10) { _, _ -> 0 }
        val songs = requireNotNull(app.container.repository.detail("playlist", "find")).tracks.map {
            it.copy(streamUrl = audio.toURI().toString())
        }
        fixture.withProcessingFixture(0) { controller, _ ->
            fixture.main { player.playCollection("playlist", "find", songs, 60, songs.size) }
            fixture.await("track 60 reaches the service", controller) {
                fixture.main { controller.currentMediaItem?.mediaId == songs[60].id }
            }
            fixture.main { controller.pause(); player.setExpanded(true) }
            click(appString(R.string.text_more_4bab2d))
            click(appString(R.string.find_show_in_playlist))
            // A neighboring title can only be visible if the playlist actually scrolled.
            node("Locate track 61")
            val automation = instrumentation.uiAutomation
            val bounds = Rect().also(automation.rootInActiveWindow::getBoundsInScreen)
            val x = bounds.centerX()
            val from = bounds.top + bounds.height() / 4
            val to = bounds.bottom - bounds.height() / 5
            for (attempt in 1..16) {
                if (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Find fixture")?.any { it.isVisibleToUser } == true) break
                ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("input swipe $x $from $x $to 120"))
                    .use { it.readBytes() }
            }
            node("Find fixture")
            click(appString(R.string.text_more_4bab2d))
            click(appString(R.string.find_show_in_playlist))
            node("Locate track 61")
            fixture.main {
                assertFalse(player.state.value.expanded)
                assertFalse(controller.playWhenReady)
                player.stopPlayback()
            }
        }
    }

    private fun click(label: String) {
        node(label) { match ->
            var button: AccessibilityNodeInfo? = match
            while (button != null && !button.isClickable) button = button.parent
            button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    private fun node(label: String, accept: (AccessibilityNodeInfo) -> Boolean = { true }): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label) && accept(node)) return node
            return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
        }
        val deadline = SystemClock.elapsedRealtime() + 12_000
        do {
            instrumentation.uiAutomation.rootInActiveWindow?.let(::find)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Could not find '$label' on screen")
    }
}
