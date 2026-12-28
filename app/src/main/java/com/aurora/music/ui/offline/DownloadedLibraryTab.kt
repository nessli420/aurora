package com.aurora.music.ui.offline

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import com.aurora.music.ui.theme.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.data.DownloadRow
import com.aurora.music.data.DownloadedLibrary
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.components.TrackSortButton
import com.aurora.music.ui.playlist.SongPicking
import kotlinx.coroutines.launch

@Composable
internal fun DownloadedLibraryTab(
    downloads: DownloadedLibrary, view: String, settings: SettingsStore, start: Dp, end: Dp, bottom: Dp,
    likedIds: Set<String>, currentSongId: String, isPlaying: Boolean,
    onPlay: (List<Song>, Int) -> Unit, onToggleLike: (String) -> Unit, onPlayNext: (Song) -> Unit,
    onAddToQueue: (Song) -> Unit, onRemoveDownload: (String) -> Unit, onOpenDetail: (String, String) -> Unit,
    onEditTags: ((Song) -> Unit)?, serverTagEditing: Boolean,
    collectionsContent: @Composable (List<DownloadRow>) -> Unit,
) {
    val sortKey = "downloaded:$view"
    val sorts by settings.trackSorts.collectAsStateWithLifecycle(initialValue = null)
    val order = sorts?.get(sortKey) ?: TrackSortOrder()
    val scope = rememberCoroutineScope()
    var collectionsSelected by rememberSaveable(view) { mutableStateOf(false) }
    val showCollections = collectionsSelected && downloads.collections.isNotEmpty()

    Row(Modifier.fillMaxWidth().padding(start = start, end = end), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (downloads.collections.isNotEmpty()) {
            FilterChip(!showCollections, { collectionsSelected = false }, label = { Text(appString(R.string.text_songs_e1404b)) })
            FilterChip(showCollections, { collectionsSelected = true }, label = { Text(appString(R.string.downloaded_collections_tab)) })
        } else {
            Text(appPlural(R.plurals.track_count, downloads.songs.size), style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.weight(1f))
        if (!showCollections) TrackSortButton(order, MaterialTheme.colorScheme.primary,
            enabled = downloads.songs.isNotEmpty() && sorts != null) { choice ->
            scope.launch { settings.setTrackSort(sortKey, order.pick(choice)) }
        }
    }
    if (showCollections) {
        collectionsContent(downloads.collections)
    } else if (downloads.songs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(appString(R.string.text_no_downloads_yet_9647c1), style = MaterialTheme.typography.titleMedium)
        }
    } else {
        val songs = remember(downloads.songs, order) { order.apply(downloads.songs) }
        SongPicking(songs) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = com.aurora.music.ui.components.songEdge(start),
            end = com.aurora.music.ui.components.songEdge(end), bottom = bottom)) {
            itemsIndexed(songs, key = { _, song -> song.id }, contentType = { _, _ -> "song" }) { index, song ->
                SongRow(song, isPlaying = isPlaying && song.id == currentSongId, isLiked = song.liked || song.id in likedIds,
                    onClick = { onPlay(songs, index) }, onToggleLike = { onToggleLike(song.id) },
                    onPlayNext = { onPlayNext(song) }, onAddToQueue = { onAddToQueue(song) },
                    isDownloaded = true, onRemoveDownload = { onRemoveDownload(song.id) },
                    onGoToAlbum = song.albumId.takeIf(String::isNotBlank)?.let { { onOpenDetail("album", it) } },
                    onGoToArtist = song.artistId.takeIf(String::isNotBlank)?.let { { onOpenDetail("artist", it) } },
                    onEditTags = onEditTags?.let { edit -> { edit(song) } }, serverTagEditing = serverTagEditing)
            }
        }
        }
    }
}
