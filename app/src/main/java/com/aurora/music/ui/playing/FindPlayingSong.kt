package com.aurora.music.ui.playing

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.savedstate.read
import com.aurora.music.R
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.SongFocus
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.navigation.Routes
import kotlinx.coroutines.delay

internal class FindPlayingSong(val label: Int, val open: () -> Unit)
internal val LocalFindPlayingSong = staticCompositionLocalOf<FindPlayingSong?> { null }

@Composable
internal fun rememberFindPlayingSong(
    origin: String?, available: Boolean, hasQueue: Boolean, onOpen: (Pair<String, String>?) -> Unit,
): FindPlayingSong? {
    val open by rememberUpdatedState(onOpen)
    return remember(origin, available, hasQueue) {
        val collection = QueueOrigin.collection(origin)
        if (!available || (collection == null && !hasQueue)) return@remember null
        val label = when (collection?.first) {
            null -> R.string.text_view_queue_827a90
            "playlist", "liked", "smart", com.aurora.music.foryou.MIX_KIND -> R.string.find_show_in_playlist
            else -> R.string.find_show_in_collection
        }
        FindPlayingSong(label) { open(collection) }
    }
}

internal fun NavHostController.showSongIn(kind: String, id: String, focus: SongFocus, fromExpandedPlayer: Boolean) {
    val entry = currentBackStackEntry
    val sameDetail = entry?.destination?.route == Routes.DETAIL && entry.arguments?.read {
        getStringOrNull("kind") == kind && getStringOrNull("id") == id
    } == true
    navigate(if (kind == "folder") Routes.folders(id) else Routes.detail(kind, id)) {
        if (sameDetail && !fromExpandedPlayer) popUpTo(Routes.DETAIL) { inclusive = true }
    }
    currentBackStackEntry?.savedStateHandle?.apply {
        set("focusSongId", focus.id)
        set("focusOccurrence", focus.occurrence)
    }
}

internal fun NavBackStackEntry.songFocus(): SongFocus? =
    savedStateHandle.get<String>("focusSongId")?.let { SongFocus(it, savedStateHandle.get<Int>("focusOccurrence") ?: 0) }

@Composable
internal fun FindPlayingSongMenuItem(dismiss: () -> Unit) {
    val action = LocalFindPlayingSong.current ?: return
    DropdownMenuItem(
        text = { Text(appString(action.label)) },
        leadingIcon = { Icon(Icons.Filled.MyLocation, null) },
        onClick = { dismiss(); action.open() },
    )
}

@Composable
internal fun PlaybackArtworkMenu(songId: String, onExpand: () -> Unit, cover: @Composable () -> Unit) {
    if (LocalFindPlayingSong.current == null) {
        cover()
        return
    }
    var open by remember(songId) { mutableStateOf(false) }
    Box(Modifier.combinedClickable(
        onClickLabel = appString(R.string.tablet_open_now_playing), onClick = onExpand,
        onLongClickLabel = appString(R.string.text_more_4bab2d), onLongClick = { open = true },
    ).pointerInput(songId) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    open = true
                }
            }
        }
    }) {
        cover()
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            FindPlayingSongMenuItem { open = false }
        }
    }
}

/** Song items have contiguous integer keys; headers and footers use other keys. */
private suspend fun LazyListState.scrollToSong(ordinal: Int) {
    // Start near the row, then use a measured song to account for the actual headers at this width.
    var probe = ordinal
    while (true) {
        scrollToItem(probe)
        val layout = layoutInfo
        val anchor = layout.visibleItemsInfo.firstOrNull { it.key is Int }
        if (anchor != null) {
            scrollToItem(anchor.index + ordinal - (anchor.key as Int))
            return
        }
        val next = (layout.visibleItemsInfo.lastOrNull()?.index ?: return) + 1
        if (next <= probe || next >= layout.totalItemsCount) return
        probe = next
    }
}

@Composable
internal fun highlightedSong(
    focus: SongFocus?,
    tracks: List<Song>,
    listState: LazyListState,
    loadingMore: Boolean = false,
    canLoadMore: Boolean = false,
    loadMore: () -> Unit = {},
    onMissing: () -> Unit,
    groupedPreview: Int = 1,
): Int {
    if (focus == null) return -1
    var handled by rememberSaveable(focus.id, focus.occurrence) { mutableStateOf(false) }
    var highlighted by remember(focus) { mutableIntStateOf(-1) }
    LaunchedEffect(focus, tracks, loadingMore, canLoadMore) {
        if (handled) return@LaunchedEffect
        val index = focus.indexIn(tracks)
        if (index < 0 && canLoadMore) {
            if (!loadingMore) loadMore()
            return@LaunchedEffect
        }
        if (index < 0) onMissing() else {
            listState.scrollToSong((index - groupedPreview + 1).coerceAtLeast(0))
            highlighted = index
        }
        handled = true
    }
    LaunchedEffect(highlighted) {
        if (highlighted >= 0) {
            delay(3000)
            highlighted = -1
        }
    }
    return highlighted
}
