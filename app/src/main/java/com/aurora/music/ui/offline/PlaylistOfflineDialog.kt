package com.aurora.music.ui.offline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.OfflineTrackState
import com.aurora.music.data.PlaylistOffline
import com.aurora.music.data.PlaylistOfflineStatus
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.solidColors
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
fun PlaylistOfflineDialog(
    repository: MusicRepository,
    kind: String,
    id: String,
    data: DetailData,
    account: String?,
    allowDownload: Boolean,
    checkDownloadAllowed: () -> Boolean = { allowDownload },
    offlineMode: Boolean = false,
    onDismiss: () -> Unit,
) = key(repository, kind, id, account, offlineMode) {
    val colors = solidColors()
    val scope = rememberCoroutineScope()
    val downloadsAllowed by rememberUpdatedState(checkDownloadAllowed)
    var refresh by remember { mutableIntStateOf(0) }
    var checklist by remember { mutableStateOf<PlaylistOffline?>(null) }
    var status by remember { mutableStateOf<PlaylistOfflineStatus?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var retryFailed by remember { mutableStateOf(false) }
    LaunchedEffect(data.info, data.tracks.takeIf { it.size >= data.info.songCount }, allowDownload, refresh) {
        val list = repository.collectionOffline(kind, id, data, account)
        checklist = list
        list.observe().collect { status = it }
    }

    val current = status
    val canStop = current?.downloading == true
    val canStart = allowDownload && current?.missing?.any { it.retryable } == true
    val closeButton: @Composable () -> Unit = {
        TextButton(onClick = onDismiss) { Text(appString(R.string.text_close_bbfa77)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerHigh,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
        title = { Text(appString(R.string.playlist_offline)) },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (current == null) {
                    item { Text(appString(R.string.playlist_offline_checking)) }
                } else {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (offlineMode && kind == "liked") {
                                Text(appString(R.string.playlist_offline_device_count, current.ready))
                                Text(appString(R.string.playlist_offline_liked_go_online),
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            } else {
                                Text(appString(R.string.playlist_offline_count, current.ready, current.total))
                                if (current.total > 0) LinearProgressIndicator(
                                    progress = { current.ready.toFloat() / current.total },
                                    modifier = Modifier.fillMaxWidth(),
                                    trackColor = colors.surfaceContainerHighest,
                                )
                            }
                        }
                    }
                    if (current.unlisted > 0) item {
                        Text(appString(if (current.listingFailed) R.string.playlist_offline_unchecked
                            else R.string.playlist_offline_unlisted, current.unlisted))
                    }
                    if (current.listingFailed) item {
                        TextButton(onClick = { refresh++ }) { Text(appString(R.string.playlist_offline_check_again)) }
                    }
                    if (retryFailed) item {
                        Text(appString(R.string.download_start_failed), color = colors.error)
                    }
                    items(current.missing) { entry ->
                        val label = when (entry.state) {
                            OfflineTrackState.DOWNLOADING -> R.string.playlist_offline_downloading
                            OfflineTrackState.FAILED -> R.string.playlist_offline_failed
                            OfflineTrackState.MISSING -> R.string.playlist_offline_missing
                            else -> R.string.playlist_offline_unavailable
                        }
                        Column(Modifier.padding(vertical = 2.dp)) {
                            Text(entry.song.title, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(listOf(entry.song.artist, appString(label)).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                canStop -> OutlinedButton(onClick = { checklist?.stopDownloading() }) {
                    Text(appString(R.string.playlist_offline_stop))
                }
                canStart -> Button(enabled = !submitting, onClick = {
                    val list = checklist ?: return@Button
                    submitting = true
                    retryFailed = false
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try { retryFailed = !list.downloadMissing(downloadsAllowed) } finally { submitting = false }
                    }
                }) { Text(appString(R.string.playlist_offline_download_missing)) }
                else -> closeButton()
            }
        },
        dismissButton = { if (canStop || canStart) closeButton() },
    )
}
