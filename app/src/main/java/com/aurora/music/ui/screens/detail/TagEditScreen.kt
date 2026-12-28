package com.aurora.music.ui.screens.detail

import com.aurora.music.ui.theme.block
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudOff
import com.aurora.music.ui.theme.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedButton
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.AuroraApplication
import com.aurora.music.data.AudioTags
import com.aurora.music.data.SongAddress
import com.aurora.music.data.remote.MetadataMatch
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.rememberPermissionRequest
import com.aurora.music.ui.screens.settings.SettingsTopBar
import com.aurora.music.viewmodel.TagEditState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.pressClickable

// saving a local file goes through the mediastore write-consent dialog on android 11+
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagEditScreen(
    contentPadding: PaddingValues,
    state: TagEditState,
    onEdit: ((AudioTags) -> AudioTags) -> Unit,
    onMatch: () -> Unit,
    onApplyMatch: (MetadataMatch) -> Unit,
    onIdentify: (() -> Unit)?,        // null when acoustid identify unavailable
    identifying: Boolean = false,
    onRetry: () -> Unit = {},
    onBack: () -> Unit,
    confirm: (String) -> Unit,
    releasing: suspend (String, suspend () -> Boolean) -> Boolean = { _, write -> write() },
) {
    val ctx = LocalContext.current
    val container = (ctx.applicationContext as AuroraApplication).container
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    val doWrite: () -> Unit = {
        scope.launch {
            val saved = container.savingSong(state.path) {
                val art = if (state.pickedCoverUrl.isNotBlank()) container.musicBrainz.fetchImage(state.pickedCoverUrl) else null
                releasing(state.uri) { container.tagEditor.write(SongAddress(state.uri, state.path), state.before, state.tags, art) }
            }
            saving = false
            confirm(appString(if (saved) R.string.text_tags_saved_521155 else R.string.text_save_failed_0a4444))
            // the page may have been left meanwhile
            if (saved && isActive) onBack()
        }
    }
    val answered: (Boolean) -> Unit = { granted ->
        if (granted) doWrite() else { saving = false; confirm(appString(R.string.text_write_permission_denied_ad9ca7)) }
    }
    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { answered(it.resultCode == Activity.RESULT_OK) }
    val askStorage = rememberPermissionRequest(Manifest.permission.WRITE_EXTERNAL_STORAGE, onAnswer = answered)
    val onSave: () -> Unit = {
        saving = true
        if (!state.localFile) {
            // server item updates via backend metadata api no file write or consent
            scope.launch {
                val ok = withContext(NonCancellable) { container.repository.updateMetadata(state.songId, state.tags) }
                saving = false
                confirm(appString(if (ok) R.string.text_metadata_updated_38fc70 else R.string.text_update_failed_needs_edit_permission_449ec8))
                if (ok && isActive) onBack()
            }
        } else if (Build.VERSION.SDK_INT >= 30) {
            runCatching { consentLauncher.launch(IntentSenderRequest.Builder(container.tagEditor.writeConsent(listOf(state.uri))).build()) }
                .onFailure { saving = false; confirm(appString(R.string.text_can_t_write_this_file_b1889c)) }
        } else if (ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) doWrite()
        else askStorage()
    }

    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(appString(R.string.text_edit_tags_d8a5fc), onBack)
        if (state.loading) {
            LoadingState(Modifier.fillMaxSize())
            return
        }
        if (state.failed) {
            EmptyState(Icons.Filled.CloudOff, appString(R.string.text_couldn_t_load_8b7b6b), Modifier.fillMaxSize(), action = appString(R.string.text_try_again_042c86), onAction = onRetry)
            return
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = contentPadding.calculateBottomPadding() + 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(state.pickedCoverUrl.ifBlank { state.artUrl }, MaterialTheme.colorScheme.primary, Modifier.size(72.dp), corner = 12.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.tags.title.ifBlank { appString(R.string.text_untitled_621521) }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.path.substringAfterLast('/'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state.pickedCoverUrl.isNotBlank()) Text(appString(R.string.text_new_cover_staged_ac4238), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(12.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onMatch, enabled = !state.matching) {
                    if (state.matching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.AutoFixHigh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(appString(R.string.text_match_metadata_f9f1d7))
                }
                if (onIdentify != null) {
                    OutlinedButton(onClick = onIdentify, enabled = !identifying) {
                        if (identifying) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)) }
                        Text(if (identifying) appString(R.string.text_identifying_883ba7) else appString(R.string.text_auto_identify_f23ca3))
                    }
                }
            }
            state.matchError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp)) }
            state.matches.forEach { m -> MatchRow(m) { onApplyMatch(m) } }

            Spacer(Modifier.height(8.dp))
            TagField(appString(R.string.text_title_768e0c), state.tags.title) { v -> onEdit { it.copy(title = v) } }
            TagField(appString(R.string.text_artist_6c3f3d), state.tags.artist) { v -> onEdit { it.copy(artist = v) } }
            TagField(appString(R.string.text_album_dfb4c9), state.tags.album) { v -> onEdit { it.copy(album = v) } }
            TagField(appString(R.string.text_album_artist_f7fa2e), state.tags.albumArtist) { v -> onEdit { it.copy(albumArtist = v) } }
            TagField(appString(R.string.text_genre_2aa31f), state.tags.genre) { v -> onEdit { it.copy(genre = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { TagField(appString(R.string.text_year_879e32), state.tags.year) { v -> onEdit { it.copy(year = v.filter { c -> c.isDigit() }) } } }
                Box(Modifier.weight(1f)) { TagField(appString(R.string.text_track_4c2135), state.tags.trackNumber) { v -> onEdit { it.copy(trackNumber = v.filter { c -> c.isDigit() }) } } }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onSave, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                if (saving) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                Text(if (saving) appString(R.string.text_saving_56a228) else appString(R.string.text_save_tags_842d99), fontWeight = FontWeight.Bold)
            }
            Text(
                if (state.localFile) appString(R.string.text_writing_tags_edits_the_file_on_your_device_android_may_ask_you_to_a56f12)
                else appString(R.string.text_updates_this_track_s_metadata_on_the_server_requires_an_account_w_1127e0),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun TagField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun MatchRow(m: MetadataMatch, onApply: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .block(RoundedCornerShape(12.dp), MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f), edge = 0.dp, horizontal = 10.dp, vertical = 10.dp, press = Modifier.pressClickable(onClick = onApply)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (m.coverUrl.isNotBlank()) {
            Artwork(m.coverUrl, MaterialTheme.colorScheme.primary, Modifier.size(40.dp), corner = 8.dp)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(m.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(m.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(m.artist.ifBlank { null }, m.album.ifBlank { null }, m.year.ifBlank { null }).joinToString(" • "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(appString(R.string.text_apply_cfea41), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}
