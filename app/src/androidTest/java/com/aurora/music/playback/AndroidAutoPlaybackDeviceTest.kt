package com.aurora.music.playback

import android.content.ComponentName
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.net.Uri
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.SavedQueue
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.localization.appString
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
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

    private val requests = CopyOnWriteArrayList<String>()

    // a book in two files left three seconds into the second, and a show with one half-heard episode
    private fun shelf(audio: ByteArray) = object : Dispatcher() {
        private val book = """{"id":"book1","mediaType":"book","media":{"metadata":{"title":"River","authorName":"A. Writer"},"numTracks":2,"duration":40}}"""
        private val show = """{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Backstage","author":"Host"},"numEpisodes":1}}"""
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            if ("/file/" in url.encodedPath) {
                val start = request.getHeader("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                if (start !in audio.indices) return MockResponse().setResponseCode(416)
                return MockResponse().setHeader("Content-Type", "audio/wav").setHeader("Accept-Ranges", "bytes")
                    .setResponseCode(if (start > 0) 206 else 200)
                    .apply { if (start > 0) setHeader("Content-Range", "bytes $start-${audio.lastIndex}/${audio.size}") }
                    .setBody(Buffer().write(audio, start, audio.size - start))
            }
            if (request.method == "PATCH") {
                requests += "${url.encodedPath} ${request.body.readUtf8()}"
                return MockResponse()
            }
            val json = when (url.encodedPath) {
                "/api/libraries" -> """{"libraries":[{"id":"books","mediaType":"book"},{"id":"shows","mediaType":"podcast"}]}"""
                "/api/libraries/books/items" -> """{"total":1,"results":[$book]}"""
                "/api/libraries/shows/items" -> """{"total":1,"results":[$show]}"""
                "/api/items/book1" -> """{"id":"book1","mediaType":"book","userMediaProgress":{"libraryItemId":"book1","currentTime":23,"lastUpdate":1000},"media":{
                    "metadata":{"title":"River","authors":[{"name":"A. Writer"}]},"duration":40,"tracks":[
                    {"index":1,"startOffset":0,"duration":20,"title":"One.wav","contentUrl":"/api/items/book1/file/11"},
                    {"index":2,"startOffset":20,"duration":20,"title":"Two.wav","contentUrl":"/api/items/book1/file/22"}]}}"""
                "/api/items/show1" -> """{"id":"show1","mediaType":"podcast","media":{"metadata":{"title":"Backstage","author":"Host"},"episodes":[
                    {"id":"episode1","title":"Act One","publishedAt":1760000000000,"audioFile":{"ino":"33","duration":20,"metadata":{"ext":".wav"}}}]}}"""
                "/api/me" -> """{"id":"u","mediaProgress":[{"libraryItemId":"show1","episodeId":"episode1","currentTime":5,"lastUpdate":2000}]}"""
                else -> return MockResponse().setResponseCode(404)
            }
            return MockResponse().setHeader("Content-Type", "application/json").setBody(json)
        }
    }

    @Test fun booksAndShowsHaveTheirOwnPlacesResumeAndCanBeFinishedFromTheCar() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (context.applicationContext as AuroraApplication).container
        val settings = container.settingsStore
        val previous = runBlocking { settings.exportPrefs() }
        val oldSession = runBlocking { settings.session.first() }
        val fixture = PrecisionPlaybackDeviceTest()
        val server = MockWebServer()
        var session: Session? = null
        try {
            fixture.keepTargetForegroundForAudioFocus()
            server.dispatcher = shelf(fixture.tone(44_100, 20).readBytes())
            server.start()
            val shelves = Session(server.url("/").toString(), "auto-${UUID.randomUUID()}", "", "test-key", ServerType.AUDIOBOOKSHELF).also { session = it }
            runBlocking {
                settings.setUnifiedLibrary(false)
                settings.setOfflineMode(false)
                container.applySession(shelves)
            }
            fixture.withProcessingFixture(0) { player, _ ->
                val ready = CompletableFuture<Unit>()
                // a car says how many tabs it has room for when it asks for the root
                val hints = Bundle().apply { putInt("androidx.media.MediaBrowserCompat.Extras.KEY_ROOT_CHILDREN_LIMIT", 4) }
                val browser = fixture.main {
                    MediaBrowser(context, ComponentName(context, PlaybackService::class.java), object : MediaBrowser.ConnectionCallback() {
                        override fun onConnected() { ready.complete(Unit) }
                        override fun onConnectionFailed() { ready.completeExceptionally(AssertionError("Car browser connection failed")) }
                    }, hints).also { it.connect() }
                }
                fun rows(id: String): List<MediaBrowser.MediaItem> {
                    val rows = CompletableFuture<List<MediaBrowser.MediaItem>>()
                    fixture.main { browser.subscribe(id, object : MediaBrowser.SubscriptionCallback() {
                        override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) { rows.complete(children) }
                        override fun onError(parentId: String) { rows.completeExceptionally(AssertionError("$id unavailable")) }
                    }) }
                    return rows.get(12, TimeUnit.SECONDS).also { fixture.main { browser.unsubscribe(id) } }
                }
                try {
                    ready.get(12, TimeUnit.SECONDS)
                    val tabs = rows(fixture.main { browser.root })
                    assertEquals(listOf(R.string.spoken_audiobooks, R.string.text_podcasts_fd52b4, R.string.text_downloads_a862c2, R.string.text_more_4bab2d)
                        .map { appString(it) }, tabs.map { it.description.title })
                    tabs.forEach { tab ->
                        val icon = requireNotNull(tab.description.iconUri) { "${tab.description.title} has no icon" }
                        val res = context.packageManager.getResourcesForApplication(requireNotNull(icon.authority))
                        val drawable = res.getDrawable(res.getIdentifier(icon.lastPathSegment, icon.pathSegments.first(), icon.authority), null)
                        assertTrue("$icon draws", drawable.intrinsicWidth > 0)
                    }
                    assertEquals(listOf(R.string.text_radio_b11bf1, R.string.text_liked_songs_58c3a9, R.string.text_playlists_77b69f).map { appString(it) },
                        rows(requireNotNull(tabs.last().mediaId)).map { it.description.title })

                    val controller = fixture.main { MediaController(context, browser.sessionToken) }
                    val controls = controller.transportControls
                    val episode = rows(requireNotNull(rows(requireNotNull(tabs[1].mediaId)).single().mediaId)).single()
                    assertEquals("Act One", episode.description.title)
                    assertEquals(1, requireNotNull(episode.description.extras).getInt("android.media.extra.PLAYBACK_STATUS"))
                    fixture.main { controls.playFromMediaId(episode.mediaId, null) }
                    fixture.await("the episode goes on where it was left", player) {
                        fixture.main { player.isPlaying && player.mediaMetadata.title == "Act One" && player.currentPosition >= 5_000 }
                    }

                    val book = rows(requireNotNull(tabs[0].mediaId)).single()
                    assertTrue("a book plays instead of listing its files", book.isPlayable && !book.isBrowsable)
                    fixture.main { controls.playFromMediaId(book.mediaId, null) }
                    fixture.await("the book goes on in its second file", player) {
                        fixture.main { player.isPlaying && player.currentMediaItemIndex == 1 && player.currentPosition in 3_000..12_000 }
                    }
                    fun actions() = fixture.main { controller.playbackState?.customActions.orEmpty().map { it.action } }
                    fixture.await("skip and finish buttons") {
                        actions() == listOf(PlaybackService.CMD_SKIP_BACK, PlaybackService.CMD_SKIP_FORWARD, PlaybackService.CMD_FINISH_SPOKEN)
                    }
                    val before = fixture.main { player.currentPosition }
                    fixture.main { controls.sendCustomAction(PlaybackService.CMD_SKIP_BACK, null) }
                    fixture.await("skipped back", player) { fixture.main { player.currentPosition < before } }
                    fixture.main { controls.sendCustomAction(PlaybackService.CMD_FINISH_SPOKEN, null) }
                    fixture.await("the finished book waits at its start", player) {
                        fixture.main { !player.playWhenReady && player.currentMediaItemIndex == 0 && player.currentPosition == 0L }
                    }
                    Thread.sleep(1_500)
                    val saved = requests.filter { it.startsWith("/api/me/progress/book1 ") }
                    assertTrue("$saved", saved.last().contains("\"isFinished\":true"))
                } finally { fixture.main { browser.disconnect() } }
            }
        } finally {
            fixture.removeFixturesAndFinishActivity()
            runBlocking {
                if (oldSession == null) container.signOut() else container.applySession(oldSession)
                session?.let { settings.removeSavedSession(it) }
                settings.restoreBackupPrefs(previous).getOrThrow()
            }
            server.shutdown()
        }
    }
}
