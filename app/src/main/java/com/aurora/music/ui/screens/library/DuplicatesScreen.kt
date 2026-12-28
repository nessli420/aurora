package com.aurora.music.ui.screens.library

import com.aurora.music.ui.theme.block
import com.aurora.music.localization.appPlural
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.data.DuplicateGroup
import com.aurora.music.model.Song
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.screens.settings.SettingsTopBar
import com.aurora.music.model.accent
import androidx.compose.animation.Crossfade
import androidx.compose.material.icons.outlined.CheckCircle
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.Motion

/** Result list of the duplicate scan: one card per suspected-duplicate group. */
@Composable
fun DuplicatesScreen(
    contentPadding: PaddingValues,
    loading: Boolean,
    scanned: Int,
    groups: List<DuplicateGroup>,
    currentSongId: String,
    onBack: () -> Unit,
    onPlay: (Song) -> Unit,
    error: String? = null,
    onRetry: () -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        SettingsTopBar(title = appString(R.string.text_duplicates_889a9c), onBack = onBack)
        Crossfade(if (loading) 0 else if (error != null) 3 else if (groups.isEmpty()) 1 else 2, animationSpec = Motion.state(), label = "duplicatesPane") { shown ->
        when (shown) {
            0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LottieLoader(modifier = Modifier.size(72.dp)) }
            1 -> EmptyState(Icons.Outlined.CheckCircle, appString(R.string.text_no_duplicates_found_across_tracks_8af6bb, (scanned)), Modifier.fillMaxSize())
            3 -> EmptyState(Icons.Filled.CloudOff, error.orEmpty(), Modifier.fillMaxSize(), action = appString(R.string.text_try_again_042c86), onAction = onRetry)
            else -> {
                val dupCount = groups.sumOf { it.songs.size }
                LazyColumn(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
                ) {
                    item {
                        Text(
                            appString(R.string.duplicates_counts, appPlural(R.plurals.group_count, (groups.size)), appPlural(R.plurals.track_count, (dupCount)), (scanned)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                    items(groups.size) { i -> GroupCard(groups[i], currentSongId, onPlay) }
                }
            }
        }
        }
    }
}

@Composable
private fun GroupCard(group: DuplicateGroup, currentSongId: String, onPlay: (Song) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .block(RoundedCornerShape(18.dp), MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f), edge = 8.dp, horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(group.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            appString(R.string.text_copies_0ebf61, (group.artist), (group.songs.size)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        group.songs.forEach { s ->
            Row(
                Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).clickable { onPlay(s) }.padding(horizontal = if (com.aurora.music.ui.theme.isCoverLook()) 0.dp else 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(s.artworkUrl, s.accent, Modifier.size(40.dp), corner = 10.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.album.ifBlank { appString(R.string.text_unknown_album_feeeda) }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(specLine(s), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (s.id == currentSongId) {
                    Icon(Icons.Filled.MusicNote, appString(R.string.text_playing_298c39), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

private fun specLine(s: Song): String {
    val parts = mutableListOf<String>()
    if (s.suffix.isNotBlank()) parts += s.suffix.uppercase()
    if (s.bitrateKbps > 0) parts += appString(R.string.text_kbps_f89f2e, (s.bitrateKbps))
    if (s.durationSec > 0) parts += "%d:%02d".format(s.durationSec / 60, s.durationSec % 60)
    return parts.joinToString(" • ").ifBlank { appString(R.string.text_unknown_format_13526e) }
}
