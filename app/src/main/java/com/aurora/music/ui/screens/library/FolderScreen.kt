package com.aurora.music.ui.screens.library

import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.block
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.data.FolderContent
import com.aurora.music.model.Song
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.SongRow
import androidx.compose.animation.Crossfade
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.Motion

/** One level of the folder/file-tree browser: subfolders on top, this folder's tracks below. */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    origin: String? = null,
    focus: com.aurora.music.data.SongFocus? = null,
    onFocusMissing: () -> Unit = {},
) {
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val header = title.ifBlank { content?.title ?: appString(R.string.text_folders_19adc4) }

    Column(Modifier.fillMaxSize().padding(top = if (isClassicLook()) topInset else 0.dp)) {
        if (!isClassicLook()) LookTopBar(header, onBack) {
            val songs = content?.songs.orEmpty()
            if (songs.isNotEmpty()) {
                CoverIcon(Icons.Filled.Shuffle, appString(R.string.text_shuffle_folder_681a21)) { onShufflePlay(songs) }
                com.aurora.music.ui.components.CollectionPlayButton(origin, { onPlayAll(songs, 0) }, label = appString(R.string.text_play_folder_3f9fd7), iconOnly = true)
            }
        }
        else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36),
                modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(header, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            val songs = content?.songs.orEmpty()
            if (songs.isNotEmpty()) {
                Icon(
                    Icons.Filled.Shuffle, appString(R.string.text_shuffle_folder_681a21),
                    modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { onShufflePlay(songs) }.padding(8.dp),
                )
                com.aurora.music.ui.components.CollectionPlayButton(origin, { onPlayAll(songs, 0) },
                    label = appString(R.string.text_play_folder_3f9fd7), iconOnly = true)
            }
        }

        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize(),
        ) {
        val pane = when {
            loading -> 0
            content == null || (content.folders.isEmpty() && content.songs.isEmpty()) -> 1
            else -> 2
        }
        com.aurora.music.ui.playlist.SongPicking(content?.songs.orEmpty()) {
        Crossfade(pane, animationSpec = Motion.state(), label = "folderPane") { shown ->
        when {
            shown == 0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LottieLoader(modifier = Modifier.size(72.dp)) }
            shown == 1 || content == null ->
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    EmptyState(Icons.Filled.Folder, appString(R.string.text_nothing_in_this_folder_d2a003))
                }
            else -> {
                val bottom = contentPadding.calculateBottomPadding() + 24.dp
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                val highlighted = com.aurora.music.ui.playing.highlightedSong(focus, content.songs, listState, onMissing = onFocusMissing)
                LazyColumn(
                    Modifier.fillMaxWidth().padding(horizontal = if (isClassicLook()) 8.dp else 0.dp),
                    state = listState,
                    contentPadding = PaddingValues(bottom = bottom),
                ) {
                    items(content.folders.size) { i ->
                        val f = content.folders[i]
                        FolderRow(name = f.name) { onOpenFolder(f.id, f.name) }
                    }
                    if (content.folders.isNotEmpty() && content.songs.isNotEmpty()) {
                        item { Spacer(Modifier.height(8.dp)) }
                    }
                    items(content.songs.size, key = { it }) { i ->
                        val s = content.songs[i]
                        SongRow(
                            s, isPlaying = s.id == currentSongId && isPlaying, isLiked = likedIds.contains(s.id),
                            modifier = Modifier.padding(horizontal = if (isClassicLook()) 0.dp else com.aurora.music.ui.components.songEdge())
                                .then(if (i == highlighted) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)) else Modifier),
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

@Composable
private fun FolderRow(name: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isClassicLook()) 8.dp else if (com.aurora.music.ui.theme.isBareLook()) 16.dp else com.aurora.music.ui.theme.pageSide(8.dp), vertical = 4.dp)
            .block(RoundedCornerShape(16.dp), MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f), edge = 4.dp, horizontal = 12.dp, vertical = 14.dp, press = Modifier.clickable(onClick = onClick)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
