package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.localization.appString
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.viewmodel.DetailUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class DetailMenuDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val calls = CopyOnWriteArrayList<String>()
    private val menu = appString(R.string.text_more_4bab2d)
    private val delete = appString(R.string.text_delete_playlist_b55b18)

    @Test fun aPlaylistIsOnlyDeletedOnceTheListenerSaysSo() = withPlaylist {
        click(menu)
        click(delete)
        node(appString(R.string.text_delete_137cdc, "Road trip"))
        assertEquals(emptyList<String>(), calls.toList())
        click(appString(R.string.text_cancel_77dfd2))
        click(menu)
        assertEquals(emptyList<String>(), calls.toList())
        click(delete)
        click(appString(R.string.text_delete_f6fdbe))
        awaitCalls("delete")
    }

    @Test fun addAllToQueueAsksForTheWholePlaylistOnce() = withPlaylist {
        click(menu)
        click(appString(R.string.text_add_all_to_queue_6cb104))
        awaitCalls("queue ${TrackSortOrder()}")
    }

    private fun withPlaylist(test: () -> Unit) {
        val songs = List(12) { Song("song-$it", "Song $it", "Artist", "Album", "", 180) }
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    DetailScreen(
                        contentPadding = PaddingValues(),
                        state = DetailUiState(loading = false, data = DetailData(DetailInfo("Road trip", "", "", 0xFF28D572, false, 300, "Playlist"), songs)),
                        likedIds = emptySet(), currentSongId = "", isPlaying = false, onBack = {},
                        onPlayAll = { _, _ -> }, onShufflePlay = {},
                        onAddToQueue = { calls += "song" }, onAddAllToQueue = { calls += "queue $it" },
                        onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                        itemKind = "playlist", isItemLiked = false, onToggleItemLike = {},
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                        autoDownload = null, onAutoDownloadChange = {},
                        onEditPlaylist = { _, _ -> true }, onDeletePlaylist = { calls += "delete" },
                    )
                }
            }
            test()
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun awaitCalls(vararg expected: String) {
        val end = SystemClock.uptimeMillis() + 5_000
        while (calls.isEmpty() && SystemClock.uptimeMillis() < end) SystemClock.sleep(30)
        instrumentation.waitForIdleSync()
        assertEquals(expected.toList(), calls.toList())
    }

    private fun click(label: String) {
        var button = node(label)
        while (!button.isClickable) button = requireNotNull(button.parent)
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun node(label: String): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) node
            else (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::find) }
        val end = SystemClock.uptimeMillis() + 8_000
        do {
            instrumentation.uiAutomation.rootInActiveWindow?.let(::find)?.let { return it }
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < end)
        error("Could not find '$label' on screen")
    }
}
