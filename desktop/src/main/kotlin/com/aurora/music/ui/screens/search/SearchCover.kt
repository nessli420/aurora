package com.aurora.music.ui.screens.search

import androidx.compose.runtime.key
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.AlbumCard
import com.aurora.music.ui.components.ArtistCircle
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.CoverLine
import com.aurora.music.ui.components.CoverLines
import com.aurora.music.ui.components.CoverTab
import com.aurora.music.ui.components.CoverTabs
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.PlaylistCard
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.components.coverHover
import com.aurora.music.ui.components.shelfColumns
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.layout.pagePadding
import com.aurora.music.ui.playlist.PickSpot
import com.aurora.music.ui.searching.rememberResultsPlace
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable

// narrower than this and the top result goes above the songs
private val SplitMinWidth = 860.dp
private val TopWidth = 280.dp
private val TopGap = 40.dp

@Composable
internal fun SearchCover(p: SearchParts) {
    val gutter = LocalPageGutter.current
    val found = p.held?.state?.results
    val filters = remember(found) { found?.let(::filtersFor).orEmpty() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - gutter * 2
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal = gutter)) {
                PageHeader(appString(R.string.text_search_bce064))
                Field(p)
                if (p.state.sources.size > 1) CoverTabs(Modifier.padding(top = 12.dp)) {
                    p.state.sources.forEach { source -> CoverTab(source.label, source.id == p.state.selectedSource) { p.onSelectSource(source.id) } }
                }
                p.Refine()
                if (found != null && filters.isNotEmpty()) CoverTabs(Modifier.padding(top = 8.dp)) {
                    filters.forEach { filter -> CoverTab(filter.label, filter == p.filterFor(found)) { p.onFilter(filter) } }
                }
            }
            SearchBody(p, Modifier.weight(1f), idle = { Idle(p, it) }) { Results(p, it, width) }
        }
    }
}

@Composable
private fun Field(p: SearchParts) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.padding(top = 8.dp).widthIn(max = PageMetrics.SearchFieldMaxWidth).fillMaxWidth().height(48.dp)
            .paperFrame(RoundedCornerShape(12.dp), { background(colors.onSurface.copy(alpha = 0.08f)) }).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        SearchInput(p, MaterialTheme.typography.bodyLarge, Modifier.weight(1f))
        p.Toggle()
        if (p.state.query.isNotEmpty()) CoverIcon(Icons.Rounded.Close, appString(R.string.text_clear_719ea3), tint = colors.onSurfaceVariant, onClick = p.onClear)
    }
}

@Composable
private fun Idle(p: SearchParts, shown: SearchPane) {
    if (shown.recents.isEmpty() && p.jumpBackIn.isEmpty()) return SearchNotice(p, shown, Modifier.fillMaxSize())
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val gutter = LocalPageGutter.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(p.contentPadding, top = 24.dp), verticalArrangement = Arrangement.spacedBy(PageMetrics.SectionGap)) {
        if (shown.recents.isNotEmpty()) item(key = "recent") {
            PageSection(appString(R.string.text_recent_76eec7), action = appString(R.string.text_clear_719ea3), onAction = p.onClearRecents) {
                CoverLines(shown.recents.size) { i, last ->
                    val query = shown.recents[i]
                    key(query) { CoverLine(query, "", last = last, onClick = { p.onRecentClick(query) },
                        lead = { square -> Box(square, Alignment.Center) { Icon(Icons.Rounded.History, null, tint = quiet, modifier = Modifier.size(24.dp)) } },
                        trailing = { CoverIcon(Icons.Rounded.Close, appString(R.string.text_remove_e96390), tint = quiet) { p.onRemoveRecent(query) } }) }
                }
            }
        }
        if (p.jumpBackIn.isNotEmpty()) item(key = "jump") {
            PageSection(appString(R.string.text_jump_back_in_1d9181)) {
                AdaptiveShelf(p.jumpBackIn, bleed = gutter) { album, card -> AlbumCard(album, onClick = { p.onJumpBack("album", album.id) }, width = card) }
            }
        }
    }
}

@Composable
private fun Results(p: SearchParts, shown: SearchPane, width: Dp) {
    val found = shown.state.results
    val filter = p.filterFor(found)
    val songs = found.songs
    val hit = remember(shown) { topHit(shown.state.query, found) }
    val gap = when (filter) {
        SearchFilter.ALL -> PageMetrics.SectionGap
        SearchFilter.SONGS -> 0.dp
        else -> 24.dp
    }
    LazyColumn(Modifier.fillMaxSize(), state = rememberResultsPlace(shown.state, filter), contentPadding = pagePadding(p.contentPadding, top = 24.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (filter != SearchFilter.ALL) {
            oneKind(filter, found, width, p)
            return@LazyColumn
        }
        if (hit != null) item(key = "top") {
            val list: @Composable () -> Unit = {
                Column {
                    SectionHeader(appString(R.string.text_songs_e1404b),
                        action = appString(R.string.text_see_all_2941c5).takeIf { songs.size > p.topSongs }, onAction = { p.onFilter(SearchFilter.SONGS) })
                    Spacer(Modifier.height(PageMetrics.HeaderToContent))
                    repeat(songs.size.coerceAtMost(p.topSongs)) { p.Track(songs, it) }
                }
            }
            if (width >= SplitMinWidth && songs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(TopGap)) {
                Box(Modifier.width(TopWidth)) { Top(p, hit, songs, tall = true) }
                Box(Modifier.weight(1f)) { list() }
            } else Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                Top(p, hit, songs, tall = false)
                if (songs.isNotEmpty()) list()
            }
        }
        if (found.artists.isNotEmpty()) item(key = "artists") {
            Shelf(SearchFilter.ARTISTS, found.artists, shown, width, p) { artist, card -> ArtistCircle(artist, onClick = { p.onOpenDetail("artist", artist.id) }, width = card) }
        }
        if (found.albums.isNotEmpty()) item(key = "albums") {
            Shelf(SearchFilter.ALBUMS, found.albums, shown, width, p) { album, card -> AlbumCard(album, onClick = { p.onOpenDetail("album", album.id) }, width = card) }
        }
        if (found.playlists.isNotEmpty()) item(key = "playlists") {
            Shelf(SearchFilter.PLAYLISTS, found.playlists, shown, width, p) { playlist, card -> PlaylistCard(playlist, onClick = { p.onOpenDetail("playlist", playlist.id) }, width = card) }
        }
    }
}

@Composable
private fun <T> Shelf(kind: SearchFilter, items: List<T>, shown: SearchPane, width: Dp, p: SearchParts, card: @Composable (T, Dp) -> Unit) {
    val more = items.size > shelfColumns(width, PageMetrics.ShelfMinItemWidth)
    PageSection(kind.label, action = appString(R.string.text_see_all_2941c5).takeIf { more }, onAction = { p.onFilter(kind) }) {
        AdaptiveShelf(items, bleed = LocalPageGutter.current, state = rememberResultsPlace(shown.state), itemContent = card)
    }
}

// the best match as a cover with its name, under it or beside it
@Composable
private fun Top(p: SearchParts, hit: TopHit, songs: List<Song>, tall: Boolean) {
    val type = MaterialTheme.typography
    val pick = p.pickOf(hit, songs)
    val cover: @Composable (Dp) -> Unit = { size ->
        Artwork(hit.art, hit.accent, Modifier.size(size).paperClip(if (hit.round) CircleShape else RoundedCornerShape(12.dp)), corner = 0.dp)
    }
    val words: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(hit.title, style = type.headlineSmall, maxLines = if (tall) 2 else 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(hit.type, hit.line).filter { it.isNotBlank() }.joinToString(" · "), style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val key: @Composable () -> Unit = { if (pick != null) PickSpot(pick, Modifier.size(44.dp)) else p.play(hit, songs)?.let { Play(it) } }
    val open = Modifier.fillMaxWidth().pressClickable { if (pick != null) pick.toggle() else p.open(hit, songs) }.pointerHoverIcon(PointerIcon.Hand).coverHover(hit.art)
    Column {
        SectionHeader(appString(R.string.search_top_result))
        Spacer(Modifier.height(PageMetrics.HeaderToContent))
        if (tall) Column(open) {
            cover(208.dp)
            Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                words(Modifier.weight(1f))
                key()
            }
        } else Row(open, Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            cover(104.dp)
            words(Modifier.weight(1f))
            key()
        }
    }
}

@Composable
private fun Play(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = appString(R.string.text_play_5d12bd)
    Box(
        Modifier.size(44.dp).paperFrame(CircleShape, { background(colors.inverseSurface) }, fill = PaperTokens.rose)
            .pressClickable(onClickLabel = label, role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.PlayArrow, label, tint = if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface, modifier = Modifier.size(24.dp)) }
}
