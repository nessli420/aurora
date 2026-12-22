package com.aurora.music.ui

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.PlaylistFolderEntry
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.appString
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Playlist
import com.aurora.music.ui.screens.library.FolderEdits
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.viewmodel.LibraryUiState
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryPlacesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val liked = appString(R.string.text_liked_songs_58c3a9)

    @Test fun theListIsWhereItWasAfterAFolderOrAnotherTab() {
        val lists = List(60) { Playlist("l$it", "List ${it + 100}", "", "", 3) }
        val trips = PlaylistFolder("f", "Road trips", lists.take(5).map { PlaylistFolderEntry.Item(it.id) })
        val state = mutableStateOf(LibraryUiState(filter = LibraryFilter.PLAYLISTS, sort = LibrarySort.ALPHABETICAL, loading = false, playlists = lists,
            playlistFolders = PlaylistFolder("", "", listOf(PlaylistFolderEntry.Folder(trips)) + lists.drop(5).map { PlaylistFolderEntry.Item(it.id) })))
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    AuroraTheme(UiPrefs()) {
                        LibraryScreen(
                            contentPadding = PaddingValues(), state = state.value, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                            onFilter = {}, onSort = {}, onToggleLayout = {}, onOpenDrawer = {}, onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {},
                            onToggleLike = {}, onOpenDetail = { _, _ -> }, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {},
                            onCreatePlaylist = { _, _, _ -> true }, onCreateSmart = {}, onEditSmart = {}, onDeleteSmart = {}, onImportM3u = {},
                            onExportPlaylist = { _, _, _ -> }, onOpenFolders = {}, onPlayCollection = { _, _ -> }, onShuffleCollection = { _, _ -> },
                            onQueueCollection = { _, _ -> }, onToggleLikeKind = { _, _ -> }, onDeletePlaylist = {},
                            folderEdits = FolderEdits({ _, _ -> true }, { _, _ -> true }, { true }, { _, _ -> true }),
                        )
                    }
                }
            }
            await("the top of the list") { shown(liked) != null }
            // the folder comes after every list
            repeat(60) { if (shown("Road trips") == null) scrollDown() }
            click("Road trips")
            await("the lists in the folder") { shown("List 100") != null }
            click(appString(R.string.text_back_b52b36))
            await("the folder where it was") { shown("List 100") == null && shown("Road trips") != null }
            for (other in listOf(LibraryFilter.ALBUMS, LibraryFilter.ARTISTS)) {
                instrumentation.runOnMainSync { state.value = state.value.copy(filter = other) }
                await("another tab") { shown("Road trips") == null }
                instrumentation.runOnMainSync { state.value = state.value.copy(filter = LibraryFilter.PLAYLISTS) }
                await("the folder where it was after $other") { shown("Road trips") != null }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun await(what: String, reached: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (!reached()) {
            assertTrue("Never saw $what", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(50)
        }
    }

    private fun all(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isVisibleToUser) found += node
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
        return found
    }

    private fun shown(label: String) = all().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }

    // the list may still be moving
    private fun click(label: String) = await("'$label' to press") {
        var button = shown(label)
        while (button != null && !button.isClickable) button = button.parent
        button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    // another step before the list has moved would only take the place of this one
    private fun scrollDown() {
        val before = texts()
        val list = all().filter { it.isScrollable }.maxBy { Rect().also(it::getBoundsInScreen).height() }
        list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        val end = SystemClock.uptimeMillis() + 2_000
        while (texts() == before && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        instrumentation.uiAutomation.waitForIdle(250, 5_000)
    }

    private fun texts() = all().mapNotNull { it.text?.toString() }
}
