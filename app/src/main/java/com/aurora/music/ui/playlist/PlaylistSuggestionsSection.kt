package com.aurora.music.ui.playlist

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PreviewState
import com.aurora.music.data.SongPreviews
import com.aurora.music.data.SuggestionShelf
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.theme.FilledTonalButton
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.paperClip

private val RowHeight = 64.dp
private val ArtSize = 48.dp

/** The suggestions under an own playlist, with short previews; [onAdded] hears how adding one went. */
@Stable
class SuggestionsUi(val shelf: SuggestionShelf, val count: Int, val previews: SongPreviews, val onAdded: (Song, Boolean) -> Unit)

internal fun LazyListScope.playlistSuggestions(ui: SuggestionsUi, sideMargin: Dp = 0.dp) =
    item(key = "suggestions", contentType = "suggestions") { SuggestionsSection(ui, sideMargin) }

@Composable
private fun SuggestionsSection(ui: SuggestionsUi, sideMargin: Dp) {
    val state by ui.shelf.state.collectAsState()
    val preview by ui.previews.state.collectAsState()
    LaunchedEffect(ui.shelf) { ui.shelf.start() }
    Column(Modifier.fillMaxWidth().padding(start = sideMargin, end = sideMargin, top = 32.dp, bottom = 16.dp)) {
        SectionHeader(appString(R.string.suggest_title), Modifier.padding(horizontal = 8.dp))
        Text(appString(R.string.suggest_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 12.dp))
        // the last picks stay up, dimmed, until the next ones are in, so the page never jumps
        val strength by animateFloatAsState(if (state.loading) 0.45f else 1f, Motion.state(), label = "suggestions")
        when {
            state.songs.isNotEmpty() -> Column(Modifier.alpha(strength)) {
                state.songs.forEach { song ->
                    SuggestionRow(song, preview.takeIf { it.song?.id == song.id }, adding = song.id in state.adding,
                        onPreview = { ui.previews.toggle(song) },
                        onAdd = {
                            if (preview.song?.id == song.id) ui.previews.stop()
                            ui.shelf.add(song) { ui.onAdded(song, it) }
                        })
                }
            }
            state.loading -> Column { repeat(ui.count) { PlaceholderRow() } }
            else -> Box(Modifier.fillMaxWidth().height(RowHeight * 2), contentAlignment = Alignment.Center) {
                Text(appString(R.string.suggest_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        FilledTonalButton(onClick = { ui.previews.stop(); ui.shelf.refresh() }, enabled = !state.loading,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp).pointerHoverIcon(PointerIcon.Hand)) {
            Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(appString(R.string.text_refresh_56e3ba))
        }
    }
}

@Composable
private fun SuggestionRow(song: Song, preview: PreviewState?, adding: Boolean, onPreview: () -> Unit, onAdd: () -> Unit) {
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(14.dp))
        .clickable(onClickLabel = appString(if (preview == null) R.string.suggest_preview else R.string.suggest_stop), role = Role.Button, onClick = onPreview)
        .pointerHoverIcon(PointerIcon.Hand).heightIn(min = RowHeight).padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ArtSize), contentAlignment = Alignment.Center) {
            Artwork(song.artworkUrl, song.accent, Modifier.fillMaxSize(), corner = 10.dp)
            PreviewMark(preview)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (preview == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
            Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(48.dp).paperClip(CircleShape)
            .clickable(enabled = !adding, onClickLabel = appString(R.string.track_playlists_add), role = Role.Button, onClick = onAdd)
            .pointerHoverIcon(PointerIcon.Hand), contentAlignment = Alignment.Center) {
            if (adding) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Add, appString(R.string.suggest_add, song.title), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** Play on a waiting cover; a running preview shows stop, with a ring that fills as it plays. */
@Composable
private fun PreviewMark(preview: PreviewState?) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(preview?.startedAt) {
        val from = preview?.startedAt?.takeIf { it > 0 }
        if (from == null) { progress.snapTo(0f); return@LaunchedEffect }
        val left = preview.lengthMs - (System.nanoTime() - from) / 1_000_000
        progress.snapTo((1f - left.toFloat() / preview.lengthMs).coerceIn(0f, 1f))
        progress.animateTo(1f, tween(left.toInt().coerceAtLeast(0), easing = LinearEasing))
    }
    Box(Modifier.size(32.dp).paperClip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).drawBehind {
        if (progress.value <= 0f) return@drawBehind
        val stroke = 2.5.dp.toPx()
        drawArc(Color.White, -90f, 360f * progress.value, false, Offset(stroke, stroke), Size(size.width - stroke * 2, size.height - stroke * 2),
            style = Stroke(stroke, cap = StrokeCap.Round))
    }, contentAlignment = Alignment.Center) {
        if (preview != null && preview.startedAt == 0L) CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
        Icon(if (preview == null) Icons.Filled.PlayArrow else Icons.Filled.Stop, null, Modifier.size(if (preview == null) 20.dp else 14.dp), tint = Color.White)
    }
}

@Composable
private fun PlaceholderRow() {
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Row(Modifier.fillMaxWidth().height(RowHeight).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ArtSize).paperClip(RoundedCornerShape(10.dp)).background(fill))
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(160.dp, 12.dp).paperClip(RoundedCornerShape(6.dp)).background(fill))
            Box(Modifier.size(96.dp, 10.dp).paperClip(RoundedCornerShape(5.dp)).background(fill))
        }
    }
}
