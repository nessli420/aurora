package com.aurora.music.ui.screens.search

import com.aurora.music.ui.theme.coverSongs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.CoverAlbum
import com.aurora.music.ui.components.CoverArtist
import com.aurora.music.ui.components.CoverChoice
import com.aurora.music.ui.components.CoverGap
import com.aurora.music.ui.components.CoverGutter
import com.aurora.music.ui.components.CoverHeading
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.CoverPlaylist
import com.aurora.music.ui.components.CoverShelf
import com.aurora.music.ui.components.CoverTab
import com.aurora.music.ui.components.CoverTabs
import com.aurora.music.ui.components.CoverTitle
import com.aurora.music.ui.components.coverHairline
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.playlist.PickSpot
import com.aurora.music.ui.playlist.RowPick
import com.aurora.music.ui.screens.home.Hero
import com.aurora.music.ui.screens.home.rememberEntrance
import com.aurora.music.ui.screens.home.rise
import com.aurora.music.ui.searching.rememberResultsPlace
import com.aurora.music.ui.theme.glassCard
import com.aurora.music.ui.theme.isGlassTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame

private val FieldShape = RoundedCornerShape(14.dp)

@Composable
internal fun SearchCover(p: SearchParts) {
    val colors = MaterialTheme.colorScheme
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val tablet = LocalWindowLayout.current.useNavigationRail
    Column(Modifier.fillMaxSize().padding(top = topInset + 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = CoverGutter, end = CoverGutter - 4.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverTitle(appString(R.string.text_search_bce064), Modifier.weight(1f))
            if (p.hasSources) CoverChoice(p.state.sources.map { it.id to it.label }, p.state.selectedSource, Modifier.widthIn(max = 180.dp), onSelect = p.onSelectSource)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.padding(horizontal = CoverGutter).widthIn(max = 720.dp).fillMaxWidth().heightIn(min = 48.dp)
                .then(if (isGlassTheme()) Modifier.glassCard(FieldShape) else Modifier.paperFrame(FieldShape, { background(colors.onSurface.copy(alpha = 0.08f)) }))
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            val style = MaterialTheme.typography.bodyLarge
            p.Field(style, Modifier.weight(1f)) {
                Text(appString(R.string.text_artists_albums_or_songs_d1863c), style = style, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            p.Toggle()
            CoverIcon(p.endIcon, p.endLabel, colors.onSurfaceVariant, p.onEnd)
        }
        if (p.hasResults) CoverTabs(Modifier.padding(top = 4.dp)) { p.Sections { label, selected, onClick -> CoverTab(label, selected, onClick) } }
        p.Refine(Modifier.padding(horizontal = CoverGutter))
        SearchProgress(p)
        SearchPanes(p, Modifier.weight(1f), idle = { Idle(p, it) }, results = { Results(p, it, tablet) })
    }
}

@Composable
private fun Idle(p: SearchParts, shown: SearchPane) {
    val colors = MaterialTheme.colorScheme
    val clock = rememberEntrance()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 16.dp, bottom = p.bottom)) {
        if (shown.recents.isNotEmpty()) {
            item(key = "recent") {
                CoverHeading(appString(R.string.text_recent_76eec7), Modifier.rise(clock, 0)) {
                    Text(appString(R.string.text_clear_719ea3), style = MaterialTheme.typography.titleSmall, color = colors.primary,
                        modifier = Modifier.clickable(role = Role.Button, onClick = p.onClearRecents).padding(start = 12.dp, top = 14.dp, bottom = 14.dp))
                }
            }
            items(shown.recents.size) { i ->
                val query = shown.recents[i]
                Row(
                    Modifier.rise(clock, 0).fillMaxWidth().clickable(role = Role.Button) { p.onRecent(query) }.padding(horizontal = CoverGutter)
                        .then(if (i == shown.recents.lastIndex) Modifier else Modifier.coverHairline(0.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(query, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(Icons.Rounded.Close, appString(R.string.text_remove_e96390), tint = colors.onSurfaceVariant,
                        modifier = Modifier.offset(x = 14.dp).size(48.dp).paperClip(CircleShape).clickable(role = Role.Button) { p.onRemoveRecent(query) }.padding(14.dp))
                }
            }
        }
        if (p.jumpBackIn.isNotEmpty()) item(key = "jump") {
            CoverShelf(appString(R.string.text_jump_back_in_1d9181), Modifier.padding(top = if (shown.recents.isEmpty()) 0.dp else 24.dp).rise(clock, 1)) {
                items(p.jumpBackIn.size) { i -> CoverAlbum(p.jumpBackIn[i]) { p.onOpen("album", p.jumpBackIn[i].id) } }
            }
        }
    }
}

@Composable
private fun Results(p: SearchParts, shown: SearchPane, tablet: Boolean) {
    val clock = rememberEntrance()
    val found = shown.state.results
    val filter = p.filterFor(found)
    val all = filter == SearchFilter.ALL
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (tablet) ((maxWidth - CoverGutter * 2) / 180.dp).toInt().coerceIn(3, 8) else 2
        val cells = Modifier.fillMaxWidth().padding(start = CoverGutter, end = CoverGutter, bottom = 20.dp)
        LazyColumn(Modifier.fillMaxSize(), state = rememberResultsPlace(shown.state, filter), contentPadding = PaddingValues(top = 8.dp, bottom = p.bottom)) {
            val hit = shown.hits.firstOrNull().takeIf { all }
            if (hit != null) item(key = "top") { TopHitRow(hit, shown.pickOf(hit), Modifier.rise(clock, 0), onOpen = { p.openHit(hit) }, onPlay = { p.playHit(hit) }) }
            if ((all || filter == SearchFilter.SONGS) && found.songs.isNotEmpty()) {
                if (all) item(key = "songs") { CoverHeading(SearchFilter.SONGS.label, Modifier.padding(top = 12.dp), onMore = { p.onFilter(SearchFilter.SONGS) }) }
                items(if (all) minOf(found.songs.size, PREVIEW_SONGS) else found.songs.size) { i -> p.SongItem(found.songs, i, Modifier.padding(horizontal = CoverGutter - if (coverSongs()) 12.dp else 8.dp)) }
            }
            fun shelf(tab: SearchFilter, any: Boolean, content: LazyListScope.() -> Unit) {
                if (all && any) item(key = tab.name) {
                    Column(Modifier.padding(top = 20.dp)) {
                        CoverHeading(tab.label, onMore = { p.onFilter(tab) })
                        Spacer(Modifier.height(4.dp))
                        LazyRow(state = rememberResultsPlace(shown.state), contentPadding = PaddingValues(horizontal = CoverGutter), horizontalArrangement = Arrangement.spacedBy(CoverGap), content = content)
                    }
                }
            }
            shelf(SearchFilter.ALBUMS, found.albums.isNotEmpty()) { items(found.albums.size) { i -> CoverAlbum(found.albums[i]) { p.onOpen("album", found.albums[i].id) } } }
            shelf(SearchFilter.ARTISTS, found.artists.isNotEmpty()) { items(found.artists.size) { i -> CoverArtist(found.artists[i]) { p.onOpen("artist", found.artists[i].id) } } }
            shelf(SearchFilter.PLAYLISTS, found.playlists.isNotEmpty()) { items(found.playlists.size) { i -> CoverPlaylist(found.playlists[i]) { p.onOpen("playlist", found.playlists[i].id) } } }
            when (filter) {
                SearchFilter.ALBUMS -> gridRows(found.albums, columns, cells, CoverGap) { album, cell -> CoverAlbum(album, cell) { p.onOpen("album", album.id) } }
                SearchFilter.ARTISTS -> gridRows(found.artists, if (tablet) columns else 3, cells, CoverGap) { artist, cell -> CoverArtist(artist, cell) { p.onOpen("artist", artist.id) } }
                SearchFilter.PLAYLISTS -> gridRows(found.playlists, columns, cells, CoverGap) { list, cell -> CoverPlaylist(list, cell) { p.onOpen("playlist", list.id) } }
                else -> Unit
            }
        }
    }
}

@Composable
private fun TopHitRow(hit: Hero, pick: RowPick?, modifier: Modifier, onOpen: () -> Unit, onPlay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Row(
        modifier.fillMaxWidth().clickable(onClick = if (pick != null) pick::toggle else onOpen).padding(start = CoverGutter, end = CoverGutter - 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(hit.art, hit.accent, Modifier.size(96.dp), corner = if (hit.kind == "artist") 96.dp else 10.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(hit.title, style = type.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(hit.label, hit.subtitle).filter { it.isNotBlank() }.joinToString(" · "), style = type.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (pick != null) PickSpot(pick, Modifier.size(48.dp))
        else CoverIcon(Icons.Rounded.PlayArrow, appString(R.string.text_play_5d12bd), onClick = onPlay)
    }
}
