package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.*
import com.aurora.music.localization.appString
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import com.aurora.music.ui.offline.PlaylistOfflineDialog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlaylistOfflineDeviceTest {
    @Test fun likedSongsDownloadCanBeStoppedAfterReopeningAndRetried() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.cacheDir, "offline-test-${UUID.randomUUID()}").apply { mkdirs() }
        val session = Session("https://offline.example", "listener", "", "token")
        val identity = PlaybackSourceIdentity.fromSession(session, "")
        val source = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, _ ->
            when (method.name) {
                "getSession" -> session
                "playbackSourceIdentity" -> identity
                "streamUrl" -> "" // The device-only fixture track has no remote fallback.
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
        val copied = CopyOnWriteArrayList<String>()
        val started = CountDownLatch(1)
        val releaseFirstCopy = CountDownLatch(1)
        val manager = DownloadManager(File(dir, "downloads"), ::androidFileUri, context::openUri,
            currentServerIdProvider = { session.server }, playbackSourceProvider = { identity },
            copyCached = { url, file, _ ->
                copied += url
                if (copied.size == 1) {
                    started.countDown()
                    check(releaseFirstCopy.await(30, TimeUnit.SECONDS))
                }
                file.writeText("download")
            })
        val local = File(dir, "ready.mp3").apply { writeText("local") }
        val songs = listOf(
            Song("local", "Saved song", "Artist", "", "", 10, streamUrl = androidFileUri(local.path)),
            Song("missing", "Song to save", "Artist", "", "", 10, streamUrl = "aurora-cache://missing", playbackSource = identity),
        )
        var detail by mutableStateOf(DetailData(DetailInfo("Liked Songs", "", "", 0, false, 2, "Liked Songs"), songs))
        var offline by mutableStateOf(false)
        var networkAllowed by mutableStateOf(false)
        val repository = MusicRepository({ source.takeUnless { offline } }, manager, offlineProvider = { offline })
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        fun node(label: String): AccessibilityNodeInfo {
            fun find(item: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (item.text?.contains(label) == true) return item
                return (0 until item.childCount).firstNotNullOfOrNull { item.getChild(it)?.let(::find) }
            }
            val end = SystemClock.uptimeMillis() + 8000
            do {
                instrumentation.uiAutomation.rootInActiveWindow?.let(::find)?.let { return it }
                SystemClock.sleep(50)
            } while (SystemClock.uptimeMillis() < end)
            error("Missing '$label' in the active window")
        }
        fun click(label: String) {
            var button = node(label)
            while (!button.isClickable) button = requireNotNull(button.parent)
            assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    var open by remember { mutableStateOf(false) }
                    if (open) PlaylistOfflineDialog(repository, "liked", "all", detail, session.accountKey(),
                        allowDownload = !offline && networkAllowed, offlineMode = offline) { open = false }
                    else TextButton(onClick = { open = true }) { Text("Open checklist") }
                }
            }
            click("Open checklist")
            node(appString(R.string.playlist_offline_count, 1, 2))
            node(songs.last().title)
            val limited = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            assertFalse(limited.findAccessibilityNodeInfosByText(appString(R.string.playlist_offline_download_missing)).any { it.isVisibleToUser })
            instrumentation.runOnMainSync { networkAllowed = true }
            click(appString(R.string.playlist_offline_download_missing))
            assertTrue("First transfer started", started.await(5, TimeUnit.SECONDS))
            click(appString(R.string.text_close_bbfa77))
            click("Open checklist")
            click(appString(R.string.playlist_offline_stop))
            releaseFirstCopy.countDown()
            node(appString(R.string.playlist_offline_count, 1, 2))
            click(appString(R.string.playlist_offline_download_missing))
            node(appString(R.string.playlist_offline_count, 2, 2))
            click(appString(R.string.text_close_bbfa77))
            node("Open checklist")
            assertEquals(listOf(songs.last().streamUrl, songs.last().streamUrl), copied)
            instrumentation.runOnMainSync { offline = true }
            val saved = runBlocking { requireNotNull(repository.detail("liked", "all")) }
            assertEquals(listOf(songs.last().id), saved.tracks.map { it.id })
            instrumentation.runOnMainSync { detail = saved }
            click("Open checklist")
            node(appString(R.string.playlist_offline_device_count, 1))
            node(appString(R.string.playlist_offline_liked_go_online))
            val dialog = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            assertFalse(dialog.findAccessibilityNodeInfosByText(appString(R.string.playlist_offline_count, 1, 1)).any { it.isVisibleToUser })
            click(appString(R.string.text_close_bbfa77))
        } finally {
            releaseFirstCopy.countDown()
            instrumentation.runOnMainSync {
                activity.setContentView(android.view.View(activity))
                activity.finish()
            }
            dir.deleteRecursively()
        }
    }
}
