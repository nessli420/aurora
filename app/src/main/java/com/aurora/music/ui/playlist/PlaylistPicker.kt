package com.aurora.music.ui.playlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PlaylistSongsEditor
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val NEW = "\u0000new"

/** Picks the one playlist several songs go to, or starts a new one with them. */
@Composable
internal fun PlaylistPicker(songs: List<Song>, editor: PlaylistSongsEditor?, onAdded: (String) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var playlists by remember(editor) { mutableStateOf<List<Playlist>?>(null) }
    var loadFailed by remember(editor) { mutableStateOf(false) }
    var saveFailed by remember(editor) { mutableStateOf(false) }
    var busy by remember(editor) { mutableStateOf<String?>(null) }
    var naming by remember(editor) { mutableStateOf(false) }
    var name by remember(editor) { mutableStateOf("") }
    var retry by remember(editor) { mutableIntStateOf(0) }
    LaunchedEffect(editor, retry) {
        if (editor == null) return@LaunchedEffect
        loadFailed = false
        try { playlists = editor.playlists() } catch (e: CancellationException) { throw e } catch (_: Exception) { loadFailed = true }
    }
    fun write(key: String, title: String, block: suspend () -> PlaylistWrite) {
        if (busy != null) return
        busy = key
        saveFailed = false
        scope.launch {
            try {
                val done = block()
                when {
                    done.changed == 0 && !done.complete && done.already == 0 -> saveFailed = true
                    !done.complete -> onAdded(appString(R.string.selection_added_partly, done.changed, songs.size - done.already, title))
                    done.changed == 0 -> onAdded(appString(R.string.selection_already, title))
                    else -> onAdded(appString(R.string.selection_added, appPlural(R.plurals.track_count, done.changed), title))
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { saveFailed = true } finally { busy = null }
        }
    }
    val create = { name.trim().takeIf { it.isNotEmpty() }?.let { title -> write(NEW, title) { editor!!.create(title) } } ?: Unit }

    PlaylistPickerFrame(busy = busy != null, onDismiss = onDismiss) {
        Text(appString(R.string.track_playlists_add), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(appPlural(R.plurals.track_count, songs.size), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp))
        val shown = playlists
        when {
            editor == null -> EmptyState(Icons.Outlined.CloudOff, appString(R.string.track_playlists_unavailable))
            loadFailed -> EmptyState(Icons.Outlined.ErrorOutline, appString(R.string.track_playlists_load_error),
                action = appString(R.string.track_swipe_retry), onAction = { retry++ })
            shown == null -> LoadingState(Modifier.height(240.dp))
            else -> {
                AnimatedVisibility(saveFailed, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
                    Text(appString(R.string.track_playlists_save_error), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 10.dp))
                }
                if (naming) NewPlaylist(name, { name = it }, busy == NEW, create)
                else PickerRow(appString(R.string.text_new_playlist_a5474a), null, busy == NEW, enabled = busy == null, onClick = { naming = true }) {
                    PickerIcon(Icons.Filled.Add)
                }
                Spacer(Modifier.height(4.dp))
                if (shown.isEmpty()) EmptyState(Icons.AutoMirrored.Outlined.QueueMusic, appString(R.string.selection_no_playlist))
                else PlaylistRows(shown, busy) { playlist -> write(playlist.id, playlist.title) { editor.add(playlist.id) } }
            }
        }
    }
}

@Composable
private fun ColumnScope.PlaylistRows(playlists: List<Playlist>, busy: String?, onPick: (Playlist) -> Unit) =
    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(bottom = 24.dp)) {
        items(playlists, key = { it.id }) { playlist ->
            PickerRow(playlist.title, playlist.subtitle.takeIf { it.isNotBlank() }, busy == playlist.id, enabled = busy == null, onClick = { onPick(playlist) }) {
                Artwork(playlist.coverUrl, playlist.accent, Modifier.size(48.dp), corner = 10.dp)
            }
        }
    }

@Composable
private fun NewPlaylist(name: String, onName: (String) -> Unit, busy: Boolean, onCreate: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(name, onName, Modifier.weight(1f).focusRequester(focus), singleLine = true, enabled = !busy,
            label = { Text(appString(R.string.text_playlist_name_544f75)) },
            shape = paperSquare(RoundedCornerShape(14.dp)),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onCreate() }))
        Spacer(Modifier.width(12.dp))
        Button(onClick = onCreate, enabled = name.isNotBlank() && !busy) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(appString(R.string.text_create_6e157c))
        }
    }
}

@Composable
private fun PickerRow(title: String, detail: String?, busy: Boolean, enabled: Boolean, onClick: () -> Unit, art: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .pointerHoverIcon(PointerIcon.Hand).heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        art()
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun PickerIcon(icon: ImageVector) = Box(Modifier.size(48.dp).paperClip(RoundedCornerShape(10.dp))
    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
}
