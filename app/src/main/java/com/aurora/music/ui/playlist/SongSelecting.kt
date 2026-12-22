package com.aurora.music.ui.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.aurora.music.R
import com.aurora.music.data.SongSelection
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.LocalHiddenSongs

/** One tracklist on screen whose songs can be picked; [remove] is set where they can be taken out again. */
@Stable
internal class SelectableSongs {
    var songs by mutableStateOf<List<Song>>(emptyList())
    var remove by mutableStateOf<((List<Song>) -> Unit)?>(null)
}

/** The songs being picked. One list at a time: a pick in another one starts over there. */
@Stable
internal class SongSelecting {
    private val lists = mutableStateListOf<SelectableSongs>()
    var list by mutableStateOf<SelectableSongs?>(null)
        private set
    var picks by mutableStateOf(SongSelection.NONE)
        private set

    val active: Boolean get() = !picks.isEmpty
    val coversAll: Boolean get() = list?.let { picks.coversAll(it.songs) } == true
    val songs: List<Song> get() = picks.inOrder(list?.songs.orEmpty())

    fun picked(from: SelectableSongs, id: String) = list === from && id in picks

    fun toggle(from: SelectableSongs, song: Song) = update(from) { it.toggle(song) }

    fun stretchTo(from: SelectableSongs, song: Song) = update(from) { it.stretchTo(song, from.songs) }

    fun toggleAll() {
        val from = list ?: return
        update(from) { if (it.coversAll(from.songs)) SongSelection.NONE else it.withAll(from.songs) }
    }

    /** Picks everything in the list in use, or in the one opened last. */
    fun selectAll() {
        val from = list ?: lists.lastOrNull() ?: return
        update(from) { it.withAll(from.songs) }
    }

    fun clear() {
        list = null
        picks = SongSelection.NONE
    }

    fun show(shown: SelectableSongs) { lists += shown }

    fun leave(left: SelectableSongs) {
        lists -= left
        if (list === left) clear()
    }

    private fun update(from: SelectableSongs, change: (SongSelection) -> SongSelection) {
        picks = change(if (list === from) picks else SongSelection.NONE)
        list = from.takeUnless { picks.isEmpty }
    }
}

internal val LocalSongSelecting = staticCompositionLocalOf<SongSelecting?> { null }
internal val LocalSelectableSongs = compositionLocalOf<SelectableSongs?> { null }

@Composable
internal fun rememberSelectableSongs(songs: List<Song>, listKey: String = "", remove: ((List<Song>) -> Unit)? = null): SelectableSongs? {
    val selecting = LocalSongSelecting.current ?: return null
    val hidden = LocalHiddenSongs.current
    val list = remember(selecting, listKey) { SelectableSongs() }
    // hidden songs can't be tapped, so selecting everything leaves them alone too
    val visible = remember(songs, hidden) { hidden.visible(songs) }
    SideEffect { list.songs = visible; list.remove = remove }
    DisposableEffect(list) {
        selecting.show(list)
        onDispose { selecting.leave(list) }
    }
    return list
}

@Composable
internal fun SongPicking(songs: List<Song>, listKey: String = "", remove: ((List<Song>) -> Unit)? = null, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalSelectableSongs provides rememberSelectableSongs(songs, listKey, remove), content = content)

/** What a row needs to take part; it changes only with its own state, so the rest of the list stays put. */
@Stable
internal class RowPick(private val selecting: SongSelecting, private val list: SelectableSongs, private val song: Song) {
    val active by derivedStateOf { selecting.active && selecting.list === list }
    val picked by derivedStateOf { selecting.picked(list, song.id) }
    fun toggle() = selecting.toggle(list, song)
    fun stretch() = selecting.stretchTo(list, song)
}

@Composable
internal fun rememberRowPick(song: Song, list: SelectableSongs?): RowPick? {
    val selecting = LocalSongSelecting.current
    if (selecting == null || list == null) return null
    // a playlist can have the same song in two rows, and a range goes by the row
    return remember(selecting, list, song, System.identityHashCode(song)) { RowPick(selecting, list, song) }
}

/** Fills a picked row and tells a screen reader about it. */
@Composable
internal fun Modifier.pickedRow(pick: RowPick?): Modifier {
    if (pick?.active != true) return this
    val picked = pick.picked
    val fill = if (picked) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) else Modifier
    return this.then(fill).semantics { selected = picked }
}

@Composable
internal fun PickMark(picked: Boolean, modifier: Modifier = Modifier) = Icon(
    if (picked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null, modifier,
    tint = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
)

/** The click of a plain row: it plays, or picks once picking; a hold, ctrl or shift starts that. */
@Composable
internal fun Modifier.pickClick(pick: RowPick?, onClick: () -> Unit): Modifier {
    if (pick == null) return clickable(onClick = onClick)
    val held = remember { arrayOfNulls<PointerKeyboardModifiers>(1) }
    return pickedRow(pick).pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).let { if (it.type == PointerEventType.Press) held[0] = it.keyboardModifiers }
        }
    }.combinedClickable(
        onLongClickLabel = appString(R.string.selection_start),
        onLongClick = { if (pick.active) pick.stretch() else pick.toggle() },
        onClick = {
            val keys = held[0].also { held[0] = null }
            when {
                keys?.isShiftPressed == true -> pick.stretch()
                pick.active || keys?.isCtrlPressed == true || keys?.isMetaPressed == true -> pick.toggle()
                else -> onClick()
            }
        },
    )
}
