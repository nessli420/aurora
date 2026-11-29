package com.aurora.music.data

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlaylistAutoDownloadDeviceTest {
    @Test fun foregroundPlaylistEditsAndScheduledRemoteEditsDownloadWithoutOpeningThePlaylist() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AuroraApplication
        val container = app.container
        val store = container.settingsStore
        val previousSession = store.session.first()
        val previousOffline = store.offlineMode.first()
        val previousMobile = store.mobileDataDownloads.first()
        val previousUnified = store.unifiedLibrary.first()
        val playlist = "playlist-${UUID.randomUUID()}"
        val first = "$playlist-first"
        val added = "$playlist-added"
        val external = "$playlist-external"
        val tracks = CopyOnWriteArrayList(listOf(first))
        val streams = CopyOnWriteArrayList<String>()
        val requestedPlaylist = CountDownLatch(1)
        val externalTransfer = CountDownLatch(1)
        val finishTransfer = CountDownLatch(1)
        val scheduler = requireNotNull(app.getSystemService(JobScheduler::class.java))
        suspend fun awaitSchedule(network: Int?) = withTimeout(10_000) {
            while (scheduler.getPendingJob(PlaylistDownloadJob.ID)?.networkType != network) delay(25)
        }

        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = requireNotNull(request.requestUrl)
                    val data = when (url.pathSegments.last()) {
                        "getPlaylist.view" -> {
                            requestedPlaylist.countDown()
                            val entries = tracks.joinToString(",") { """{"id":"$it","title":"$it","suffix":"mp3"}""" }
                            ""","playlist":{"id":"$playlist","name":"Device test","songCount":${tracks.size},"entry":[$entries]}"""
                        }
                        "updatePlaylist.view" -> {
                            tracks.addAll(url.queryParameterValues("songIdToAdd").filterNotNull())
                            ""
                        }
                        "stream.view" -> {
                            val id = requireNotNull(url.queryParameter("id"))
                            streams.add(id)
                            if (id == external) {
                                externalTransfer.countDown()
                                check(finishTransfer.await(20, TimeUnit.SECONDS))
                            }
                            return MockResponse().setBody("audio-$id")
                        }
                        else -> ""
                    }
                    return MockResponse().setBody("""{"subsonic-response":{"status":"ok"$data}}""")
                }
            }
            val session = Session(server.url("/").toString(), "playlist-test", "salt", "token")
            var activity: Activity? = null
            try {
                store.setUnifiedLibrary(false)
                store.setMobileDataDownloads(true)
                store.setOfflineMode(true)
                container.applySession(session)
                withTimeout(10_000) { container.offline.first { it } }
                activity = instrumentation.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                store.setPlaylistAutoDownload(session.accountKey(), playlist, true)
                awaitSchedule(null)
                assertFalse("Playlist fetched while offline", requestedPlaylist.await(500, TimeUnit.MILLISECONDS))

                store.setOfflineMode(false)
                awaitSchedule(JobInfo.NETWORK_TYPE_ANY)
                val manager = container.downloadManager
                withTimeout(20_000) { manager.downloads.first { first in it } }
                assertTrue(container.repository.addToPlaylist(playlist, listOf(added)))
                withTimeout(20_000) { manager.downloads.first { added in it } }
                instrumentation.runOnMainSync { activity?.finish() }
                withTimeout(10_000) { while (app.hasVisibleActivity) delay(25) }
                activity = null
                // A background process observes edits only during the scheduled job.
                tracks.add(external)
                container.playlistAutoDownloads.refresh()
                assertFalse("Downloaded outside a scheduled job", externalTransfer.await(500, TimeUnit.MILLISECONDS))
                val job = "${app.packageName} ${PlaylistDownloadJob.ID}"
                val result = shell("cmd jobscheduler run -f $job")
                assertTrue("Scheduled job did not fetch the external track: $result", externalTransfer.await(15, TimeUnit.SECONDS))
                assertTrue("Job finished before the transfer", "active" in shell("cmd jobscheduler get-job-state $job"))
                finishTransfer.countDown()
                val downloads = withTimeout(20_000) { manager.downloads.first { external in it } }
                store.setMobileDataDownloads(false)
                awaitSchedule(JobInfo.NETWORK_TYPE_UNMETERED)
                store.setPlaylistAutoDownload(session.accountKey(), playlist, false)
                awaitSchedule(null)

                assertEquals(listOf(first, added, external), streams.toList())
                assertEquals("audio-$first", File(downloads.getValue(first).audioPath).readText())
                assertEquals("audio-$added", File(downloads.getValue(added).audioPath).readText())
                assertEquals("audio-$external", File(downloads.getValue(external).audioPath).readText())
                assertEquals(listOf(first, added, external), manager.collections.value.single { it.id == playlist }.trackIds)
            } finally {
                instrumentation.runOnMainSync { activity?.finish() }
                finishTransfer.countDown()
                store.setPlaylistAutoDownload(session.accountKey(), playlist, false)
                container.downloadManager.removeCollection(playlist)
                container.downloadManager.removeDownloads(listOf(first, added, external))
                if (previousSession == null) container.signOut() else container.applySession(previousSession)
                store.removeSavedSession(session)
                store.setUnifiedLibrary(previousUnified)
                store.setMobileDataDownloads(previousMobile)
                store.setOfflineMode(previousOffline)
            }
        }
    }

    private fun shell(command: String): String {
        val result = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText() }
    }
}
