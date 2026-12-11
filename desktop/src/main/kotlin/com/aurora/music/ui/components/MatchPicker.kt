package com.aurora.music.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.data.MatchChoice
import com.aurora.music.data.TrackChoices
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.theme.Motion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// opens the picker for the playing song; the dialog lives at the app level so closing a menu keeps it open
val LocalMatchPicker = staticCompositionLocalOf<((Song) -> Unit)?> { null }

private class Pick(val id: String, val title: String, val artist: String, val durationSec: Int, val artworkUrl: String, val song: Song?,
    val soundcloud: Boolean = false) {
    val key get() = (if (soundcloud) "sc:" else "yt:") + id
}

// a track without audio of its own picks its youtube video or a soundcloud copy; any other picks the right song on its own source
@Composable
fun MatchPickerDialog(song: Song, notify: (String) -> Unit, onSwap: (Song) -> Unit = {}, onDismiss: () -> Unit) {
    val container = LocalDesktopContainer.current
    val key = TrackChoices.matchKey(song.streamUrl)
    val matches by container.trackChoices.matches.collectAsStateWithLifecycle()
    val chosen = if (key == null) "yt:${song.id}" else matches[key]?.let { c -> c.soundcloudTrack?.let { "sc:$it" } ?: "yt:${c.videoId}" }
    val scope = rememberCoroutineScope()
    var query by remember(song.id) { mutableStateOf(listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString(" ")) }
    var results by remember(song.id) { mutableStateOf<List<Pick>?>(null) }
    var failed by remember(song.id) { mutableStateOf(false) }
    var searching by remember(song.id) { mutableStateOf(false) }
    // a matched track also lists soundcloud copies once a soundcloud source answers
    var soundcloud by remember(song.id) { mutableStateOf(false) }

    fun search() {
        val text = query.trim().ifEmpty { return }
        searching = true; failed = false
        scope.launch {
            val found = if (key != null) coroutineScope {
                val youtube = async(Dispatchers.IO) { runCatching { container.youtubeResolver.searchSongs(text)
                    .map { Pick(it.videoId, it.title, it.artist, it.durationSec, it.thumbnailUrl, null) } } }
                val cloud = async(Dispatchers.IO) { runCatching { container.soundcloudMatches(text)
                    ?.filter { it.id.all(Char::isDigit) }?.map { Pick(it.id, it.title, it.artist, it.durationSec, it.artworkUrl, null, soundcloud = true) } } }
                val yt = youtube.await(); val sc = cloud.await()
                if (sc.getOrNull() != null) soundcloud = true
                // one service failing still shows the other's results
                if (yt.isFailure && sc.getOrNull() == null) Result.failure(yt.exceptionOrNull()!!)
                else Result.success(yt.getOrNull().orEmpty() + sc.getOrNull().orEmpty())
            } else runCatching { container.repository.searchOwnSource(song, text).map { Pick(it.id, it.title, it.artist, it.durationSec, it.artworkUrl, it) } }
            results = found.getOrNull()?.distinctBy { it.key }; failed = found.isFailure; searching = false
        }
    }
    fun choose(pick: Pick?) {
        if (key != null) {
            container.trackChoices.setMatch(key, pick?.let {
                if (it.soundcloud) MatchChoice(title = it.title, artist = it.artist, durationSec = it.durationSec, soundcloudId = it.id)
                else MatchChoice(it.id, it.title, it.artist, it.durationSec)
            })
            // the old audio has to be out of the cache before the song plays again, or it comes straight back
            // (chained on the cache's own job: the dialog, and its scope, close straight after this)
            container.audioCache.forget(song.id).invokeOnCompletion { cause -> if (cause == null) onSwap(song) }
        } else pick?.song?.takeIf { it.id != song.id }?.let(onSwap)
        notify(if (pick == null) appString(R.string.match_reset_done) else appString(R.string.match_saved, pick.title))
        onDismiss()
    }
    LaunchedEffect(song.id) { search() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(appString(R.string.match_change), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(520.dp)) {
                Text(appString(when { key == null -> R.string.match_hint_source; soundcloud -> R.string.match_hint_sources; else -> R.string.match_hint }, song.title),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text(appString(when { key == null -> R.string.match_search_source; soundcloud -> R.string.match_search_sources; else -> R.string.match_search })) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                )
                val pane = when {
                    searching -> 0
                    failed -> 1
                    results?.isEmpty() == true -> 2
                    else -> 3
                }
                Crossfade(pane, Modifier.fillMaxWidth().height(380.dp), animationSpec = Motion.state(), label = "matchPane") { shown ->
                    when (shown) {
                        0 -> LoadingState(Modifier.fillMaxSize())
                        1 -> EmptyState(Icons.Outlined.ErrorOutline, appString(if (key != null && !soundcloud) R.string.match_failed else R.string.match_failed_source), Modifier.fillMaxSize())
                        2 -> EmptyState(Icons.Outlined.SearchOff, appString(if (key != null && !soundcloud) R.string.match_none else R.string.match_none_source), Modifier.fillMaxSize())
                        else -> LazyColumn(Modifier.fillMaxWidth()) {
                            val all = results.orEmpty()
                            // headed by service only when both answered
                            val sections = all.groupBy { it.soundcloud }.toSortedMap().takeIf { it.size > 1 }
                            (sections?.entries?.map { (cloud, picks) -> (if (cloud) "SoundCloud" else "YouTube") to picks } ?: listOf(null to all)).forEach { (header, picks) ->
                            header?.let { title -> item(key = "header:$title") {
                                Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                            } }
                            items(picks, key = { it.key }) { result ->
                                val picked = chosen == result.key
                                Row(
                                    Modifier.fillMaxWidth().clickable { choose(result) }
                                        .pointerHoverIcon(PointerIcon.Hand).padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Artwork(result.artworkUrl, MaterialTheme.colorScheme.primary, Modifier.size(48.dp), corner = 8.dp)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(result.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                                            color = if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${result.artist} · ${formatTime(result.durationSec)}", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (picked) Icon(Icons.Filled.CheckCircle, appString(R.string.match_chosen), tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } },
        dismissButton = if (key != null && matches[key] != null) ({ TextButton(onClick = { choose(null) }) { Text(appString(R.string.match_reset)) } }) else null,
    )
}
