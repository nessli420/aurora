package com.aurora.music.ui.explore

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.aurora.music.R
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.explore.RelatedModel
import com.aurora.music.explore.RelatedPage
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.PlaylistPickerFrame
import com.aurora.music.ui.theme.FilledTonalButton
import com.aurora.music.ui.theme.isCoverLook
import com.aurora.music.ui.theme.TextButton

// shows what goes with a song; null where no source can tell
val LocalRelated = compositionLocalOf<((Song) -> Unit)?> { null }

// songs above the artists and albums, the rest comes below them
private const val FIRST = 8

// what goes with a song on every source, for the player's pane and the sheet of any song; the art of a row starts 8 past [gutter]
@Composable
fun RelatedPane(model: RelatedModel, host: ExploreHost, song: Song, modifier: Modifier = Modifier, gutter: Dp = 0.dp) = key(song.id) {
    val page by remember(model) { model.of(song) }.collectAsState(RelatedPage())
    LifecycleStartEffect(host.previews) { onStopOrDispose { host.previews.stop() } }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item(key = "from") { Actions(host, song, page, Modifier.padding(start = gutter + 8.dp, end = gutter + 8.dp, bottom = 8.dp)) }
        if (page.isEmpty) {
            if (page.waiting) items(6) { Box(Modifier.padding(horizontal = gutter)) { PlaceholderRow() } }
            else item { Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { EmptyState(Icons.Filled.Explore, appString(R.string.discovery_related_empty)) } }
        }
        songs(model, host, page.songs, 0, FIRST, gutter)
        if (page.artists.isNotEmpty()) item(key = "artists") {
            val title = appString(R.string.related_artists)
            Box(Modifier.padding(top = 20.dp)) { host.shelf(remember(page.artists, title) { HomeFeedSection("related-artists", title, items = page.artists.map { HomeFeedItem.Performer(it) }) }) }
        }
        if (page.albums.isNotEmpty()) item(key = "albums") {
            val title = appString(R.string.related_albums, song.artist)
            Box(Modifier.padding(top = 20.dp)) { host.shelf(remember(page.albums, title) { HomeFeedSection("related-albums", title, items = page.albums.map { HomeFeedItem.Record(it) }) }) }
        }
        if (page.songs.size > FIRST) {
            if (page.artists.isNotEmpty() || page.albums.isNotEmpty()) item(key = "more") {
                host.SectionTitle(appString(R.string.related_more), null, Modifier.padding(start = gutter + 8.dp, end = gutter + 8.dp, top = 20.dp, bottom = 8.dp))
            }
            songs(model, host, page.songs, FIRST, page.songs.size, gutter)
        }
    }
}

private fun LazyListScope.songs(model: RelatedModel, host: ExploreHost, all: List<Song>, from: Int, until: Int, gutter: Dp) =
    itemsIndexed(all.subList(from.coerceAtMost(all.size), until.coerceAtMost(all.size)), key = { _, song -> "song:" + song.id }) { i, song ->
        DiscoveryRow(host, song, listOf(song.artist, model.sourceOf(song)).filter { it.isNotBlank() }.joinToString(" · "), onPlay = { host.previews.stop(); host.play(all, from + i) }, modifier = Modifier.padding(start = if (isCoverLook()) gutter + 8.dp else gutter, end = gutter))
    }

@Composable
private fun Actions(host: ExploreHost, song: Song, page: RelatedPage, modifier: Modifier) {
    val dig = LocalDig.current
    if (dig == null && page.songs.isEmpty()) return
    ChipFlow(modifier) {
        if (dig != null) FilledTonalButton(onClick = { host.previews.stop(); dig(song) }) {
            Icon(Icons.Filled.Explore, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(appString(R.string.dig_from_song))
        }
        if (page.songs.isNotEmpty()) TextButton(onClick = { host.previews.stop(); host.play(page.songs, 0) }) { Text(appString(R.string.text_play_all_ebb2ff)) }
    }
}

@Composable
fun RelatedSheet(model: RelatedModel, host: ExploreHost, song: Song, gutter: Dp, onDismiss: () -> Unit) = PlaylistPickerFrame(false, onDismiss, sides = 0.dp) {
    Row(Modifier.fillMaxWidth().padding(start = gutter + 8.dp, end = gutter + 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song.artworkUrl, song.accent, Modifier.size(ArtSize), corner = 8.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(appString(R.string.discovery_related), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(song.title + " · " + song.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    RelatedPane(model, host, song, Modifier.weight(1f), gutter)
}
