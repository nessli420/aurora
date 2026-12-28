package com.aurora.music.ui.explore

import com.aurora.music.ui.theme.isClassicLook
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.DigStage
import com.aurora.music.explore.DigState
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.isBareLook
import com.aurora.music.ui.theme.panel
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import kotlinx.coroutines.delay

private const val TYPING_MS = 500L

// the song to start from: one of yours, or any that a source knows
@Composable
internal fun DigPick(state: DigState, model: DigModel, margin: Dp, contentPadding: PaddingValues) {
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<Song>()) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(model, state.suggestions == null) { model.open() }
    LaunchedEffect(query) {
        if (query.isBlank()) { found = emptyList(); searching = false; return@LaunchedEffect }
        searching = true
        delay(TYPING_MS)
        found = emptyList()
        model.find(query).collect { found = it }
        searching = false
    }
    BoxedList(margin, contentPadding) { width, inner ->
        item(key = "ask") {
            Column(inner) {
                Text(appString(R.string.dig_pick_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { query = it }, Modifier.padding(top = 16.dp, bottom = 16.dp).widthIn(max = 640.dp).fillMaxWidth(), singleLine = true,
                    placeholder = { Text(appString(R.string.dig_search), maxLines = 1, overflow = TextOverflow.Ellipsis) }, leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconTarget(Icons.Filled.Close, appString(R.string.text_clear_719ea3), { query = "" }) },
                    shape = paperSquare(RoundedCornerShape(14.dp)), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
            }
        }
        val rows: List<Song>? = if (query.isBlank()) state.suggestions else found.takeIf { it.isNotEmpty() || !searching }
        if (query.isBlank() && rows?.isEmpty() != true) item(key = "yours") {
            Text(appString(R.string.dig_yours), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = inner.padding(bottom = 8.dp))
        }
        item(key = "songs") {
            Box(inner) {
                when {
                    rows == null -> Columns(List(6) { it }, width) { PlaceholderRow() }
                    rows.isEmpty() -> if (query.isNotBlank()) EmptyState(Icons.Outlined.SearchOff, appString(R.string.dig_nothing_found, query.trim()))
                    else -> Columns(rows, width) { song -> SeedRow(song, model.sourceOf(song).takeIf { query.isNotBlank() }) { model.start(song) } }
                }
            }
        }
    }
}

@Composable
private fun BoxedList(margin: Dp, contentPadding: PaddingValues, content: LazyListScope.(Dp, Modifier) -> Unit) =
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - margin * 2
        LazyColumn(Modifier.fillMaxSize(), contentPadding = contentPadding) { content(width, Modifier.padding(horizontal = margin)) }
    }

@Composable
private fun SeedRow(song: Song, source: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
        .heightIn(min = 64.dp).padding(horizontal = if (isClassicLook()) 8.dp else 0.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song.artworkUrl, song.accent, Modifier.size(ArtSize), corner = 8.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = if (bigText()) 2 else 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(song.artist, source?.takeIf { it.isNotBlank() }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// the way in on the explore page, or back to where you were
@Composable
internal fun DigEntry(model: DigModel, onOpen: () -> Unit, wide: Boolean, modifier: Modifier = Modifier) {
    val state by model.state.collectAsState()
    val under = state.stage != DigStage.PICK
    val colors = MaterialTheme.colorScheme
    val go: @Composable (Modifier) -> Unit = { each -> Button(onClick = onOpen, modifier = each) { Text(appString(if (under) R.string.dig_carry_on else R.string.dig_pick_song)) } }
    Column(modifier.fillMaxWidth().panel(paperSquare(RoundedCornerShape(20.dp))).padding(horizontal = if (isBareLook()) 0.dp else 16.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (under) DigArt(state, Modifier.size(56.dp), 10.dp)
            else Icon(Icons.Filled.Explore, null, tint = colors.primary, modifier = Modifier.size(32.dp))
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(appString(R.string.dig_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (under) appString(R.string.dig_from, state.title) else appString(R.string.dig_hint), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            if (wide) go(Modifier)
        }
        if (!wide) { Spacer(Modifier.height(12.dp)); go(Modifier.fillMaxWidth()) }
    }
}
