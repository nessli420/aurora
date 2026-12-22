package com.aurora.music.ui.playlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PlaylistSongsEditor
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.solidColors

/** What can be done with a whole selection; the selection ends once one of these is picked. */
internal class SelectionActions(
    val playNext: (List<Song>) -> Unit,
    val addToQueue: (List<Song>) -> Unit,

    val editor: (List<Song>) -> PlaylistSongsEditor?,
    val message: (String) -> Unit,
    val offers: List<SelectionOffer> = emptyList(),
)

/** What a song has in its own menu as well; [run] gets the picked songs that [takes] and how many were picked. */
internal class SelectionOffer(val icon: ImageVector, val label: Int, val takes: (Song) -> Boolean, val asks: Boolean = false,
                              val run: (songs: List<Song>, picked: Int) -> Unit)

/** What to say once songs were taken out of a playlist, which held them as [entries]. */
internal fun removedMessage(done: PlaylistWrite, asked: Int, entries: Int = done.changed): String = when {
    done.complete -> appString(R.string.selection_removed, appPlural(R.plurals.track_count, entries))
    done.changed == 0 -> appString(R.string.selection_remove_failed)
    else -> appString(R.string.selection_removed_partly, done.changed, asked)
}

/** Songs to take out of the playlist, or with [offer] their downloads, once that was confirmed. */
internal class Removal(val songs: List<Song>, val entries: Int = songs.size, val offer: SelectionOffer? = null, val run: () -> Unit)

private class SelectionAction(val icon: ImageVector, val label: Int, val run: () -> Unit)

@Stable
internal class SelectionController(val selecting: SongSelecting, private val actions: SelectionActions) {
    var adding by mutableStateOf<List<Song>?>(null)
    var removing by mutableStateOf<Removal?>(null)
    val removable: Boolean get() = selecting.list?.remove != null

    init { selecting.onFetchFailed = { actions.message(appString(R.string.selection_load_failed)) } }

    fun addToPlaylist() { adding = selecting.songs }
    fun playNext() = finish(actions.playNext)
    fun addToQueue() = finish(actions.addToQueue)
    fun remove() {
        val from = selecting.list ?: return
        val run = from.remove ?: return
        val songs = selecting.songs
        val entries = selecting.entries
        removing = Removal(songs, entries) {
            run(songs) { done ->
                // they go in order, so what is left to try again are the last ones
                if (!done.complete) selecting.pickAgain(from, songs.drop(done.changed))
                actions.message(removedMessage(done, songs.size, entries))
            }
        }
    }
    fun confirmRemove() {
        val wanted = removing ?: return
        removing = null
        selecting.clear()
        wanted.run()
    }

    /** The ones that at least one of the picked songs has in its own menu. */
    fun offers(): List<SelectionOffer> = selecting.songs.let { songs -> actions.offers.filter { songs.any(it.takes) } }
    fun take(offer: SelectionOffer) {
        val songs = selecting.songs
        val fitting = songs.filter(offer.takes).ifEmpty { return }
        if (offer.asks) removing = Removal(fitting, offer = offer) { offer.run(fitting, songs.size) }
        else finish { offer.run(fitting, songs.size) }
    }
    fun editor(songs: List<Song>) = actions.editor(songs)
    fun added(message: String) { selecting.clear(); actions.message(message) }

    private fun finish(run: (List<Song>) -> Unit) {
        val songs = selecting.songs
        if (songs.isEmpty()) return
        selecting.clear()
        run(songs)
    }
}

@Composable
internal fun SelectionBar(controller: SelectionController, modifier: Modifier = Modifier) {
    val selecting = controller.selecting
    // the page underneath is laid out once: the bar takes its full height at once and only fades and rises
    AnimatedVisibility(selecting.active, modifier, enter = fadeIn(Motion.enter()) + slideInVertically(Motion.enter()) { it / 3 },
        exit = ExitTransition.None) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            BoxWithConstraints(Modifier.widthIn(max = 900.dp).fillMaxWidth()
                .auroraPanel(paperSquare(RoundedCornerShape(26.dp)), emphasized = true).padding(horizontal = 6.dp, vertical = 4.dp)) {
                val add = SelectionAction(Icons.AutoMirrored.Filled.PlaylistAdd, R.string.track_playlists_add, controller::addToPlaylist)
                val remove = SelectionAction(Icons.Filled.PlaylistRemove, R.string.selection_remove, controller::remove).takeIf { controller.removable }
                val queue = listOf(SelectionAction(Icons.Filled.QueuePlayNext, R.string.text_play_next_40d33c, controller::playNext),
                    SelectionAction(Icons.AutoMirrored.Filled.QueueMusic, R.string.text_add_to_queue_69b498, controller::addToQueue))
                val everyAction = listOf(add) + queue + listOfNotNull(remove)
                val offered = remember(selecting.picks) { controller.offers().isNotEmpty() }
                // half of a list that is still being read isn't what was asked for
                val ready = selecting.fetching == null
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                fun wide(text: String, style: TextStyle): Dp = with(density) { measurer.measure(text, style, maxLines = 1).size.width.toDp() }
                val counted = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                val label = MaterialTheme.typography.labelLarge
                val (labelled, spelled) = barFit(maxWidth, wide(appString(R.string.selection_count, maxOf(selecting.picks.size, 100)), counted),
                    everyAction.map { wide(appString(it.label), label) }, icons = if (remove != null) 5 else 4, iconsBesideLabels = if (offered) 3 else 2)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    BarIcon(Icons.Filled.Close, appString(R.string.insights_clear_selection), onClick = selecting::clear)
                    val count = appString(R.string.selection_count, selecting.picks.size)
                    Text(if (spelled) count else "${selecting.picks.size}", Modifier.weight(1f).padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = count },
                        style = counted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val all = selecting.coversAll
                    Box(contentAlignment = Alignment.Center) {
                        BarIcon(if (all) Icons.Filled.Deselect else Icons.Filled.SelectAll,
                            appString(if (all) R.string.insights_clear_selection else R.string.selection_all), onClick = selecting::toggleAll)
                        if (!ready) CircularProgressIndicator(Modifier.size(40.dp), strokeWidth = 2.dp)
                    }
                    if (labelled) everyAction.forEach { action ->
                        TextButton(onClick = action.run, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand), enabled = ready) {
                            Icon(action.icon, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(appString(action.label), maxLines = 1)
                        }
                    } else (listOf(add) + listOfNotNull(remove)).forEach { BarIcon(it.icon, appString(it.label), ready, it.run) }
                    if (offered || !labelled) {
                        var more by remember { mutableStateOf(false) }
                        Box {
                            BarIcon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), ready) { more = true }
                            DropdownMenu(more, { more = false }) {
                                if (!labelled) queue.forEach { SelectionMenuItem(it) { more = false } }
                                OfferMenuItems(controller) { more = false }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** What the bar has room for beside the number of picked songs: its labels, and if not those at least that number in words. */
internal fun barFit(room: Dp, count: Dp, labels: List<Dp>, icons: Int, iconsBesideLabels: Int): Pair<Boolean, Boolean> {
    // a button has 12 dp on both sides, its icon and the 8 dp after that
    val labelled = labels.fold(count + 8.dp + 48.dp * iconsBesideLabels) { sum, label -> sum + label + 52.dp } <= room
    return labelled to (labelled || count + 8.dp + 48.dp * icons <= room)
}

/** The dialogs the actions open; they outlive the bar, which goes when the selection ends. */
@Composable
internal fun SelectionDialogs(controller: SelectionController) {
    controller.removing?.let { removal ->
        val colors = solidColors()
        AlertDialog(
            onDismissRequest = { controller.removing = null },
            containerColor = colors.surfaceContainerHigh,
            titleContentColor = colors.onSurface,
            textContentColor = colors.onSurface,
            title = {
                Text(removal.offer?.let { appString(it.label) } ?: appString(R.string.selection_remove_title, appPlural(R.plurals.track_count, removal.entries)))
            },
            text = {
                Column {
                    if (removal.entries > removal.songs.size) Text(appString(R.string.selection_remove_copies))
                    Text(if (removal.offer != null) appPlural(R.plurals.track_count, removal.songs.size) else appString(R.string.selection_remove_body))
                }
            },
            confirmButton = {
                TextButton(onClick = controller::confirmRemove) { Text(appString(R.string.text_remove_e96390), color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { controller.removing = null }) { Text(appString(R.string.text_cancel_77dfd2)) } },
        )
    }
    controller.adding?.let { songs ->
        val editor = remember(songs) { controller.editor(songs) }
        PlaylistPicker(songs, editor, onAdded = { controller.adding = null; controller.added(it) }) { controller.adding = null }
    }
}

/** The same actions for a right click on a picked song. */
@Composable
internal fun SelectionMenuItems(controller: SelectionController, close: () -> Unit) {
    val ready = controller.selecting.fetching == null
    SelectionMenuItem(SelectionAction(Icons.AutoMirrored.Filled.PlaylistAdd, R.string.track_playlists_add, controller::addToPlaylist), ready, close)
    SelectionMenuItem(SelectionAction(Icons.Filled.QueuePlayNext, R.string.text_play_next_40d33c, controller::playNext), ready, close)
    SelectionMenuItem(SelectionAction(Icons.AutoMirrored.Filled.QueueMusic, R.string.text_add_to_queue_69b498, controller::addToQueue), ready, close)
    OfferMenuItems(controller, ready, close)
    if (controller.removable) SelectionMenuItem(SelectionAction(Icons.Filled.PlaylistRemove, R.string.selection_remove, controller::remove), ready, close)
    SelectionMenuItem(SelectionAction(Icons.Filled.Close, R.string.insights_clear_selection, controller.selecting::clear), close = close)
}

@Composable
private fun OfferMenuItems(controller: SelectionController, enabled: Boolean = true, close: () -> Unit) =
    remember(controller.selecting.picks) { controller.offers() }.forEach { offer ->
        SelectionMenuItem(SelectionAction(offer.icon, offer.label) { controller.take(offer) }, enabled, close)
    }

internal val LocalSelectionController = staticCompositionLocalOf<SelectionController?> { null }

@Composable
private fun SelectionMenuItem(action: SelectionAction, enabled: Boolean = true, close: () -> Unit) = DropdownMenuItem(
    text = { Text(appString(action.label)) },
    onClick = { close(); action.run() },
    leadingIcon = { Icon(action.icon, null) },
    enabled = enabled,
)

@Composable
private fun BarIcon(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp).pointerHoverIcon(PointerIcon.Hand), enabled = enabled) { Icon(icon, label) }

/** Swaps the bars at the bottom for the selection bar while picking, without moving the page above them. */
@Composable
internal fun SelectionChrome(controller: SelectionController, bar: @Composable () -> Unit, bars: @Composable () -> Unit) {
    val active = controller.selecting.active
    Box(contentAlignment = Alignment.BottomCenter) {
        // measured but not placed, so they keep their room and take no taps
        Box(Modifier.layout { measurable, constraints ->
            val placed = measurable.measure(constraints)
            layout(placed.width, placed.height) { if (!active) placed.place(0, 0) }
        }) { bars() }
        bar()
    }
}
