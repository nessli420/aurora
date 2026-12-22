package com.aurora.music.ui.screens.library

import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.fade
import com.aurora.music.R

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.data.FolderContent
import com.aurora.music.data.FolderNode
import com.aurora.music.model.Song
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.SongListHeader
import com.aurora.music.ui.components.SongRow
import com.aurora.music.data.ThemeStyle
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.pressClickable
import kotlin.math.floor
import com.aurora.music.ui.theme.themedCorner

@Composable
fun FolderScreen(
    contentPadding: PaddingValues,
    title: String,
    loading: Boolean,
    content: FolderContent?,
    likedIds: Set<String>,
    currentSongId: String,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onOpenFolder: (String, String) -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    downloadedIds: Set<String>,
    onDownload: (Song) -> Unit,
    onRemoveDownload: (String) -> Unit,
    canDownload: Boolean = true,
    onEditTags: ((Song) -> Unit)? = null,
    serverTagEditing: Boolean = false,
    origin: String? = null,
    focus: com.aurora.music.data.SongFocus? = null,
    onFocusMissing: () -> Unit = {},
) {
    val header = title.ifBlank { content?.title ?: appString(R.string.text_folders_19adc4) }
    val gutter = LocalPageGutter.current

    Column(Modifier.fillMaxSize()) {
        val songs = content?.songs.orEmpty()
        PageHeader(header, Modifier.padding(start = gutter, end = gutter - 8.dp), onBack = onBack) {
            if (songs.isNotEmpty()) {
                IconButton(onClick = { onShufflePlay(songs) }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                    Icon(Icons.Filled.Shuffle, appString(R.string.text_shuffle_folder_681a21))
                }
                com.aurora.music.ui.components.CollectionPlayButton(origin, { onPlayAll(songs, 0) },
                    label = appString(R.string.text_play_folder_3f9fd7), iconOnly = true)
            }
        }

        val pane = when {
            loading -> 0
            content == null || (content.folders.isEmpty() && content.songs.isEmpty()) -> 1
            else -> 2
        }
        com.aurora.music.ui.playlist.SongPicking(content?.songs.orEmpty()) {
        Crossfade(pane, animationSpec = Motion.state(), label = "folderPane") { shown ->
        when {
            shown == 0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LottieLoader(modifier = Modifier.size(72.dp)) }
            shown == 1 || content == null -> EmptyState(Icons.Filled.Folder, appString(R.string.text_nothing_in_this_folder_d2a003), Modifier.fillMaxSize())
            else -> {
                val bottom = contentPadding.calculateBottomPadding() + 24.dp
                val listState = rememberLazyListState()
                val highlighted = com.aurora.music.ui.playing.highlightedSong(focus, content.songs, listState, onMissing = onFocusMissing)
                BoxWithConstraints(Modifier.fillMaxSize()) {
                val columns = floor((maxWidth - gutter * 2 + TileGap) / (240.dp + TileGap)).toInt().coerceAtLeast(1)
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(start = gutter - 8.dp, end = gutter - 8.dp, top = 8.dp, bottom = bottom),
                ) {
                    val folders = content.folders
                    items((folders.size + columns - 1) / columns) { line ->
                        val first = line * columns
                        FolderLine(folders.subList(first, minOf(first + columns, folders.size)), columns,
                            Modifier.padding(start = 8.dp, end = 8.dp, top = if (line > 0) TileGap else 0.dp), onOpenFolder)
                    }
                    if (content.songs.isNotEmpty()) {
                        item {
                            SongListHeader(Modifier.padding(top = if (content.folders.isNotEmpty()) PageMetrics.SectionGap else 0.dp), showIndex = false)
                        }
                    }
                    items(content.songs.size, key = { it }) { i ->
                        val s = content.songs[i]
                        SongRow(
                            s, isPlaying = s.id == currentSongId && isPlaying, isLiked = likedIds.contains(s.id),
                            modifier = if (i == highlighted) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)) else Modifier,
                            onClick = { onPlayAll(content.songs, i) }, onToggleLike = { onToggleLike(s.id) },
                            onAddToQueue = { onAddToQueue(s) }, onPlayNext = { onPlayNext(s) },
                            onGoToAlbum = if (s.albumId.isNotBlank()) ({ onOpenDetail("album", s.albumId) }) else null,
                            onGoToArtist = if (s.artistId.isNotBlank()) ({ onOpenDetail("artist", s.artistId) }) else null,
                            isDownloaded = canDownload && downloadedIds.contains(s.id),
                            onDownload = if (canDownload) ({ onDownload(s) }) else null,
                            onRemoveDownload = if (canDownload) ({ onRemoveDownload(s.id) }) else null,
                            onEditTags = onEditTags?.let { cb -> { cb(s) } },
                            serverTagEditing = serverTagEditing,
                        )
                    }
                }
                }
            }
        }
        }
        }
    }
}

private val TileGap = 12.dp

@Composable
private fun FolderLine(folders: List<FolderNode>, columns: Int, modifier: Modifier = Modifier, onOpen: (String, String) -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
        folders.forEach { FolderTile(it.name, Modifier.weight(1f)) { onOpen(it.id, it.name) } }
        repeat(columns - folders.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun FolderTile(name: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val aurora = LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA
    val shape = if (aurora) RoundedCornerShape(themedCorner(14.dp)) else MaterialTheme.shapes.medium
    Row(
        modifier
            .height(56.dp)
            .then(if (aurora) Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh.fade(0.45f)) else Modifier.auroraPanel(shape))
            .pressClickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
