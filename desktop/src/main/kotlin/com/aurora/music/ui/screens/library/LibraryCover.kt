package com.aurora.music.ui.screens.library

import androidx.compose.runtime.key
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.LibraryTabs
import com.aurora.music.data.Pin
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.localization.appString
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.label
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.CoverLine
import com.aurora.music.ui.components.CoverLines
import com.aurora.music.ui.components.CoverTab
import com.aurora.music.ui.components.CoverTabs
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.shelfColumns
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.viewmodel.LibraryUiState

// a shelf is a first look, the tab has the rest
private const val SHELF_ROWS = 24

@Composable
internal fun LibraryCoverHeader(
    state: LibraryUiState,
    stats: String?,
    compact: Boolean,
    filter: LibraryFilter,
    sort: LibrarySort,
    layout: LibraryLayout,
    canDownload: Boolean,
    tabs: LibraryTabs,
    visibleTabs: List<LibraryFilter>,
    onFilter: (LibraryFilter) -> Unit,
    onSort: (LibrarySort) -> Unit,
    onToggleLayout: () -> Unit,
    onTabs: (LibraryTabs) -> Unit,
    onSelectView: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMix: (() -> Unit)?,
    onCreate: () -> Unit,
) {
    val insets = LocalLibInsets.current
    val side = Modifier.padding(start = insets.start, end = insets.end)
    PageHeader(appString(R.string.text_library_b8100f), side, subtitle = stats) {
        HeaderAction(Icons.Filled.Search, appString(R.string.text_search_bce064), onOpenSearch)
        onOpenMix?.let { HeaderAction(Icons.Filled.GraphicEq, appString(R.string.text_mix_studio_668363), it) }
        if (state.signedIn) HeaderAction(Icons.Filled.Add, appString(R.string.text_create_playlist_62c988), onCreate)
    }
    if (state.views.size > 1) CoverTabs(side.padding(top = 8.dp)) {
        state.views.forEach { view -> CoverTab(view.displayLabel, view.id == state.view) { onSelectView(view.id) } }
    }
    Row(side.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        CoverTabs(Modifier.weight(1f)) { visibleTabs.forEach { tab -> CoverTab(tab.label, tab == filter) { onFilter(tab) } } }
        LibraryTabsMenu(tabs, canDownload, onTabs)
        if (filter != LibraryFilter.ALL && filter != LibraryFilter.DOWNLOADED) SortButton(sort, iconOnly = compact, onSort = onSort)
        if (filter != LibraryFilter.ALL && filter != LibraryFilter.SONGS && filter != LibraryFilter.DOWNLOADED) LayoutToggle(layout, onToggleLayout)
    }
}

@Composable
internal fun LibraryCoverAll(
    state: LibraryUiState,
    pins: List<Pin>,
    width: Dp,
    bottom: Dp,
    tabs: List<LibraryFilter>,
    actions: LibActions,
    tree: PlaylistFolder?,
    tiles: List<QuickTile>,
    onFilter: (LibraryFilter) -> Unit,
    onOpen: (LibRow) -> Unit,
    onSignIn: () -> Unit,
) {
    val insets = LocalLibInsets.current
    val inner = width - insets.start - insets.end
    // the playlists tab's own top level, without the sort and the liked row it adds
    val playlists = remember(state.playlists, state.smartPlaylists, tree) {
        buildRows(state, LibraryFilter.PLAYLISTS, LibrarySort.RECENT, emptyList(), tree).filterNot { it.kind == "liked" }
    }
    val albums = remember(state.albums) { state.albums.map { albumRow(it) }.distinctRows() }
    val artists = remember(state.artists) { state.artists.map { artistRow(it, 0) }.distinctRows() }
    val pinned = remember(pins) { pins.map { it.libraryRow() }.distinctRows() }
    val liked = likedRow(state)
    val hub = buildList {
        if (state.signedIn) add(QuickTile(liked.title, liked.subtitle, Icons.Rounded.Favorite, "", row = liked) { onOpen(liked) })
        addAll(tiles)
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = insets.start, end = insets.end, top = 8.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(PageMetrics.SectionGap),
    ) {
        if (hub.isNotEmpty()) item(key = "hub") {
            CoverLines(hub.size) { i, last -> key(hub[i].key) { HubLine(hub[i], actions, last) } }
        }
        if (pinned.isNotEmpty()) item(key = "pinned") {
            PageSection(appString(R.string.text_pinned_f93121)) { Shelf(pinned, insets.start, actions, onOpen) }
        }
        listOf(LibraryFilter.PLAYLISTS to playlists, LibraryFilter.ALBUMS to albums, LibraryFilter.ARTISTS to artists).forEach { (tab, rows) ->
            if (rows.isNotEmpty()) item(key = tab.name) {
                val more = tab in tabs && rows.size > shelfColumns(inner, PageMetrics.ShelfMinItemWidth)
                PageSection(tab.label, action = appString(R.string.text_see_all_2941c5).takeIf { more }, onAction = { onFilter(tab) }) {
                    Shelf(rows.take(SHELF_ROWS), insets.start, actions, onOpen)
                }
            }
        }
        if (playlists.isEmpty() && albums.isEmpty() && artists.isEmpty() && state.songs.isEmpty()) item(key = "empty") {
            val guest = !state.signedIn
            EmptyState(Icons.Filled.LibraryMusic, appString(R.string.text_nothing_here_yet_e89225), Modifier.fillMaxWidth().padding(vertical = 48.dp),
                subtitle = appString(if (guest) R.string.guest_detail else R.string.home_empty_body),
                action = appString(if (guest) R.string.guest_sign_in else R.string.home_add_source), onAction = onSignIn)
        }
    }
}

@Composable
private fun Shelf(rows: List<LibRow>, bleed: Dp, actions: LibActions, onOpen: (LibRow) -> Unit) = AdaptiveShelf(rows, bleed = bleed) { row, card ->
    // an open menu belongs to its row, wherever that moves
    key(row.kind, row.id) { Box(Modifier.width(card)) { LibCard(row, actions) { onOpen(row) } } }
}

@Composable
private fun HubLine(tile: QuickTile, actions: LibActions, last: Boolean) {
    val colors = MaterialTheme.colorScheme
    val row = tile.row
    RowMenuBox(row, actions) {
        CoverLine(
            tile.title, "", last = last, art = tile.art, onClick = tile.onClick,
            modifier = if (row != null && isSelected(row)) Modifier.background(colors.onSurface.copy(alpha = 0.08f)) else Modifier,
            lead = { square ->
                Box(square, Alignment.Center) { tile.icon?.let { Icon(it, null, tint = colors.onSurface, modifier = Modifier.size(26.dp)) } }
            },
            trailing = {
                val note = tile.count.ifBlank { if (row != null) tile.subtitle else "" }
                if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = colors.onSurfaceVariant, maxLines = 1,
                    modifier = Modifier.padding(horizontal = 4.dp))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            },
        )
    }
}
