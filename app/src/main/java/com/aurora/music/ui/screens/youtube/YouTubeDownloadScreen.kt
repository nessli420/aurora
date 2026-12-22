package com.aurora.music.ui.screens.youtube

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.YouTubeDownloader
import com.aurora.music.localization.appString
import com.aurora.music.playback.YoutubeResolver
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.components.rememberPermissionRequest
import com.aurora.music.ui.screens.settings.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun YouTubeDownloadScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val container = (ctx.applicationContext as AuroraApplication).container
    val states by container.youTubeDownloader.states.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YoutubeResolver.SearchResult>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    // saving to the public music folder needs leave before android 10
    var waiting by rememberSaveable { mutableStateOf<String?>(null) }
    val askStorage = rememberPermissionRequest(Manifest.permission.WRITE_EXTERNAL_STORAGE) { granted ->
        val videoId = waiting
        waiting = null
        if (!granted) Toast.makeText(ctx, appString(R.string.text_write_permission_denied_ad9ca7), Toast.LENGTH_SHORT).show()
        else if (videoId != null) container.youTubeDownloader.download(videoId)
    }
    fun download(videoId: String) {
        if (Build.VERSION.SDK_INT >= 29 || ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
            container.youTubeDownloader.download(videoId)
        else { waiting = videoId; askStorage() }
    }

    fun search() {
        val text = query.trim()
        if (text.isEmpty()) return
        keyboard?.hide()
        job?.cancel()
        searching = true
        failed = false
        job = scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { container.youtubeResolver.searchSongs(text) } }
            results = found.getOrNull()
            failed = found.isFailure
            searching = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth()) {
            SettingsTopBar(appString(R.string.youtube_download_title), onBack)
            Icon(
                Icons.Filled.Settings, appString(R.string.youtube_download_settings),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 6.dp)
                    .size(40.dp).paperClip(CircleShape).clickable(onClick = onOpenSettings).padding(8.dp),
            )
        }
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            placeholder = { Text(appString(R.string.youtube_download_search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
            singleLine = true,
            shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        when {
            searching -> LoadingState()
            failed -> EmptyState(Icons.Filled.ErrorOutline, appString(R.string.youtube_download_search_failed))
            results == null -> EmptyState(Icons.Filled.Download, appString(R.string.youtube_download_tile_detail), subtitle = appString(R.string.youtube_download_intro))
            results.orEmpty().isEmpty() -> EmptyState(Icons.Filled.Search, appString(R.string.youtube_download_no_results))
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            items(if (searching) emptyList() else results.orEmpty(), key = { it.videoId }) { result ->
                ResultRow(result, states[result.videoId]) { download(result.videoId) }
            }
        }
    }
}

@Composable
private fun ResultRow(result: YoutubeResolver.SearchResult, state: YouTubeDownloader.State?, onDownload: () -> Unit) {
    val busy = state == YouTubeDownloader.State.Queued || state == YouTubeDownloader.State.Saving || state is YouTubeDownloader.State.Downloading
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy && state != YouTubeDownloader.State.Done, onClick = onDownload)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(result.thumbnailUrl, MaterialTheme.colorScheme.primary, Modifier.size(52.dp), corner = 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(result.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = when (state) {
                YouTubeDownloader.State.Done -> appString(R.string.youtube_download_saved)
                YouTubeDownloader.State.Failed -> appString(R.string.youtube_download_failed)
                YouTubeDownloader.State.Saving -> appString(R.string.youtube_download_saving)
                else -> "${result.artist} · ${result.durationSec / 60}:${"%02d".format(result.durationSec % 60)}"
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (state == YouTubeDownloader.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            when (state) {
                is YouTubeDownloader.State.Downloading -> CircularProgressIndicator(progress = { state.progress }, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                YouTubeDownloader.State.Queued, YouTubeDownloader.State.Saving -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                YouTubeDownloader.State.Done -> Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                YouTubeDownloader.State.Failed -> Icon(Icons.Filled.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                null -> Icon(Icons.Filled.Download, appString(R.string.youtube_download_action), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
