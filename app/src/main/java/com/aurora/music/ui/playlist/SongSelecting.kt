package com.aurora.music.ui.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.data.SongSelection
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.LocalHiddenSongs
import kotlinx.coroutines.CancellationException

/** One tracklist on screen whose songs can be picked; [remove] is set where they can be taken out again. */
@Stable
internal class SelectableSongs {
    var songs by mutableStateOf<List<Song>>(emptyList())
    /** Everything the page has, also what a search in it hides. */
    var all by mutableStateOf<List<Song>>(emptyList())
    /** Reads the whole list; set while the page only has the first part of a long one. */
    var fetchAll by mutableStateOf<(suspend () -> List<Song>)?>(null)
    var remove by mutableStateOf<((songs: List<Song>, done: (PlaylistWrite) -> Unit) -> Unit)?>(null)
}

/** The songs being picked. One list at a time: a pick in another one starts over there. */
@Stable
internal class SongSelecting {
    private val lists = mutableStateListOf<SelectableSongs>()
    var list by mutableStateOf<SelectableSongs?>(null)
        private set
    var picks by mutableStateOf(SongSelection.NONE)
        private set

    /** The songs a long list had on the page when all of it was asked for, while the rest is on its way. */
    var fetching by mutableStateOf<Set<String>?>(null)
        private set
    // that list in full, once it was read
    private var whole by mutableStateOf<List<Song>?>(null)
    var onFetchFailed: () -> Unit = {}

    val active: Boolean get() = !picks.isEmpty
    val coversAll: Boolean get() = list?.let { from ->
        picks.coversAll(from.songs) && (from.fetchAll == null || whole?.let(picks::coversAll) == true)
    } == true
    val songs: List<Song> get() = picks.inOrder(list?.songs.orEmpty())
    /** How many entries of the list these are; a playlist can have a song more than once. */
    val entries: Int get() = maxOf(picks.size, (whole ?: list?.all.orEmpty()).count { it.id in picks })

    fun picked(from: SelectableSongs, id: String) = list === from && id in picks

    fun toggle(from: SelectableSongs, song: Song) = update(from) { it.toggle(song) }

    fun stretchTo(from: SelectableSongs, song: Song) = update(from) { it.stretchTo(song, from.songs) }

    /** Picks songs of [from] again that couldn't be taken out, unless its page is gone or others are being picked by now. */
    fun pickAgain(from: SelectableSongs, songs: List<Song>) {
        if (!active && from in lists) update(from) { it.withAll(songs) }
    }

    fun toggleAll() {
        when {
            // a second tap keeps what is there
            fetching != null -> fetching = null
            coversAll -> clear()
            else -> selectAll()
        }
    }

    /** Picks everything in the list in use, or in the one opened last. */
    fun selectAll() {
        val from = list ?: lists.lastOrNull() ?: return
        update(from) { it.withAll(from.songs) }
        if (active && from.fetchAll != null) fetching = from.songs.mapTo(HashSet()) { it.id }
    }

    /** Picks what the page hasn't loaded yet; a song dropped while that is on its way stays dropped. */
    suspend fun fetchRest(from: SelectableSongs) {
        val had = fetching ?: return
        val read = try { from.fetchAll?.invoke() ?: from.songs } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        // ended or stopped in the meantime
        if (fetching != had) return
        fetching = null
        if (read == null) return onFetchFailed()
        whole = read
        update(from) { it.withAll(read.filter { song -> song.id !in had }) }
    }

    fun clear() {
        list = null
        fetching = null
        whole = null
        picks = SongSelection.NONE
    }

    fun show(shown: SelectableSongs) { lists += shown }

    fun leave(left: SelectableSongs) {
        lists -= left
        if (list === left) clear()
    }

    private fun update(from: SelectableSongs, change: (SongSelection) -> SongSelection) {
        val picked = change(if (list === from) picks else SongSelection.NONE)
        if (list !== from || picked.isEmpty) clear()
        picks = picked
        list = from.takeUnless { picked.isEmpty }
    }
}

internal val LocalSongSelecting = staticCompositionLocalOf<SongSelecting?> { null }
internal val LocalSelectableSongs = compositionLocalOf<SelectableSongs?> { null }

@Composable
internal fun rememberSelectableSongs(songs: List<Song>, listKey: String = "", remove: ((songs: List<Song>, done: (PlaylistWrite) -> Unit) -> Unit)? = null,
                                     all: List<Song> = songs, fetchAll: (suspend () -> List<Song>)? = null): SelectableSongs? {
    val selecting = LocalSongSelecting.current ?: return null
    val hidden = LocalHiddenSongs.current
    val list = remember(selecting, listKey) { SelectableSongs() }
    // hidden songs can't be tapped, so selecting everything leaves them alone too
    val visible = remember(songs, hidden) { hidden.visible(songs) }
    val everything = if (all === songs) visible else remember(all, hidden) { hidden.visible(all) }
    val read = remember(fetchAll, hidden) { fetchAll?.let { read -> suspend { hidden.visible(read()) } } }
    SideEffect { list.songs = visible; list.all = everything; list.fetchAll = read; list.remove = remove }
    DisposableEffect(list) {
        selecting.show(list)
        onDispose { selecting.leave(list) }
    }
    selecting.fetching?.takeIf { selecting.list === list }?.let { asked -> LaunchedEffect(asked) { selecting.fetchRest(list) } }
    return list
}

@Composable
internal fun SongPicking(songs: List<Song>, listKey: String = "", remove: ((songs: List<Song>, done: (PlaylistWrite) -> Unit) -> Unit)? = null,
                         all: List<Song> = songs, fetchAll: (suspend () -> List<Song>)? = null, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalSelectableSongs provides rememberSelectableSongs(songs, listKey, remove, all, fetchAll), content = content)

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

/** Takes the place of the play button on a song's card while picking. */
@Composable
internal fun PickSpot(pick: RowPick, modifier: Modifier) {
    val picked = pick.picked
    Box(modifier.semantics { selected = picked }, contentAlignment = Alignment.Center) { PickMark(picked, Modifier.size(24.dp)) }
}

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
