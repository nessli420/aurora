package com.aurora.music.ui.screens.library

import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Layers
import com.aurora.music.ui.playlist.DeletePlaylistDialog
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PlayCircle
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.fade

import com.aurora.music.localization.appPlural

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import com.aurora.music.data.ThemeStyle
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.model.LibrarySort
import com.aurora.music.model.Song
import com.aurora.music.ui.components.HoverTooltip
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.artwork.LikedSongsArtwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.SongListHeader
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.components.wheelScrollsHorizontally
import com.aurora.music.ui.offline.DownloadedLibraryTab
import com.aurora.music.ui.offline.offlineDetail
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.screenEnter
import com.aurora.music.ui.theme.PressScaleIndication
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.util.accentFor
import com.aurora.music.viewmodel.LibraryUiState
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import com.aurora.music.data.accent
import com.aurora.music.data.ALL_LIBRARY_VIEW
import com.aurora.music.data.LIKE_BUCKET
import com.aurora.music.data.LibraryViewChoice
import com.aurora.music.data.likeWindow
import com.aurora.music.model.accent
import com.aurora.music.model.label
import com.aurora.music.ui.theme.themedCorner

internal val LocalLibrarySelection = compositionLocalOf<String?> { null }

internal data class LibInsets(val start: Dp, val end: Dp)

internal val LocalLibInsets = compositionLocalOf { LibInsets(24.dp, 24.dp) }

private val RowInset = 8.dp
private val RailReserve = 40.dp
private val ListArt = 44.dp
private val CellGap = 12.dp
private val ColumnGap = 16.dp
private val ActionSize = 36.dp
private val TileGap = 12.dp
private val TileMinWidth = 260.dp
private val CompactTileMinWidth = 170.dp
private val TileArt = 40.dp
private val SplitCardMin = 116.dp
private val CompactWidth = 720.dp
private val RailLetter = 12.dp

internal fun Modifier.onSecondaryPress(onPress: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                onPress(event.changes.first().position)
            }
        }
    }
}

@Composable
internal fun isSelected(row: LibRow): Boolean = LocalLibrarySelection.current == "${row.kind}:${row.id}"

internal data class LibRow(
    val title: String,
    val subtitle: String,
    val art: String,
    val accent: Color,
    val id: String,
    val kind: String,
    val circle: Boolean = false,
    val menu: Boolean = true,
    val badge: String = "",
    val sortPlayCount: Int = 0,
    val sortRecencySec: Long = 0,
    val detail: String = subtitle,
    val cells: List<String> = emptyList(),
    // drawn instead of artwork, as for a playlist folder
    val icon: ImageVector? = null,
)

internal class TableColumn(val label: String, val weight: Float = 0f, val width: Dp = 0.dp)

internal fun LibRow.gridKey(index: Int): String = if (id.isBlank()) "$kind[$index]" else "$kind:$id"

// a service can list an entry twice, and a lazy list crashes on a repeated key
internal fun List<LibRow>.distinctRows(): List<LibRow> {
    val seen = HashSet<String>()
    return filterIndexed { i, row -> seen.add(row.gridKey(i)) }
}

internal fun likedRow(state: LibraryUiState) = LibRow(appString(R.string.text_liked_songs_58c3a9),
    if (state.likedSongCount > 0) appPlural(R.plurals.track_count, state.likedSongCount) else "", "", accentFor("liked"), state.likedId, "liked")

internal fun com.aurora.music.data.Pin.libraryRow() = LibRow(title, subtitle.ifBlank { kindLabel(kind) },
    if (kind == "liked") "" else coverUrl, accentFor(id), id, kind, circle = kind == "artist")

@Composable
internal fun LibRow.LibraryArtwork(modifier: Modifier, corner: Dp) {
    if (kind == "liked") LikedSongsArtwork(modifier, corner = corner)
    else Artwork(art, accent, modifier, corner = corner)
}

internal class LibActions(
    val onOpenLiked: (String) -> Unit,
    val isLiked: (String) -> Boolean,
    val onPlay: (LibRow) -> Unit,
    val onShuffle: (LibRow) -> Unit,
    val onQueue: (LibRow) -> Unit,
    val onToggleLike: (LibRow) -> Unit,
    val onDelete: (LibRow) -> Unit,
    val onEditSmart: (LibRow) -> Unit,
    val onDeleteSmart: (LibRow) -> Unit,
    val onExport: (LibRow) -> Unit,
    val prompt: (FolderPrompt) -> Unit = {},
    // the folder a playlist sits in ("" at the top), null where it can't be filed
    val folderOf: (String) -> String? = { null },
    val isFollowed: (String) -> Boolean = { false },
    val onToggleFollow: (LibRow) -> Unit = {},
)

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun LibraryScreen(
    contentPadding: PaddingValues,
    state: LibraryUiState,
    username: String,
    likedIds: Set<String>,
    currentSongId: String,
    isPlaying: Boolean,
    onFilter: (LibraryFilter) -> Unit,
    onTabs: (com.aurora.music.data.LibraryTabs) -> Unit = {},
    onSort: (LibrarySort) -> Unit,
    onToggleLayout: () -> Unit,
    onOpenDrawer: () -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    downloadedIds: Set<String>,
    onDownload: (Song) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMix: (() -> Unit)? = null,
    onCreatePlaylist: suspend (name: String, description: String, target: String?) -> Boolean,
    playlistTargets: () -> List<com.aurora.music.data.PlaylistTarget> = { emptyList() },
    onSelectView: (String) -> Unit = {},
    onCreateSmart: () -> Unit,
    onEditSmart: (String) -> Unit,
    onDeleteSmart: (String) -> Unit,
    onImportM3u: () -> Unit,
    onExportPlaylist: (String, String, String) -> Unit,
    onOpenFolders: () -> Unit,
    onOpenRadio: (() -> Unit)? = null,
    onOpenPodcasts: (() -> Unit)? = null,
    onOpenAudiobooks: () -> Unit = {},
    onOpenYouTubeDownload: (() -> Unit)? = null,
    onAiDj: (() -> Unit)? = null,
    aiDjDetail: String = "",
    onPlayCollection: (String, String) -> Unit,
    onShuffleCollection: (String, String) -> Unit,
    onQueueCollection: (String, String) -> Unit,
    onToggleLikeKind: (String, String) -> Unit,
    onDeletePlaylist: (String) -> Unit,
    canDownload: Boolean = true,
    pins: List<com.aurora.music.data.Pin> = emptyList(),
    onEditTags: ((Song) -> Unit)? = null,
    serverTagEditing: Boolean = false,
    onLoadMoreSongs: () -> Unit = {},
    // the whole library, for selecting all of it while it is still loading
    onAllSongs: (suspend () -> List<Song>)? = null,
    // songs-tab playback covers the whole library, not just the scrolled-in rows
    onPlayAllSongs: (shuffle: Boolean) -> Unit = {},
    onPlaySong: (Song) -> Unit = {},
    // the songs near the scroll position, which is what shows likes made on another account
    onVisibleSongs: (List<Song>) -> Unit = {},
    selectedItem: String? = null,
    folderEdits: FolderEdits? = null,
    onSignIn: () -> Unit = {},
    sourceLabel: String = "",
    // every source's followed artists, one row each
    followed: List<com.aurora.music.model.Artist> = emptyList(),
    followedIds: Set<String> = emptySet(),
    onToggleFollow: (com.aurora.music.model.Artist) -> Unit = {},
) {
    val gutter = LocalPageGutter.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val paneWidth = maxWidth
    val compact = paneWidth < CompactWidth
    val room = ((paneWidth - 400.dp) / 640.dp).coerceIn(0f, 1f)
    val insets = LibInsets(gutter, if (selectedItem != null) lerp(16.dp, gutter, room) else gutter)
    CompositionLocalProvider(LocalLibrarySelection provides selectedItem, LocalLibInsets provides insets) {
    var showCreate by remember { mutableStateOf(false) }
    val tabPrefs = LocalUiPrefs.current.libraryTabs
    val hasDownloads = state.downloads.songs.isNotEmpty() || state.downloads.collections.isNotEmpty()
    val visibleTabs = tabPrefs.visible.filter { canDownload || hasDownloads || it != LibraryFilter.DOWNLOADED }.ifEmpty { listOf(LibraryFilter.ALL) }
    val pageLayout = LocalUiPrefs.current.pageLayout
    val console = pageLayout == com.aurora.music.data.PageLayout.CONSOLE
    // console's pane of tabs needs the room classic's labelled tabs do
    val browser = console && !compact
    // a hidden tab never stays on screen; console's hub is the all tab, so that one always can
    val filter = state.filter.takeIf { it in visibleTabs || console && it == LibraryFilter.ALL ||
        it == LibraryFilter.DOWNLOADED && (canDownload || hasDownloads) } ?: if (console) LibraryFilter.ALL else visibleTabs.first()
    val sort = state.sort
    val layout = state.layout
    val cardMin = cardMinWidth(LocalUiPrefs.current.libraryColumns, room)
    val tree = state.playlistFolders.takeIf { folderEdits != null }
    var openFolder by rememberSaveable(state.view) { mutableStateOf<String?>(null) }
    // a folder deleted or moved away meanwhile drops back to the top
    val folder = openFolder?.let { tree?.find(it) }.takeIf { filter == LibraryFilter.PLAYLISTS }
    var prompt by remember { mutableStateOf<FolderPrompt?>(null) }
    var deleting by remember { mutableStateOf<LibRow?>(null) }
    // registered before the folder handler, so back leaves an open folder first
    androidx.compose.ui.backhandler.BackHandler(enabled = console && compact && filter != LibraryFilter.ALL && selectedItem == null) { onFilter(LibraryFilter.ALL) }
    androidx.compose.ui.backhandler.BackHandler(enabled = folder != null) { openFolder = tree?.parentOf(folder?.id.orEmpty())?.id?.ifEmpty { null } }
    var followingOnly by rememberSaveable { mutableStateOf(false) }
    val places = rememberSaveableStateHolder()
    val openFollowed = { followingOnly = true; onFilter(LibraryFilter.ARTISTS) }
    val actions = remember(likedIds, onPlayCollection, onShuffleCollection, onQueueCollection, onToggleLikeKind,
        onDeletePlaylist, onEditSmart, onDeleteSmart, onExportPlaylist, tree, followedIds, onToggleFollow) {
        LibActions(
            onOpenLiked = { id -> onOpenDetail("liked", id) },
            isLiked = { id -> likedIds.contains(id) },
            onPlay = { r -> onPlayCollection(r.id, r.kind) },
            onShuffle = { r -> onShuffleCollection(r.id, r.kind) },
            onQueue = { r -> onQueueCollection(r.id, r.kind) },
            onToggleLike = { r -> onToggleLikeKind(r.id, r.kind) },
            onDelete = { deleting = it },
            onEditSmart = { r -> onEditSmart(r.id) },
            onDeleteSmart = { deleting = it },
            onExport = { r -> onExportPlaylist(r.id, r.kind, r.title) },
            prompt = { prompt = it },
            folderOf = { id -> tree?.folderOf(id)?.id },
            isFollowed = { id -> id in followedIds },
            onToggleFollow = { r -> onToggleFollow(com.aurora.music.model.Artist(r.id, r.title, r.art, 0)) },
        )
    }
    if (folderEdits != null) prompt?.let { FolderPromptDialog(it, tree, folderEdits) { prompt = null } }
    deleting?.let { row ->
        DeletePlaylistDialog(row.title, onDismiss = { deleting = null }) { if (row.kind == "smart") onDeleteSmart(row.id) else onDeletePlaylist(row.id) }
    }
    val open: (LibRow) -> Unit = { r ->
        when (r.kind) {
            "folder" -> openFolder = r.id
            "folders" -> onOpenFolders()
            "radio" -> onOpenRadio?.invoke()
            "podcasts" -> onOpenPodcasts?.invoke()
            else -> onOpenDetail(r.kind, r.id)
        }
    }

    val consoleTiles = { collectionTiles(state, canDownload, onFilter, onOpenFolders, onOpenRadio, onOpenPodcasts, onOpenYouTubeDownload, onAiDj, aiDjDetail, followed.size, openFollowed, onOpenAudiobooks) }
    LibraryConsoleFrame(console, browser, contentPadding, side = { modifier ->
        LibraryConsoleSide(state, sourceLabel, filter, visibleTabs, consoleTiles(), actions, modifier, onFilter, onSelectView, open, onOpenMix)
    }) {
        val stats = if (compact) null else buildList {
            if (state.playlists.isNotEmpty() || state.smartPlaylists.isNotEmpty()) add(appPlural(R.plurals.playlist_count, (state.playlists.size + state.smartPlaylists.size)))
            if (state.albums.isNotEmpty()) add(appPlural(R.plurals.album_count, (state.albums.size)))
            if (state.artists.isNotEmpty()) add(appPlural(R.plurals.artist_count, (state.artists.size)))
        }.joinToString("  ·  ")
        // each page layout brings its own header and tab control
        when (pageLayout) {
            com.aurora.music.data.PageLayout.SPOTLIGHT -> LibrarySpotlightHeader(state, stats, paneWidth, compact, filter, sort, layout, canDownload, tabPrefs, visibleTabs,
                onFilter, onSort, onToggleLayout, onTabs, onSelectView, onOpenSearch, onOpenMix, onCreate = { showCreate = true })
            com.aurora.music.data.PageLayout.CONSOLE -> LibraryConsoleHeader(state, sourceLabel, browser, paneWidth >= 1000.dp, filter, sort, layout, canDownload, tabPrefs,
                onFilter, onSort, onToggleLayout, onTabs, onSelectView, onOpenSearch, onCreate = { showCreate = true })
            com.aurora.music.data.PageLayout.DRIFT -> LibraryDriftHeader(state, stats, paneWidth, compact, filter, sort, layout, canDownload, tabPrefs, visibleTabs,
                onFilter, onSort, onToggleLayout, onTabs, onSelectView, onOpenSearch, onOpenMix, onCreate = { showCreate = true })
            else -> {
                PageHeader(
                    appString(R.string.text_library_b8100f),
                    Modifier.padding(start = insets.start, end = (insets.end - RowInset).coerceAtLeast(0.dp)),
                    subtitle = stats,
                ) {
                    HeaderAction(Icons.Filled.Search, appString(R.string.text_search_bce064), onOpenSearch)
                    onOpenMix?.let { HeaderAction(Icons.Filled.GraphicEq, appString(R.string.text_mix_studio_668363), it) }
                    if (state.signedIn) HeaderAction(Icons.Filled.Add, appString(R.string.text_create_playlist_62c988)) { showCreate = true }
                }
                if (state.views.size > 1) LibraryViewTabs(state.views, state.view, onSelectView)
                LibraryToolbar(filter, sort, layout, canDownload, compact, onFilter, onSort, onToggleLayout, tabPrefs, visibleTabs, onTabs)
            }
        }

        if (showCreate) {
            CreatePlaylistDialog(
                targets = remember { playlistTargets() },
                onCreate = onCreatePlaylist,
                onCreateSmart = { showCreate = false; onCreateSmart() },
                onImportM3u = { showCreate = false; onImportM3u() },
                onDismiss = { showCreate = false },
                onNewFolder = if (tree == null) null else ({ showCreate = false; prompt = FolderPrompt.Create(folder?.id.orEmpty()) }),
            )
        }

        val bottom = if (browser) 12.dp else contentPadding.calculateBottomPadding() + 24.dp

        if (filter != LibraryFilter.DOWNLOADED && state.loading && state.albums.isEmpty() && state.playlists.isEmpty() && state.songs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                com.aurora.music.ui.components.LottieLoader(modifier = Modifier.size(72.dp))
            }
            return@LibraryConsoleFrame
        }

        // the downloads keep an order of their own, so they are asked about together
        if (filter == LibraryFilter.DOWNLOADED) LaunchedEffect(state.downloads.songs) { onVisibleSongs(state.downloads.songs) }

        // every tab, folder and order keeps its place in the list while another one shows
        val place = "${state.view}/$filter"
        places.SaveableStateProvider(place) {
        when (filter) {
            LibraryFilter.ALL -> when (pageLayout) {
                com.aurora.music.data.PageLayout.SPOTLIGHT -> LibrarySpotlightAll(
                    state = state, pins = pins, width = paneWidth, compact = compact, bottom = bottom, cardMin = cardMin, actions = actions,
                    // a folder opens where the playlists tab shows it
                    tree = tree.takeIf { LibraryFilter.PLAYLISTS in visibleTabs },
                    tiles = collectionTiles(state, canDownload, onFilter, onOpenFolders, onOpenRadio, onOpenPodcasts, onOpenYouTubeDownload, onAiDj, aiDjDetail, followed.size, openFollowed, onOpenAudiobooks),
                    onOpen = { row -> open(row); if (row.kind == "folder") onFilter(LibraryFilter.PLAYLISTS) }, onSignIn = onSignIn,
                )
                com.aurora.music.data.PageLayout.CONSOLE -> LibraryConsoleAll(
                    state = state, pins = pins, browser = browser, bottom = bottom, tabs = visibleTabs, actions = actions,
                    tree = tree.takeIf { LibraryFilter.PLAYLISTS in visibleTabs }, tiles = consoleTiles(), onFilter = onFilter,
                    onOpen = { row -> open(row); if (row.kind == "folder") onFilter(LibraryFilter.PLAYLISTS) }, onOpenMix = onOpenMix, onSignIn = onSignIn,
                )
                com.aurora.music.data.PageLayout.DRIFT -> LibraryDriftAll(
                    state = state, pins = pins, width = paneWidth, bottom = bottom, tabs = visibleTabs, actions = actions,
                    tree = tree.takeIf { LibraryFilter.PLAYLISTS in visibleTabs }, tiles = consoleTiles(), onFilter = onFilter,
                    onOpen = { row -> open(row); if (row.kind == "folder") onFilter(LibraryFilter.PLAYLISTS) }, onSignIn = onSignIn,
                )
                else -> AllOverview(
                    state = state, pins = pins, canDownload = canDownload, bottom = bottom, cardMin = cardMin, actions = actions,
                    onFilter = onFilter, onOpen = open,
                    onOpenFolders = onOpenFolders, onOpenRadio = onOpenRadio, onOpenPodcasts = onOpenPodcasts, onOpenAudiobooks = onOpenAudiobooks, onOpenYouTubeDownload = onOpenYouTubeDownload,
                    onAiDj = onAiDj, aiDjDetail = aiDjDetail, followedCount = followed.size, onOpenFollowed = openFollowed,
                )
            }
            LibraryFilter.SONGS -> SongsTab(
                state = state, sort = sort, likedIds = likedIds, currentSongId = currentSongId, isPlaying = isPlaying,
                bottom = bottom, canDownload = canDownload, downloadedIds = downloadedIds, onVisibleSongs = onVisibleSongs,
                onAddToQueue = onAddToQueue, onPlayNext = onPlayNext, onToggleLike = onToggleLike,
                onOpenDetail = onOpenDetail, onDownload = onDownload, onRemoveDownload = onRemoveDownload,
                onEditTags = onEditTags, serverTagEditing = serverTagEditing, onLoadMoreSongs = onLoadMoreSongs, onAllSongs = onAllSongs,
                onPlayAllSongs = onPlayAllSongs, onPlaySong = onPlaySong,
            )
            LibraryFilter.DOWNLOADED -> DownloadedLibraryTab(
                state.downloads, state.view, com.aurora.music.desktop.ui.LocalDesktopContainer.current.settingsStore,
                insets.start, insets.end, bottom, likedIds, currentSongId, isPlaying, onPlayAll, onToggleLike, onPlayNext,
                onAddToQueue, onRemoveDownload, onOpenDetail, onEditTags, serverTagEditing,
            ) { collections ->
                val rows = remember(collections) {
                    collections.map { LibRow(it.title, it.offlineDetail(), it.coverUrl, it.accent, it.id, it.kind) }.distinctRows()
                }
                RowsContent(rows, emptyList(), layout, cardMin, LibrarySort.ALPHABETICAL, bottom, actions, open)
            }
            else -> {
                if (folder != null) FolderHeader(folder, actions) { openFolder = tree?.parentOf(folder.id)?.id?.ifEmpty { null } }
                val followedOnly = followed.takeIf { filter == LibraryFilter.ARTISTS && followingOnly }
                if (filter == LibraryFilter.ARTISTS) Row(Modifier.fillMaxWidth().padding(horizontal = insets.start), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilterChip(!followingOnly, { followingOnly = false }, label = { Text(appString(R.string.text_all_6a7208)) })
                    androidx.compose.material3.FilterChip(followingOnly, { followingOnly = true }, label = { Text(appString(R.string.followed_artists)) },
                        leadingIcon = { Icon(Icons.Filled.Group, null, Modifier.size(18.dp)) })
                }
                val rows = remember(state, filter, sort, pins, tree, folder, followedOnly) { buildRows(state, filter, sort, pins, tree, folder, followedOnly) }
                places.SaveableStateProvider("$place/${folder?.id}/$sort/$followingOnly") {
                if (rows.isEmpty() && folder != null) {
                    EmptyHint(Icons.Filled.Folder, appString(R.string.text_nothing_in_this_folder_d2a003), "")
                } else if (rows.isEmpty() && followedOnly != null) {
                    EmptyHint(Icons.Filled.Group, appString(R.string.followed_artists), appString(R.string.followed_artists_empty))
                } else if (rows.isEmpty()) {
                    EmptyHint(tabIcon(filter), appString(R.string.text_nothing_here_yet_e89225), appString(R.string.text_your_will_show_up_once_the_server_has_some_ced31f, (filter.label.lowercase())))
                } else {
                    // keyed rows would follow the first one into the middle of a new order
                    key(filter, folder?.id, sort, followedOnly != null) { Box(Modifier.fillMaxSize().screenEnter(folder?.id)) { RowsContent(rows, tableColumns(filter), layout, cardMin, sort, bottom, actions, open) } }
                }
                }
            }
        }
        }
    }
    }
    }
}

private fun cardMinWidth(columns: Int, room: Float): Dp = when (columns.coerceIn(2, 4)) {
    3 -> lerp(96.dp, 148.dp, room)
    4 -> lerp(80.dp, 128.dp, room)
    else -> lerp(SplitCardMin, PageMetrics.ShelfMinItemWidth, room)
}

@Composable
private fun tableColumns(filter: LibraryFilter): List<TableColumn> = when (filter) {
    LibraryFilter.ALBUMS -> listOf(
        TableColumn(appString(R.string.text_artist_6c3f3d), weight = 0.33f),
        TableColumn(appString(R.string.text_year_879e32), width = 72.dp),
        TableColumn(appString(R.string.text_tracks_3dd1a4), width = 72.dp),
    )
    LibraryFilter.ARTISTS -> listOf(TableColumn(appString(R.string.text_albums_4c45e7), width = 88.dp))
    LibraryFilter.PLAYLISTS -> listOf(TableColumn(appString(R.string.text_tracks_3dd1a4), width = 72.dp))
    else -> emptyList()
}

@Composable
internal fun HeaderAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
        Icon(icon, label)
    }
}

internal fun tabIcon(f: LibraryFilter): ImageVector = when (f) {
    LibraryFilter.ALL -> Icons.Filled.Apps
    LibraryFilter.PLAYLISTS -> Icons.AutoMirrored.Filled.QueueMusic
    LibraryFilter.ALBUMS -> Icons.Filled.Album
    LibraryFilter.ARTISTS -> Icons.Filled.Person
    LibraryFilter.SONGS -> Icons.Filled.MusicNote
    LibraryFilter.DOWNLOADED -> Icons.Filled.Download
}

internal val LibraryViewChoice.displayLabel: String
    get() = if (id == ALL_LIBRARY_VIEW) appString(R.string.text_all_6a7208) else label

@Composable
private fun LibraryViewTabs(views: List<LibraryViewChoice>, selected: String, onSelect: (String) -> Unit) {
    val insets = LocalLibInsets.current
    val scroll = rememberLazyListState()
    LazyRow(
        Modifier.fillMaxWidth().height(48.dp).wheelScrollsHorizontally(scroll),
        scroll,
        contentPadding = PaddingValues(start = (insets.start - 10.dp).coerceAtLeast(0.dp), end = insets.end),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(views.size) { i ->
            val view = views[i]
            val icon = when (view.id) {
                ALL_LIBRARY_VIEW -> Icons.Outlined.Layers
                "youtube", "discovery" -> Icons.Outlined.PlayCircle
                "spotify" -> Icons.Outlined.GraphicEq
                "soundcloud" -> Icons.Outlined.Cloud
                "apple" -> Icons.Outlined.Album
                else -> Icons.Outlined.LibraryMusic
            }
            LibTab(label = view.displayLabel, icon = icon, selected = view.id == selected, iconOnly = false) { onSelect(view.id) }
        }
    }
}

@Composable
private fun LibraryToolbar(
    filter: LibraryFilter,
    sort: LibrarySort,
    layout: LibraryLayout,
    canDownload: Boolean,
    compact: Boolean,
    onFilter: (LibraryFilter) -> Unit,
    onSort: (LibrarySort) -> Unit,
    onToggleLayout: () -> Unit,
    tabs: com.aurora.music.data.LibraryTabs,
    visibleTabs: List<LibraryFilter>,
    onTabs: (com.aurora.music.data.LibraryTabs) -> Unit,
) {
    val insets = LocalLibInsets.current
    val scroll = rememberLazyListState()
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(end = insets.end),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyRow(
            Modifier.weight(1f).wheelScrollsHorizontally(scroll),
            scroll,
            contentPadding = PaddingValues(start = (insets.start - 10.dp).coerceAtLeast(0.dp), end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(visibleTabs.size) { i ->
                val f = visibleTabs[i]
                LibTab(label = f.label, icon = tabIcon(f), selected = f == filter, iconOnly = compact) { onFilter(f) }
            }
            item { LibraryTabsMenu(tabs, canDownload, onTabs) }
        }
        if (filter != LibraryFilter.ALL && filter != LibraryFilter.DOWNLOADED) SortButton(sort, iconOnly = compact, onSort = onSort)
        if (filter != LibraryFilter.ALL && filter != LibraryFilter.SONGS && filter != LibraryFilter.DOWNLOADED) {
            Spacer(Modifier.width(6.dp))
            LayoutToggle(layout, onToggleLayout)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryTabsMenu(initial: com.aurora.music.data.LibraryTabs, canDownload: Boolean, onChange: (com.aurora.music.data.LibraryTabs) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var tabs by remember(initial) { mutableStateOf(initial) }
    val label = appString(R.string.library_tabs_customize)
    val colors = MaterialTheme.colorScheme
    Box {
        TooltipArea(tooltip = { HoverTooltip(label) }, delayMillis = 400) {
            Icon(Icons.Filled.Tune, label, tint = colors.onSurfaceVariant,
                modifier = Modifier.size(32.dp).paperClip(CircleShape).clickable(onClickLabel = label) { open = true }
                    .pointerHoverIcon(PointerIcon.Hand).padding(7.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Column(Modifier.width(320.dp).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
                Text(appString(R.string.library_tabs_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                // downloads stay out of the list where this source cannot download
                val shown = tabs.order.filter { canDownload || it != LibraryFilter.DOWNLOADED }
                shown.forEachIndexed { i, tab ->
                    val visible = tab !in tabs.hidden
                    fun update(next: com.aurora.music.data.LibraryTabs) { tabs = next; onChange(next) }
                    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = visible, onCheckedChange = { update(tabs.toggle(tab)) },
                            enabled = !visible || tabs.visible.count { canDownload || it != LibraryFilter.DOWNLOADED } > 1)
                        Icon(tabIcon(tab), null, tint = if (visible) colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(tab.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                            color = if (visible) colors.onSurface else colors.onSurfaceVariant)
                        androidx.compose.material3.IconButton(onClick = { update(tabs.move(tab, -1)) }, enabled = i > 0, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.KeyboardArrowUp, appString(R.string.library_tabs_move_up, tab.label), Modifier.size(18.dp))
                        }
                        androidx.compose.material3.IconButton(onClick = { update(tabs.move(tab, 1)) }, enabled = i < shown.lastIndex, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.KeyboardArrowDown, appString(R.string.library_tabs_move_down, tab.label), Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SortButton(sort: LibrarySort, iconOnly: Boolean, onSort: (LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = appString(R.string.text_sort_by_a2a5bd)
    Box {
        Row(
            Modifier.height(36.dp).paperClip(RoundedCornerShape(50))
                .clickable(onClickLabel = label) { open = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = if (iconOnly) 9.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.SwapVert, if (iconOnly) sort.label else label, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            AnimatedVisibility(!iconOnly, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                Text(sort.label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            LibrarySort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    onClick = { onSort(s); open = false },
                    trailingIcon = { if (s == sort) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) },
                )
            }
        }
    }
}

@Composable
internal fun LayoutToggle(layout: LibraryLayout, onToggle: () -> Unit) {
    val label = appString(R.string.text_toggle_layout_6169e7)
    val shape = if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(50) else MaterialTheme.shapes.small
    Row(Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh.fade(0.6f)).padding(3.dp)) {
        listOf(LibraryLayout.LIST to Icons.AutoMirrored.Filled.List, LibraryLayout.GRID to Icons.Filled.GridView).forEach { (mode, icon) ->
            val on = mode == layout
            val fill by animateColorAsState(MaterialTheme.colorScheme.primary.copy(alpha = if (on) 0.18f else 0f), Motion.state(), label = "layoutFill")
            val tint by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "layoutTint")
            Box(
                Modifier.size(30.dp).clip(shape)
                    .background(fill)
                    .clickable(enabled = !on, onClickLabel = label, onClick = onToggle)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, label, tint = tint, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibTab(label: String, icon: ImageVector, selected: Boolean, iconOnly: Boolean, onClick: () -> Unit) {
    val on by animateFloatAsState(if (selected) 1f else 0f, Motion.state(), label = "libTab")
    val tint = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.primary, on)
    val bare = iconOnly && !selected
    TooltipArea(tooltip = { HoverTooltip(label) }, delayMillis = 400) {
        Column(
            Modifier.paperClip(RoundedCornerShape(themedCorner(12.dp))).clickable(onClickLabel = label, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, if (bare) label else null, tint = tint, modifier = Modifier.size(16.dp))
                AnimatedVisibility(!bare, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                    Text(
                        label,
                        modifier = Modifier.padding(start = 6.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Black else FontWeight.Medium,
                        color = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSurface, on),
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.height(3.dp).width(if (bare) 16.dp else 26.dp).graphicsLayer { alpha = on }.paperClip(RoundedCornerShape(50)).background(
                    Brush.horizontalGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))
                )
            )
        }
    }
}

@Composable
private fun AllOverview(
    state: LibraryUiState,
    pins: List<com.aurora.music.data.Pin>,
    canDownload: Boolean,
    bottom: Dp,
    cardMin: Dp,
    actions: LibActions,
    onFilter: (LibraryFilter) -> Unit,
    onOpen: (LibRow) -> Unit,
    onOpenFolders: () -> Unit,
    onOpenRadio: (() -> Unit)?,
    onOpenPodcasts: (() -> Unit)?,
    onOpenAudiobooks: () -> Unit,
    onOpenYouTubeDownload: (() -> Unit)?,
    onAiDj: (() -> Unit)?,
    aiDjDetail: String,
    followedCount: Int = 0,
    onOpenFollowed: () -> Unit = {},
) {
    val insets = LocalLibInsets.current
    val listState = rememberLazyListState()
    val seeAll = appString(R.string.text_see_all_2941c5)
    val pinRows = remember(pins) {
        pins.map { it.libraryRow() }
    }
    val playlistRows = remember(state.smartPlaylists, state.playlists) {
        state.smartPlaylists.map { sp ->
            LibRow(sp.name ?: appString(R.string.text_smart_playlist_f77ad7), appString(R.string.text_smart_playlist_f77ad7), "", accentFor(sp.id ?: "smart"), sp.id ?: "", "smart", badge = appString(R.string.text_auto_50c3f1))
        } + state.playlists.map { p -> LibRow(p.title, if (p.songCount >= 0) appPlural(R.plurals.track_count, (p.songCount)) else appString(R.string.text_playlist_cd95b4), p.coverUrl, p.accent, p.id, "playlist") }
    }
    val albumRows = remember(state.albums) { state.albums.map { albumRow(it) } }
    val albumsByArtist = remember(state.albums) { state.albums.groupingBy { it.artist.lowercase() }.eachCount() }
    val artistRows = remember(state.artists, albumsByArtist) { state.artists.map { artistRow(it, albumsByArtist[it.name.lowercase()] ?: 0) } }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = insets.start, end = insets.end, top = 8.dp, bottom = bottom),
        verticalArrangement = Arrangement.spacedBy(PageMetrics.SectionGap),
    ) {
        item {
            // 0 doubles as not counted yet, so no number rather than a wrong 0
            val liked = likedRow(state)
            val tiles = buildList {
                if (state.signedIn) add(QuickTile(liked.title, liked.subtitle, Icons.Filled.Favorite, "", row = liked) { onOpen(liked) })
                addAll(collectionTiles(state, canDownload, onFilter, onOpenFolders, onOpenRadio, onOpenPodcasts, onOpenYouTubeDownload, onAiDj, aiDjDetail, followedCount, onOpenFollowed, onOpenAudiobooks))
                pinRows.forEach { r -> add(QuickTile(r.title, r.subtitle, null, r.art, row = r, pinned = true) { onOpen(r) }) }
            }
            QuickTiles(tiles, actions)
        }

        if (playlistRows.isNotEmpty()) {
            item {
                PageSection(appString(R.string.text_playlists_77b69f), action = seeAll, onAction = { onFilter(LibraryFilter.PLAYLISTS) }, count = playlistRows.size) {
                    LibShelf(playlistRows, cardMin, actions, onOpen)
                }
            }
        }

        if (albumRows.isNotEmpty()) {
            item {
                PageSection(appString(R.string.text_albums_4c45e7), action = seeAll, onAction = { onFilter(LibraryFilter.ALBUMS) }, count = albumRows.size) {
                    LibShelf(albumRows, cardMin, actions, onOpen)
                }
            }
        }

        if (artistRows.isNotEmpty()) {
            item {
                PageSection(appString(R.string.text_artists_1528d8), action = seeAll, onAction = { onFilter(LibraryFilter.ARTISTS) }, count = artistRows.size) {
                    LibShelf(artistRows, cardMin, actions, onOpen)
                }
            }
        }
    }
}

@Composable
private fun LibShelf(rows: List<LibRow>, minWidth: Dp, actions: LibActions, onOpen: (LibRow) -> Unit) {
    val insets = LocalLibInsets.current
    AdaptiveShelf(rows, minItemWidth = minWidth, bleed = minOf(insets.start, insets.end)) { row, _ ->
        // an open menu goes with its row instead of passing to the one that takes the place
        key(row.kind, row.id) { LibCard(row, actions) { onOpen(row) } }
    }
}

// the quick tiles besides liked songs and the pins, which each page layout places itself
internal fun collectionTiles(state: LibraryUiState, canDownload: Boolean, onFilter: (LibraryFilter) -> Unit, onOpenFolders: () -> Unit, onOpenRadio: (() -> Unit)?,
    onOpenPodcasts: (() -> Unit)?, onOpenYouTubeDownload: (() -> Unit)?, onAiDj: (() -> Unit)?, aiDjDetail: String,
    followedCount: Int = 0, onOpenFollowed: () -> Unit = {}, onOpenAudiobooks: () -> Unit = {}): List<QuickTile> = buildList {
    if (onAiDj != null) add(QuickTile(appString(R.string.ai_dj_title), aiDjDetail, Icons.Filled.AutoAwesome, "") { onAiDj() })
    add(QuickTile(appString(R.string.followed_artists), appPlural(R.plurals.artist_count, followedCount), Icons.Filled.Group, "", count = followedCount.toString()) { onOpenFollowed() })
    if (canDownload || state.downloads.songs.isNotEmpty() || state.downloads.collections.isNotEmpty())
        add(QuickTile(appString(R.string.text_downloads_a862c2), appPlural(R.plurals.track_count, state.downloads.songs.size), Icons.Filled.Download, "",
            count = state.downloads.songs.size.toString()) { onFilter(LibraryFilter.DOWNLOADED) })
    if (state.supportsFolders) add(QuickTile(appString(R.string.text_folders_19adc4), appString(R.string.text_browse_files_524932), Icons.Filled.Folder, "") { onOpenFolders() })
    if (onOpenRadio != null) add(QuickTile(appString(R.string.text_radio_b11bf1), appString(R.string.text_live_stations_f40694), Icons.Filled.Radio, "") { onOpenRadio() })
    if (onOpenPodcasts != null) add(QuickTile(appString(R.string.text_podcasts_fd52b4), appString(R.string.text_shows_episodes_526d46), Icons.Filled.Podcasts, "") { onOpenPodcasts() })
    // only a library with books on a server has somewhere to open
    if (state.spoken.audiobooks.isNotEmpty()) add(QuickTile(appString(R.string.spoken_audiobooks),
        appPlural(R.plurals.spoken_book_count, state.spoken.audiobooks.size), Icons.AutoMirrored.Filled.MenuBook, "", count = state.spoken.audiobooks.size.toString()) { onOpenAudiobooks() })
    if (onOpenYouTubeDownload != null) add(QuickTile(appString(R.string.youtube_download_title), appString(R.string.youtube_download_tile_detail), Icons.Filled.CloudDownload, "") { onOpenYouTubeDownload() })
}

internal data class QuickTile(
    val title: String,
    val subtitle: String,
    val icon: ImageVector?,
    val art: String,
    // the number console shows by itself, which not every language puts first in the subtitle
    val count: String = "",
    val row: LibRow? = null,
    val pinned: Boolean = false,
    val onClick: () -> Unit,
) {
    val key: Any get() = row?.let { it.kind to it.id } ?: title
}

@Composable
private fun QuickTiles(tiles: List<QuickTile>, actions: LibActions) =
    QuickTileGrid(tiles.size) { index, modifier -> key(tiles[index].key) { QuickTileCard(tiles[index], actions, modifier) } }

@Composable
internal fun QuickTileGrid(
    count: Int, modifier: Modifier = Modifier, minWidth: Dp = TileMinWidth, gap: Dp = TileGap,
    tile: @Composable (index: Int, modifier: Modifier) -> Unit,
) {
    if (count == 0) return
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val minimumColumns = if (maxWidth >= minOf(CompactTileMinWidth, minWidth) * 2 + gap) 2 else 1
        val columns = maxOf(minimumColumns, ((maxWidth + gap) / (minWidth + gap)).toInt()).coerceAtMost(count)
        val animatedColumns by animateFloatAsState(columns.toFloat(), spring(stiffness = Spring.StiffnessMedium), label = "libraryTileColumns")

        Layout(content = { repeat(count) { tile(it, Modifier) } }) { children, constraints ->
            val width = constraints.maxWidth
            val current = animatedColumns.coerceIn(1f, count.toFloat())
            val from = floor(current).toInt()
            val to = ceil(current).toInt()
            val progress = current - from
            val rowGap = gap.roundToPx()
            val columnGap = minOf(rowGap, width / (to - 1).coerceAtLeast(1))
            val span = width + columnGap

            // Both grids use the live pane width, so even during a transition their right edge follows the divider.
            fun edge(index: Int, offset: Int) = lerp(
                (index % from + offset) * span / from,
                (index % to + offset) * span / to,
                progress,
            )
            val tiles = children.mapIndexed { index, child ->
                val tileWidth = edge(index, 1) - columnGap - edge(index, 0)
                child.measure(Constraints.fixedWidth(tileWidth))
            }
            val tileHeight = tiles.maxOf { it.height }
            val rowStep = tileHeight + rowGap
            fun top(index: Int) = lerp(index / from * rowStep, index / to * rowStep, progress)
            val height = (top(tiles.lastIndex) + tileHeight).coerceIn(constraints.minHeight, constraints.maxHeight)
            layout(width, height) {
                tiles.forEachIndexed { index, placeable -> placeable.placeRelative(edge(index, 0), top(index)) }
            }
        }
    }
}

@Composable
private fun QuickTileCard(tile: QuickTile, actions: LibActions, modifier: Modifier = Modifier) {
    val aurora = LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA
    val shape = if (aurora) RoundedCornerShape(themedCorner(16.dp)) else MaterialTheme.shapes.medium
    val row = tile.row
    var contextAt by remember { mutableStateOf<Offset?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val selected = row != null && isSelected(row)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Box(modifier.then(if (row != null) Modifier.onSecondaryPress { contextAt = it } else Modifier)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .then(if (aurora) Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh.fade(0.6f)) else Modifier.auroraPanel(shape))
                .then(if (selected) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), shape) else Modifier)
                .clickable(interactionSource = interaction, indication = PressScaleIndication, onClick = tile.onClick)
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(start = 12.dp, end = if (row != null) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val circle = row?.circle == true
            if (row?.kind == "liked") {
                LikedSongsArtwork(Modifier.size(TileArt), corner = themedCorner(10.dp))
            } else if (tile.art.isNotBlank() || tile.icon == null) {
                Artwork(tile.art, row?.accent ?: MaterialTheme.colorScheme.primary, Modifier.size(TileArt), corner = if (circle) TileArt else 10.dp)
            } else {
                Box(
                    Modifier.size(TileArt).paperClip(RoundedCornerShape(themedCorner(10.dp)))
                        .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary.copy(alpha = 0.85f), MaterialTheme.colorScheme.tertiary.copy(alpha = 0.85f)))),
                    contentAlignment = Alignment.Center,
                ) { Icon(tile.icon, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tile.title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tile.pinned) {
                        Icon(Icons.Filled.PushPin, appString(R.string.text_pinned_f93121), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(tile.subtitle, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (row != null && (hovered || menuOpen)) {
                Box(
                    Modifier.size(32.dp).paperClip(CircleShape).background(MaterialTheme.colorScheme.primary)
                        .clickable(onClickLabel = appString(R.string.text_play_5d12bd)) { actions.onPlay(row) }
                        .pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp)) }
                Box {
                    Box(
                        Modifier.size(32.dp).paperClip(CircleShape)
                            .clickable(onClickLabel = appString(R.string.text_more_4bab2d)) { menuOpen = true }
                            .pointerHoverIcon(PointerIcon.Hand),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), tint = muted, modifier = Modifier.size(18.dp)) }
                    CollectionMenu(row, actions, expanded = menuOpen, onDismiss = { menuOpen = false })
                }
            }
        }
        if (row != null) contextAt?.let { at ->
            Box(Modifier.offset { at.round() }) { ContextMenu(row, actions, onDismiss = { contextAt = null }) }
        }
    }
}

@Composable
private fun SongsTab(
    state: LibraryUiState,
    sort: LibrarySort,
    likedIds: Set<String>,
    currentSongId: String,
    isPlaying: Boolean,
    bottom: Dp,
    canDownload: Boolean,
    downloadedIds: Set<String>,
    onVisibleSongs: (List<Song>) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    onDownload: (Song) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onEditTags: ((Song) -> Unit)?,
    serverTagEditing: Boolean,
    onLoadMoreSongs: () -> Unit,
    onAllSongs: (suspend () -> List<Song>)?,
    onPlayAllSongs: (shuffle: Boolean) -> Unit,
    onPlaySong: (Song) -> Unit,
) {
    val songs = remember(state.songs, sort, state.localPlayCounts) { sortedSongs(state.songs, sort, state.localPlayCounts) }
    if (songs.isEmpty() && !state.loading) {
        EmptyHint(Icons.Filled.MusicNote, appString(R.string.text_no_songs_e6bbe2), appString(R.string.text_songs_from_your_server_appear_here_e4db53))
        return
    }
    val insets = LocalLibInsets.current
    val rail = sort == LibrarySort.ALPHABETICAL && songs.size > 30
    val rowStart = insets.start - RowInset
    val rowEnd = if (rail) maxOf(insets.end - RowInset, RailReserve) else (insets.end - RowInset).coerceAtLeast(0.dp)

    Column(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxWidth().padding(start = insets.start, end = insets.end, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val accent = MaterialTheme.colorScheme.primary
        val onAccent = if (com.aurora.music.ui.theme.isPaperTheme()) com.aurora.music.ui.theme.PaperTokens.ink else if (accent.luminance() > 0.6f) Color.Black else Color.White
        Row(
            Modifier.paperFrame(RoundedCornerShape(50), { background(Brush.horizontalGradient(listOf(accent, MaterialTheme.colorScheme.tertiary))) }, fill = accent)
                .clickable(enabled = songs.isNotEmpty()) { onPlayAllSongs(false) }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 18.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_all_ebb2ff), tint = onAccent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(appString(R.string.text_play_5d12bd), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black, color = onAccent)
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Filled.Shuffle, appString(R.string.text_shuffle_all_7e388b),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(38.dp).paperFrame(CircleShape, { background(MaterialTheme.colorScheme.surfaceContainerHigh) })
                .clickable(enabled = songs.isNotEmpty()) { onPlayAllSongs(true) }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(9.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            if (state.canLoadMoreSongs) appString(R.string.track_count_more, (songs.size)) else appPlural(R.plurals.track_count, (songs.size)),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    SongListHeader(Modifier.padding(start = rowStart, end = rowEnd), showIndex = false, showArt = true, showAlbum = true, showDateAdded = true)

    val listState = key(sort) { rememberLazyListState() }
    LaunchedEffect(listState, state.canLoadMoreSongs) {
        snapshotFlow {
            val li = listState.layoutInfo
            (li.visibleItemsInfo.lastOrNull()?.index ?: 0) to li.totalItemsCount
        }.collect { (last, count) ->
            if (state.canLoadMoreSongs && count > 0 && last >= count - 14) onLoadMoreSongs()
        }
    }
    LaunchedEffect(listState, songs) {
        snapshotFlow { listState.firstVisibleItemIndex / LIKE_BUCKET }.collect { onVisibleSongs(likeWindow(songs, it)) }
    }
    val scope = rememberCoroutineScope()

    com.aurora.music.ui.playlist.SongPicking(songs, fetchAll = onAllSongs.takeIf { state.canLoadMoreSongs }) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(start = rowStart, end = rowEnd, top = 4.dp, bottom = bottom),
        ) {
            items(songs.size) { i ->
                val s = songs[i]
                SongRow(
                    s, isPlaying = s.id == currentSongId && isPlaying, isLiked = likedIds.contains(s.id),
                    onClick = { onPlaySong(s) }, onToggleLike = { onToggleLike(s.id) },
                    onAddToQueue = { onAddToQueue(s) }, onPlayNext = { onPlayNext(s) },
                    onGoToAlbum = if (s.albumId.isNotBlank()) ({ onOpenDetail("album", s.albumId) }) else null,
                    onGoToArtist = if (s.artistId.isNotBlank()) ({ onOpenDetail("artist", s.artistId) }) else null,
                    isDownloaded = canDownload && downloadedIds.contains(s.id),
                    onDownload = if (canDownload) ({ onDownload(s) }) else null,
                    onRemoveDownload = if (canDownload) ({ onRemoveDownload(s.id) }) else null,
                    onEditTags = onEditTags?.let { cb -> { cb(s) } },
                    serverTagEditing = serverTagEditing,
                    showDateAdded = true,
                )
            }
            if (state.songsLoadingMore) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                        com.aurora.music.ui.components.LottieLoader(modifier = Modifier.size(36.dp))
                    }
                }
            }
        }
        if (rail) {
            AlphabetRail(
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 4.dp, bottom = bottom),
                onJump = { c ->
                    jumpIndex(songs.map { it.title }, c)?.let { idx -> scope.launch { listState.scrollToItem(idx) } }
                },
            )
        }
    }
    }
    }
}

@Composable
private fun RowsContent(
    rows: List<LibRow>,
    columns: List<TableColumn>,
    layout: LibraryLayout,
    cardMin: Dp,
    sort: LibrarySort,
    bottom: Dp,
    actions: LibActions,
    onOpen: (LibRow) -> Unit,
) {
    val insets = LocalLibInsets.current
    if (layout == LibraryLayout.LIST) {
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val rail = sort == LibrarySort.ALPHABETICAL && rows.size > 30
        val rowStart = insets.start - RowInset
        val rowEnd = if (rail) maxOf(insets.end - RowInset, RailReserve) else (insets.end - RowInset).coerceAtLeast(0.dp)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val reveal = ((maxWidth - rowStart - rowEnd - PageMetrics.SongTableMinWidth + 48.dp) / 96.dp).coerceIn(0f, 1f)
            val shown = if (reveal > 0f) columns else emptyList()
            Column(Modifier.fillMaxSize()) {
                if (shown.isNotEmpty()) LibTableHeader(shown, reveal, Modifier.padding(start = rowStart, end = rowEnd))
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(start = rowStart, end = rowEnd, top = 4.dp, bottom = bottom),
                    ) {
                        items(rows.size, key = { rows[it].gridKey(it) }) { i -> LibListItem(rows[i], shown, actions, reveal) { onOpen(rows[i]) } }
                    }
                    if (rail) {
                        AlphabetRail(
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 4.dp, bottom = bottom),
                            onJump = { c ->
                                jumpIndex(rows.map { it.title }, c)?.let { idx -> scope.launch { listState.scrollToItem(idx) } }
                            },
                        )
                    }
                }
            }
        }
    } else {
        LibraryCardGrid(cardMin, bottom, rows.size, key = { rows[it].gridKey(it) }) { i ->
            LibCard(rows[i], actions) { onOpen(rows[i]) }
        }
    }
}

private fun titleWeight(columns: List<TableColumn>): Float = if (columns.any { it.weight > 0f }) 0.42f else 1f

private fun RowScope.cell(column: TableColumn, reveal: Float): Modifier =
    (if (column.weight > 0f) Modifier.weight(column.weight * reveal) else Modifier.width(column.width * reveal))
        .graphicsLayer { alpha = reveal }.padding(start = ColumnGap * reveal)

@Composable
private fun LibTableHeader(columns: List<TableColumn>, reveal: Float, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth().clipToBounds().graphicsLayer { alpha = reveal }.layout { child, constraints ->
        val header = child.measure(constraints)
        layout(header.width, (header.height * reveal).roundToInt()) { header.placeRelative(0, 0) }
    }) {
        Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = RowInset), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(ListArt + CellGap))
            Text(appString(R.string.text_title_768e0c), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(titleWeight(columns)))
            columns.forEach { c ->
                Text(
                    c.label, style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = if (c.weight > 0f) TextAlign.Start else TextAlign.End, modifier = cell(c, reveal),
                )
            }
            Spacer(Modifier.width(RowInset + ActionSize))
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    }
}

@Composable
private fun EmptyHint(icon: ImageVector, title: String, message: String) {
    EmptyState(icon, title, Modifier.fillMaxSize(), subtitle = message)
}

@Composable
internal fun AlphabetRail(onJump: (Char) -> Unit, modifier: Modifier = Modifier) {
    val letters = remember { ('A'..'Z').toList() + '#' }
    var railHeight by remember { mutableStateOf(0) }
    var active by remember { mutableStateOf<Char?>(null) }
    val currentOnJump by rememberUpdatedState(onJump)
    val slot = with(LocalDensity.current) { RailLetter.toPx() }
    val step = if (railHeight <= 0) 1 else ceil(letters.size * slot / railHeight).toInt().coerceAtLeast(1)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    Layout(
        content = {
            letters.forEachIndexed { i, c ->
                val isActive = active == c
                if (isActive || i % step == 0) Text(
                    c.toString(),
                    fontSize = if (isActive) 13.sp else 9.sp,
                    lineHeight = if (isActive) 14.sp else 11.sp,
                    fontWeight = if (isActive) FontWeight.Black else FontWeight.SemiBold,
                    color = if (isActive) MaterialTheme.colorScheme.primary else muted,
                ) else Box(Modifier)
            }
        },
        modifier = modifier
            .width(24.dp)
            .onSizeChanged { railHeight = it.height }
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(Unit) {
                awaitEachGesture {
                    fun pick(y: Float): Char? {
                        if (railHeight <= 0) return null
                        val idx = ((y / railHeight) * letters.size).toInt().coerceIn(0, letters.size - 1)
                        return letters[idx]
                    }
                    val down = awaitFirstDown()
                    pick(down.position.y)?.let { c -> if (c != active) { active = c; currentOnJump(c) } }
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        change.consume()
                        pick(change.position.y)?.let { c -> if (c != active) { active = c; currentOnJump(c) } }
                    }
                    active = null
                }
            },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else (slot * letters.size).roundToInt()
        val placeables = measurables.map { it.measure(Constraints()) }
        layout(width, height) {
            placeables.forEachIndexed { i, p ->
                p.place((width - p.width) / 2, ((i + 0.5f) * height / letters.size - p.height / 2f).roundToInt())
            }
        }
    }
}

private fun jumpIndex(titles: List<String>, c: Char): Int? {
    if (titles.isEmpty()) return null
    if (c == '#') return titles.indexOfFirst { it.trimStart().firstOrNull()?.isLetter() != true }.takeIf { it >= 0 }
    val exact = titles.indexOfFirst { it.trimStart().firstOrNull()?.uppercaseChar() == c }
    if (exact >= 0) return exact
    // no entries for that letter land on the next one that exists
    return titles.indexOfFirst { (it.trimStart().firstOrNull()?.uppercaseChar() ?: ' ') > c }.takeIf { it >= 0 }
}

private fun sortedSongs(songs: List<Song>, sort: LibrarySort, localPlayCounts: Map<String, Int>): List<Song> =
    com.aurora.music.viewmodel.sortLibrarySongs(songs, sort, localPlayCounts)

internal fun kindLabel(kind: String): String = when (kind) {
    "album" -> appString(R.string.text_album_dfb4c9)
    "artist" -> appString(R.string.text_artist_6c3f3d)
    "playlist" -> appString(R.string.text_playlist_cd95b4)
    else -> kind.replaceFirstChar { it.uppercase() }
}

internal fun albumRow(album: com.aurora.music.model.Album): LibRow {
    val label = album.typeLabel.localizedMediaType()
    val year = album.year.takeIf { it > 0 }?.toString().orEmpty()
    return LibRow(
        album.title, listOf(album.artist, year).filter { it.isNotBlank() }.joinToString(" • "), album.artworkUrl, accentFor(album.id), album.id, "album",
        badge = if (label == appString(R.string.text_album_dfb4c9)) "" else label,
        sortPlayCount = album.playCount, sortRecencySec = album.year.toLong(),
        detail = label, cells = listOf(album.artist, year, album.songCount.takeIf { it > 0 }?.toString().orEmpty()),
    )
}

internal fun artistRow(artist: com.aurora.music.model.Artist, albums: Int, plays: Int = 0, recency: Long = 0): LibRow = LibRow(
    artist.name, if (albums > 0) appPlural(R.plurals.album_count, albums) else appString(R.string.text_artist_6c3f3d), artist.imageUrl,
    accentFor(artist.id), artist.id, "artist", circle = true, sortPlayCount = plays, sortRecencySec = recency,
    detail = appString(R.string.text_artist_6c3f3d), cells = listOf(albums.takeIf { it > 0 }?.toString().orEmpty()),
)

// tree is the view's playlist folders; an open folder lists only what is filed in it, the top level leaves those out
internal fun playlistCountLabel(count: Int): String = appString(R.string.playlist_track_count, appPlural(R.plurals.track_count, count))

internal fun buildRows(state: LibraryUiState, filter: LibraryFilter, sort: LibrarySort, pins: List<com.aurora.music.data.Pin>,
    tree: com.aurora.music.data.PlaylistFolder? = null, folder: com.aurora.music.data.PlaylistFolder? = null,
    artists: List<com.aurora.music.model.Artist>? = null): List<LibRow> {
    fun playlistRow(it: com.aurora.music.model.Playlist) = LibRow(
        it.title, if (it.songCount < 0) appString(R.string.text_playlist_cd95b4) else playlistCountLabel(it.songCount), it.coverUrl, it.accent, it.id, "playlist",
        detail = appString(R.string.text_playlist_cd95b4), cells = listOf(it.songCount.takeIf { n -> n >= 0 }?.toString().orEmpty()),
    )
    fun folderRow(f: com.aurora.music.data.PlaylistFolder): LibRow {
        val count = f.playlistIds.size + f.nestedPlaylistIds().size
        return LibRow(f.name.ifBlank { appString(R.string.playlist_folder_untitled) }, appPlural(R.plurals.playlist_count, count), "", accentFor(f.id), f.id, "folder",
            detail = appString(R.string.playlist_folder), cells = listOf(count.toString()), icon = Icons.Filled.Folder)
    }
    val base = when (filter) {
        LibraryFilter.PLAYLISTS -> if (folder != null) {
            val byId = state.playlists.associateBy { it.id }
            folder.entries.mapNotNull { entry ->
                when (entry) {
                    is com.aurora.music.data.PlaylistFolderEntry.Folder -> folderRow(entry.folder)
                    is com.aurora.music.data.PlaylistFolderEntry.Item -> byId[entry.playlistId]?.let(::playlistRow)
                }
            }
        } else {
            val smart = state.smartPlaylists.map {
                val n = it.rules.orEmpty().size
                LibRow(it.name ?: appString(R.string.text_smart_playlist_f77ad7), appString(R.string.smart_rule_count, appPlural(R.plurals.rule_count, (n))), "", accentFor(it.id ?: "smart"), it.id ?: "", "smart", badge = appString(R.string.text_auto_50c3f1))
            }
            val filed = tree?.nestedPlaylistIds().orEmpty()
            smart + tree?.folders.orEmpty().map(::folderRow) + state.playlists.filter { it.id !in filed }.map(::playlistRow)
        }
        LibraryFilter.ALBUMS -> state.albums.map { albumRow(it) }
        LibraryFilter.ARTISTS -> {
            // artist sort aggregates the loaded song pages
            val tracksByArtist = state.songs.groupBy { it.artistId }
            val albumsByArtist = state.albums.groupingBy { it.artist.lowercase() }.eachCount()
            (artists ?: state.artists).map { ar ->
                val tracks = tracksByArtist[ar.id].orEmpty()
                val plays = tracks.sumOf { maxOf(it.playCount, state.localPlayCounts[it.id] ?: 0) }
                val recency = tracks.maxOfOrNull { it.dateAddedSec } ?: 0L
                artistRow(ar, albumsByArtist[ar.name.lowercase()] ?: 0, plays, recency)
            }
        }
        else -> emptyList()
    }
    val sorted = when (sort) {
        LibrarySort.ALPHABETICAL -> base.sortedBy { it.title.lowercase() }
        LibrarySort.CREATOR -> base.sortedBy { it.subtitle.lowercase() }
        // playlists carry neither signal so they keep their loaded (roughly alphabetical) order
        LibrarySort.MOST_PLAYED -> base.sortedByDescending { it.sortPlayCount }
        LibrarySort.RECENT -> base.sortedByDescending { it.sortRecencySec }
    }
    if (filter != LibraryFilter.PLAYLISTS || folder != null) return sorted.distinctRows()

    // playlists tab keeps liked songs on top pinned entries stay deduped
    val pinned = pins.map { it.kind to it.id }.toSet()
    val deduped = sorted.filterNot { (it.kind to it.id) in pinned }
    val liked = LibRow(
        appString(R.string.text_liked_songs_58c3a9), if (state.likedSongCount > 0) appString(R.string.playlist_track_count, appPlural(R.plurals.track_count, (state.likedSongCount))) else appString(R.string.text_playlist_cd95b4), "", accentFor("liked"), state.likedId, "liked",
        detail = appString(R.string.text_playlist_cd95b4), cells = listOf(state.likedSongCount.takeIf { it > 0 }?.toString().orEmpty()),
    )
    return (listOf(liked) + deduped).distinctRows()
}

@Composable
private fun CreatePlaylistDialog(
    targets: List<com.aurora.music.data.PlaylistTarget>,
    onCreate: suspend (name: String, description: String, target: String?) -> Boolean,
    onCreateSmart: () -> Unit,
    onImportM3u: () -> Unit,
    onDismiss: () -> Unit,
    onNewFolder: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var target by remember(targets) { mutableStateOf(targets.firstOrNull()?.id) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, 
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(appString(R.string.text_new_playlist_a5474a), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; failed = false },
                    label = { Text(appString(R.string.text_playlist_name_544f75)) },
                    singleLine = true,
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(appString(R.string.text_description_55f8eb)) },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !saving,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (targets.size > 1) {
                    Text(appString(R.string.playlist_save_to_desktop), style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
                    targets.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth().paperClip(RoundedCornerShape(themedCorner(10.dp)))
                                .clickable(enabled = !saving) { target = option.id }.pointerHoverIcon(PointerIcon.Hand)
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(selected = target == option.id, onClick = { target = option.id }, enabled = !saving)
                            Text(option.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                AnimatedVisibility(failed, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
                    Text(appString(R.string.playlist_create_failed), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
                TextButton(onClick = onCreateSmart, enabled = !saving, modifier = Modifier.padding(top = 6.dp)) {
                    Text(appString(R.string.text_create_a_smart_playlist_instead_f73978))
                }
                TextButton(onClick = onImportM3u, enabled = !saving) {
                    Text(appString(R.string.import_title))
                }
                if (onNewFolder != null) TextButton(onClick = onNewFolder, enabled = !saving) {
                    Text(appString(R.string.playlist_folder_new))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                saving = true
                failed = false
                scope.launch {
                    try {
                        if (onCreate(name.trim(), description.trim(), target.takeIf { targets.size > 1 })) onDismiss() else failed = true
                    } finally {
                        saving = false
                    }
                }
            }, enabled = name.isNotBlank() && !saving) {
                Text(appString(if (saving) R.string.playlist_creating else R.string.text_create_6e157c))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}

@Composable
private fun rowShape(): Shape = if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(themedCorner(12.dp)) else MaterialTheme.shapes.small

@Composable
private fun artShape(row: LibRow): Shape = if (row.circle) CircleShape else RoundedCornerShape(
    when (LocalUiPrefs.current.themeStyle) {
        ThemeStyle.RETRO -> 2.dp
        ThemeStyle.AERO -> 5.dp
        ThemeStyle.GLASS -> 18.dp
        else -> 14.dp
    }
)

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    Text(
        text,
        fontSize = if (small) 8.sp else 9.sp,
        fontWeight = FontWeight.Black,
        color = Color.White,
        modifier = modifier.padding(if (small) 3.dp else 8.dp)
            .paperClip(RoundedCornerShape(if (small) 5.dp else 6.dp)).background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = if (small) 4.dp else 6.dp, vertical = if (small) 1.dp else 2.dp),
    )
}

@Composable
internal fun LibListItem(row: LibRow, columns: List<TableColumn>, actions: LibActions, reveal: Float = 1f, onClick: () -> Unit) {
    var contextAt by remember { mutableStateOf<Offset?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val selected = isSelected(row)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.fillMaxWidth().onSecondaryPress { contextAt = it }) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = PageMetrics.SongRowHeight)
            .clip(rowShape())
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = RowInset, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            if (row.icon != null) IconTile(row.icon, Modifier.size(ListArt))
            else row.LibraryArtwork(Modifier.size(ListArt), corner = if (row.circle) ListArt else 10.dp)
            if (row.badge.isNotBlank()) Badge(row.badge, Modifier.align(Alignment.BottomStart), small = true)
        }
        Spacer(Modifier.width(CellGap))
        Column(Modifier.weight(titleWeight(columns))) {
            Text(
                row.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(if (columns.isEmpty()) row.subtitle else row.detail, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        columns.forEachIndexed { i, c ->
            Text(
                row.cells.getOrElse(i) { "" }, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = if (c.weight > 0f) TextAlign.Start else TextAlign.End, modifier = cell(c, reveal),
            )
        }
        Spacer(Modifier.width(RowInset))
        Box(Modifier.size(ActionSize)) {
            if (row.menu) {
                Box(
                    Modifier.size(ActionSize).paperClip(CircleShape)
                        .then(if (hovered || menuOpen) Modifier.clickable(onClickLabel = appString(R.string.text_more_4bab2d)) { menuOpen = true }.pointerHoverIcon(PointerIcon.Hand) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (hovered || menuOpen) Icon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), tint = muted, modifier = Modifier.size(20.dp))
                }
                CollectionMenu(row, actions, expanded = menuOpen, onDismiss = { menuOpen = false })
            }
        }
    }
    if (row.menu) contextAt?.let { at ->
        Box(Modifier.offset { at.round() }) { ContextMenu(row, actions, onDismiss = { contextAt = null }) }
    }
    }
}

@Composable
internal fun LibCard(row: LibRow, actions: LibActions, onClick: () -> Unit) {
    var contextAt by remember { mutableStateOf<Offset?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val aurora = LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA
    val shape = if (aurora) RoundedCornerShape(themedCorner(16.dp)) else MaterialTheme.shapes.medium
    val selected = isSelected(row)
    val showActions = row.menu && (hovered || menuOpen)
    val align = if (row.circle) TextAlign.Center else TextAlign.Start
    Box(Modifier.fillMaxWidth().onSecondaryPress { contextAt = it }) {
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .then(if (aurora) Modifier else Modifier.auroraPanel(shape))
            .clickable(interactionSource = interaction, indication = PressScaleIndication, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(if (aurora) 0.dp else 8.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            if (row.icon != null) IconTile(row.icon, Modifier.fillMaxSize())
            else row.LibraryArtwork(Modifier.fillMaxSize(), corner = if (row.circle) 400.dp else 14.dp)
            if (selected) Box(Modifier.matchParentSize().border(3.dp, MaterialTheme.colorScheme.primary, com.aurora.music.ui.theme.paperSquare(artShape(row))))
            if (row.badge.isNotBlank()) Badge(row.badge, Modifier.align(Alignment.TopStart))
            if (showActions) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    Box(
                        Modifier.size(32.dp).paperClip(CircleShape).background(Color.Black.copy(alpha = 0.45f))
                            .clickable(onClickLabel = appString(R.string.text_more_4bab2d)) { menuOpen = true }
                            .pointerHoverIcon(PointerIcon.Hand),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), tint = Color.White, modifier = Modifier.size(18.dp)) }
                }
                if (row.icon == null) Box(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp).size(40.dp).paperClip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClickLabel = appString(R.string.text_play_5d12bd)) { actions.onPlay(row) }
                        .pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(22.dp)) }
            }
            if (row.menu) Box(Modifier.align(Alignment.TopEnd)) { CollectionMenu(row, actions, expanded = menuOpen, onDismiss = { menuOpen = false }) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            row.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align, modifier = Modifier.fillMaxWidth(),
        )
        if (row.subtitle.isNotBlank()) {
            Text(
                row.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = align, modifier = Modifier.fillMaxWidth(),
            )
        }
        if (aurora) Spacer(Modifier.height(6.dp))
    }
    if (row.menu) contextAt?.let { at ->
        Box(Modifier.offset { at.round() }) { ContextMenu(row, actions, onDismiss = { contextAt = null }) }
    }
    }
}

// right-clicking liked songs picks which sources' likes to open when more than one has any
@Composable
internal fun ContextMenu(row: LibRow, actions: LibActions, onDismiss: () -> Unit) {
    val likeMenu = com.aurora.music.ui.components.LocalLikeMenu.current
    val sources = remember { if (row.kind == "liked") likeMenu?.likedSources?.invoke().orEmpty() else emptyList() }
    if (sources.size > 1) com.aurora.music.ui.components.LikedSourcesMenu(sources, onDismiss) { id -> onDismiss(); actions.onOpenLiked(id) }
    else CollectionMenu(row, actions, expanded = true, onDismiss = onDismiss)
}

@Composable
internal fun CollectionMenu(row: LibRow, actions: LibActions, expanded: Boolean, onDismiss: () -> Unit) {
    if (row.kind == "folder") return FolderMenu(row.id, row.title, actions, expanded, onDismiss)
    // liked row is virtual no like/delete just playback
    val isVirtual = row.kind == "liked"
    val isSmart = row.kind == "smart"
    val isPlaylist = row.kind == "playlist"
    val liked = actions.isLiked(row.id)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(appString(R.string.text_play_5d12bd)) }, onClick = { onDismiss(); actions.onPlay(row) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null) })
        DropdownMenuItem(text = { Text(appString(R.string.text_shuffle_5b772b)) }, onClick = { onDismiss(); actions.onShuffle(row) }, leadingIcon = { Icon(Icons.Filled.Shuffle, null) })
        DropdownMenuItem(text = { Text(appString(R.string.text_add_to_queue_69b498)) }, onClick = { onDismiss(); actions.onQueue(row) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) })
        if (isPlaylist || isSmart || isVirtual) {
            DropdownMenuItem(
                text = { Text(appString(R.string.text_export_as_m3u_5189ed)) },
                onClick = { onDismiss(); actions.onExport(row) },
                leadingIcon = { Icon(Icons.Filled.IosShare, null) },
            )
        }
        if (isSmart) {
            DropdownMenuItem(
                text = { Text(appString(R.string.text_edit_rules_83bf03)) },
                onClick = { onDismiss(); actions.onEditSmart(row) },
                leadingIcon = { Icon(Icons.Filled.Edit, null) },
            )
            DropdownMenuItem(
                text = { Text(appString(R.string.text_delete_f6fdbe)) },
                onClick = { onDismiss(); actions.onDeleteSmart(row) },
                leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
            )
        }
        if (row.kind == "artist") {
            val followed = actions.isFollowed(row.id)
            DropdownMenuItem(
                text = { Text(appString(if (followed) R.string.unfollow else R.string.follow)) },
                onClick = { onDismiss(); actions.onToggleFollow(row) },
                leadingIcon = { Icon(if (followed) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd, null) },
            )
        } else if (!isVirtual && !isSmart) {
            if (com.aurora.music.ui.components.LocalCanLike.current(row.id)) DropdownMenuItem(
                text = { Text(if (liked) appString(R.string.text_unlike_e4fc40) else appString(R.string.text_like_c7e02c)) },
                onClick = { onDismiss(); actions.onToggleLike(row) },
                leadingIcon = { Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null) },
            )
            if (isPlaylist) actions.folderOf(row.id)?.let { from ->
                DropdownMenuItem(
                    text = { Text(appString(R.string.playlist_folder_move)) },
                    onClick = { onDismiss(); actions.prompt(FolderPrompt.Move(row.id, from)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) },
                )
            }
            if (isPlaylist) {
                DropdownMenuItem(
                    text = { Text(appString(R.string.text_delete_playlist_b55b18)) },
                    onClick = { onDismiss(); actions.onDelete(row) },
                    leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                )
            }
        }
    }
}

@Composable
private fun IconTile(icon: ImageVector, modifier: Modifier) {
    Box(modifier.paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxSize(0.42f))
    }
}

@Composable
private fun FolderMenu(id: String, name: String, actions: LibActions, expanded: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text(appString(R.string.playlist_folder_new)) }, onClick = { onDismiss(); actions.prompt(FolderPrompt.Create(id)) },
            leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) })
        DropdownMenuItem(text = { Text(appString(R.string.playlist_folder_rename)) }, onClick = { onDismiss(); actions.prompt(FolderPrompt.Rename(id, name)) },
            leadingIcon = { Icon(Icons.Filled.Edit, null) })
        DropdownMenuItem(text = { Text(appString(R.string.playlist_folder_delete)) }, onClick = { onDismiss(); actions.prompt(FolderPrompt.Delete(id, name)) },
            leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) })
    }
}

// the open folder's title bar inside the playlists tab; back goes up one level
@Composable
private fun FolderHeader(folder: com.aurora.music.data.PlaylistFolder, actions: LibActions, onBack: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val insets = LocalLibInsets.current
    Row(Modifier.fillMaxWidth().padding(start = insets.start, end = insets.end, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        HeaderAction(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), onBack)
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(folderName(folder.name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Box {
            HeaderAction(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d)) { menuOpen = true }
            FolderMenu(folder.id, folder.name, actions, menuOpen) { menuOpen = false }
        }
    }
}
