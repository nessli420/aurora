package com.aurora.music.ui

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.MainActivity
import com.aurora.music.data.UiPrefs
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.ui.screens.library.AlphabetRail
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.viewmodel.LibraryUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryListDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun withActivity(block: (MainActivity) -> Unit) {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try { block(activity) } finally { instrumentation.runOnMainSync { activity.finish() } }
    }

    private fun await(what: String, reached: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (true) {
            var done = false
            instrumentation.runOnMainSync { done = reached() }
            if (done) return
            if (SystemClock.uptimeMillis() > deadline) throw AssertionError("Never saw $what")
            SystemClock.sleep(32)
        }
    }

    private fun nodes(activity: MainActivity): List<SemanticsNode> = (activity.window.decorView as ViewGroup).descendants
        .filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }.toList()

    private fun shows(activity: MainActivity, text: String): Boolean = nodes(activity).any { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } && node.boundsInWindow.height > 0f
    }

    @Test fun theLetterRailJumpsWithTheLatestList() = withActivity { activity ->
        val jumps = mutableListOf<String>()
        val list = mutableStateOf("albums")
        var bounds = Rect.Zero
        fun tap(fraction: Float) = instrumentation.runOnMainSync {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now + action * 16L, action, bounds.center.x, bounds.top + bounds.height * fraction, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { activity.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        instrumentation.runOnMainSync {
            activity.setContent {
                val current = list.value
                Box(Modifier.padding(top = 96.dp).height(486.dp).onGloballyPositioned { bounds = it.boundsInWindow() }) {
                    AlphabetRail(onJump = { jumps += "$current:$it" }, modifier = Modifier.fillMaxHeight())
                }
            }
        }
        await("the rail") { bounds.height > 0f }
        tap(.01f)
        await("the first jump") { jumps.size == 1 }
        instrumentation.runOnMainSync { list.value = "artists" }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(100)
        tap(12.5f / 27)
        await("the second jump") { jumps.size == 2 }
        assertEquals(listOf("albums:A", "artists:M"), jumps)
    }

    @Test fun everyTabAndOrderStartsAtItsOwnTop() = withActivity { activity ->
        val state = mutableStateOf(LibraryUiState(filter = LibraryFilter.ALBUMS, sort = LibrarySort.ALPHABETICAL, layout = LibraryLayout.GRID, loading = false,
            albums = (10..69).map { Album("a$it", "Album $it", "Someone", "", 1950 + it, 12) },
            artists = (10..69).map { Artist("r$it", "Artist $it", "", 0) }))
        instrumentation.runOnMainSync {
            activity.setContent {
                AuroraTheme(UiPrefs()) {
                    LibraryScreen(contentPadding = PaddingValues(), state = state.value, username = "Mara", likedIds = emptySet(), currentSongId = "", isPlaying = false,
                        onFilter = {}, onSort = {}, onToggleLayout = {}, onOpenDrawer = {}, onPlayAll = { _, _ -> }, onAddToQueue = {}, onPlayNext = {},
                        onToggleLike = {}, onOpenDetail = { _, _ -> }, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onOpenSearch = {},
                        onCreatePlaylist = { _, _, _ -> true }, onCreateSmart = {}, onEditSmart = {}, onDeleteSmart = {}, onImportM3u = {},
                        onExportPlaylist = { _, _, _ -> }, onOpenFolders = {}, onPlayCollection = { _, _ -> }, onShuffleCollection = { _, _ -> },
                        onQueueCollection = { _, _ -> }, onToggleLikeKind = { _, _ -> }, onDeletePlaylist = {})
                }
            }
        }
        await("the first album") { shows(activity, "Album 10") }
        instrumentation.runOnMainSync { state.value = state.value.copy(sort = LibrarySort.RECENT) }
        await("the newest album") { shows(activity, "Album 69") }
        instrumentation.runOnMainSync {
            // the row of filters scrolls sideways
            val grid = nodes(activity).first { SemanticsActions.ScrollToIndex in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config &&
                it.config.getOrNull(SemanticsProperties.CollectionInfo)?.columnCount != 1 }
            grid.config[SemanticsActions.ScrollToIndex].action!!.invoke(50)
        }
        await("an old album") { shows(activity, "Album 19") }
        instrumentation.runOnMainSync { state.value = state.value.copy(filter = LibraryFilter.ARTISTS, sort = LibrarySort.ALPHABETICAL) }
        await("the first artist") { shows(activity, "Artist 10") }
    }
}
