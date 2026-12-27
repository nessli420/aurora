package com.aurora.music.ui.screens.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.Pin
import com.aurora.music.localization.appString
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.label
import com.aurora.music.ui.artwork.LikedSongsArtwork
import com.aurora.music.ui.components.CoverAlbum
import com.aurora.music.ui.components.CoverArtist
import com.aurora.music.ui.components.CoverCard
import com.aurora.music.ui.components.CoverCardWidth
import com.aurora.music.ui.components.CoverChoice
import com.aurora.music.ui.components.CoverCorner
import com.aurora.music.ui.components.CoverGap
import com.aurora.music.ui.components.CoverGutter
import com.aurora.music.ui.components.CoverHeading
import com.aurora.music.ui.components.CoverIcon
import com.aurora.music.ui.components.CoverShelf
import com.aurora.music.ui.components.CoverTitle
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.coverHairline
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.screens.home.rememberEntrance
import com.aurora.music.ui.screens.home.rise
import com.aurora.music.ui.theme.Motion
import com.aurora.music.util.accentFor
import com.aurora.music.viewmodel.LibraryUiState

private const val GRID_ALBUMS = 12
private const val SHELF_ITEMS = 20

@Composable
internal fun LibraryCoverHeader(
    state: LibraryUiState,
    username: String,
    filter: LibraryFilter,
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onCreate: () -> Unit,
    onSelectView: (String) -> Unit,
    onFilter: (LibraryFilter) -> Unit,
) {
    val hub = filter == LibraryFilter.ALL
    Row(Modifier.fillMaxWidth().padding(start = if (hub) CoverGutter else 8.dp, end = if (hub) CoverGutter else 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!hub) CoverIcon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36)) { onFilter(LibraryFilter.ALL) }
        CoverTitle(if (hub) appString(R.string.text_library_b8100f) else filter.label, Modifier.weight(1f))
        CoverIcon(Icons.Rounded.Search, appString(R.string.text_search_bce064), onClick = onOpenSearch)
        if (state.signedIn) CoverIcon(Icons.Rounded.Add, appString(R.string.text_create_playlist_62c988), onClick = onCreate)
        if (hub) {
            Spacer(Modifier.width(4.dp))
            LibraryAvatar(username, onOpenDrawer)
        }
    }
    if (state.views.size > 1) CoverChoice(state.views.map { it.id to it.displayLabel }, state.view, Modifier.padding(horizontal = CoverGutter), onSelect = onSelectView)
}

@Composable
internal fun LibraryCoverAll(
    state: LibraryUiState,
    pins: List<Pin>,
    bottom: Dp,
    columns: Int,
    tabs: List<LibraryFilter>,
    actions: LibActions,
    tiles: List<QuickTile>,
    onFilter: (LibraryFilter) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    onOpenMix: () -> Unit,
    onCustomizeTabs: () -> Unit,
    onSignIn: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var more by rememberSaveable { mutableStateOf(false) }
    val playlists = remember(state.playlists, state.smartPlaylists) {
        buildRows(state, LibraryFilter.PLAYLISTS, LibrarySort.RECENT, emptyList()).filterNot { it.kind == "liked" }.take(SHELF_ITEMS)
    }
    val albums = remember(state.albums) { state.albums.distinctBy { it.id.ifBlank { it } }.take(GRID_ALBUMS) }
    val customize = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onCustomizeTabs() }
    val main = buildList {
        tabs.filter { it != LibraryFilter.ALL }.forEach { tab -> add(QuickTile(tab.label, "", tabIcon(tab), onLongClick = customize) { onFilter(tab) }) }
        // 0 doubles as not counted yet, so no number rather than a wrong 0
        if (state.signedIn) add(QuickTile(appString(R.string.text_liked_songs_58c3a9), "", Icons.Filled.Favorite, likedSongs = true,
            count = if (state.likedSongCount > 0) state.likedSongCount.toString() else "", onLongClick = actions.onOpenAllLiked, menu = actions.likedPicker) { onOpenDetail("liked", state.likedId) })
    }
    // downloads already stand in the main list when their tab is shown
    val extra = tiles.filterNot { LibraryFilter.DOWNLOADED in tabs && it.icon == tabIcon(LibraryFilter.DOWNLOADED) } +
        QuickTile(appString(R.string.text_mix_studio_668363), "", Icons.Filled.Apps, onClick = onOpenMix) +
        QuickTile(appString(R.string.library_tabs_customize), "", Icons.Filled.Tune, onClick = onCustomizeTabs)
    val clock = rememberEntrance()
    val tablet = LocalWindowLayout.current.useNavigationRail
    LazyVerticalGrid(
        columns = if (tablet) GridCells.Adaptive((360f / columns).coerceAtLeast(120f).dp) else GridCells.Fixed(columns),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = CoverGutter, end = CoverGutter, bottom = bottom),
        horizontalArrangement = Arrangement.spacedBy(CoverGap),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        wide("list") {
            Column(Modifier.rise(clock, 0)) {
                HubRows(main, tablet)
                val turn by animateFloatAsState(if (more) 180f else 0f, Motion.state(), label = "moreArrow")
                HubRow(QuickTile(appString(R.string.text_more_4bab2d), "", Icons.Filled.MoreHoriz) { more = !more }, Modifier.bleed(CoverGutter), last = !more) {
                    Icon(Icons.Rounded.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = turn })
                }
                AnimatedVisibility(more) { Column { HubRows(extra, tablet, end = true) } }
            }
        }
        if (pins.isNotEmpty()) wide("pinned") {
            CoverShelf(appString(R.string.text_pinned_f93121), Modifier.bleed(CoverGutter).rise(clock, 1)) {
                items(pins.size) { i ->
                    val pin = pins[i]
                    CoverCard(pin.title, pin.kind.localizedMediaType(), pin.coverUrl, accentFor(pin.id), Modifier.width(120.dp), circle = pin.kind == "artist",
                        item = pin.asCollection(), onOpen = onOpenDetail, picture = if (pin.kind == "liked") ({ LikedSongsArtwork(it, corner = CoverCorner) }) else null) { onOpenDetail(pin.kind, pin.id) }
                }
            }
        }
        if (playlists.isEmpty() && albums.isEmpty() && state.artists.isEmpty() && state.songs.isEmpty()) wide("empty") {
            val guest = !state.signedIn
            EmptyState(Icons.Filled.LibraryMusic, appString(R.string.text_nothing_here_yet_e89225), Modifier.fillMaxWidth(),
                subtitle = appString(if (guest) R.string.guest_detail else R.string.home_empty_body),
                action = appString(if (guest) R.string.guest_sign_in else R.string.home_add_source), onAction = onSignIn)
        }
        fun opens(tab: LibraryFilter): (() -> Unit)? = if (tab in tabs) ({ onFilter(tab) }) else null
        if (playlists.isNotEmpty()) wide("playlists") {
            CoverShelf(LibraryFilter.PLAYLISTS.label, Modifier.bleed(CoverGutter).rise(clock, 2), opens(LibraryFilter.PLAYLISTS)) {
                items(playlists.size) { i ->
                    val row = playlists[i]
                    CoverCard(row.title, row.subtitle, row.art, row.accent, Modifier.width(CoverCardWidth), item = row.asCollection(), onOpen = onOpenDetail) { onOpenDetail(row.kind, row.id) }
                }
            }
        }
        if (state.artists.isNotEmpty()) wide("artists") {
            CoverShelf(LibraryFilter.ARTISTS.label, Modifier.bleed(CoverGutter), opens(LibraryFilter.ARTISTS)) {
                items(minOf(state.artists.size, SHELF_ITEMS)) { i -> CoverArtist(state.artists[i]) { onOpenDetail("artist", state.artists[i].id) } }
            }
        }
        if (albums.isNotEmpty()) {
            wide("albums") { CoverHeading(LibraryFilter.ALBUMS.label, Modifier.bleed(CoverGutter), opens(LibraryFilter.ALBUMS)) }
            items(albums.size, contentType = { "album" }) { i -> CoverAlbum(albums[i], Modifier) { onOpenDetail("album", albums[i].id) } }
        }
    }
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

// a tablet has room for two rows next to each other
@Composable
private fun HubRows(tiles: List<QuickTile>, tablet: Boolean, end: Boolean = false) {
    val rows = tiles.chunked(if (tablet) 2 else 1)
    rows.forEachIndexed { i, row ->
        Row(Modifier.bleed(CoverGutter)) {
            row.forEach { HubRow(it, Modifier.weight(1f), last = end && i == rows.lastIndex) }
            if (tablet && row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun HubRow(tile: QuickTile, modifier: Modifier = Modifier, last: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val hold = appString(if (tile.likedSongs) R.string.liked_sources_choose else R.string.library_tabs_customize)
    Row(
        modifier.combinedClickable(role = Role.Button, onClick = tile.onClick, onLongClick = tile.onLongClick, onLongClickLabel = tile.onLongClick?.let { hold })
            .padding(horizontal = CoverGutter).then(if (last) Modifier else Modifier.coverHairline(40.dp)).heightIn(min = 52.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box { tile.menu?.invoke() }
        Icon(tile.icon, null, tint = colors.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Text(tile.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (tile.count.isNotBlank() && tile.count != "0") Text(tile.count, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(start = 12.dp, end = 4.dp))
        if (trailing != null) trailing() else Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
    }
}
