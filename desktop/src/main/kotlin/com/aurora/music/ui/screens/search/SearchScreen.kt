package com.aurora.music.ui.screens.search

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout
import com.aurora.music.data.SearchResults
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.AlbumCard
import com.aurora.music.ui.components.ArtistCircle
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.PlaylistCard
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.components.SongListHeader
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.components.shelfColumns
import com.aurora.music.ui.components.shelfItemWidth
import com.aurora.music.ui.components.wheelScrollsHorizontally
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.layout.pagePadding
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.accentFor
import com.aurora.music.search.SearchFilters
import com.aurora.music.search.SearchQuery
import com.aurora.music.search.SearchText
import com.aurora.music.ui.playlist.LocalSelectableSongs
import com.aurora.music.ui.playlist.PickSpot
import com.aurora.music.ui.playlist.RowPick
import com.aurora.music.ui.playlist.SongPicking
import com.aurora.music.ui.playlist.rememberRowPick
import com.aurora.music.ui.searching.FieldText
import com.aurora.music.ui.searching.LyricLineFound
import com.aurora.music.ui.searching.NothingFound
import com.aurora.music.ui.searching.RefineToggle
import com.aurora.music.ui.searching.SearchRefine
import com.aurora.music.ui.searching.rememberFieldText
import com.aurora.music.ui.searching.rememberResultsPlace
import com.aurora.music.viewmodel.SearchUiState
import kotlin.math.roundToInt
import com.aurora.music.ui.theme.themedCorner

internal enum class Pane { ERROR, HINT, RECENTS, LOADING, NONE, RESULTS }

// a pane carries its own data so the one fading out keeps what it showed
internal class SearchPane(val kind: Pane, val state: SearchUiState, val recents: List<String>)

internal enum class SearchFilter(private val labelRes: Int) {
    ALL(R.string.text_all_6a7208), SONGS(R.string.text_songs_e1404b), ALBUMS(R.string.text_albums_4c45e7), ARTISTS(R.string.text_artists_1528d8), PLAYLISTS(R.string.text_playlists_77b69f);
    val label: String get() = appString(labelRes)

    fun count(r: SearchResults): Int = when (this) {
        ALL -> r.songs.size + r.albums.size + r.artists.size + r.playlists.size
        SONGS -> r.songs.size
        ALBUMS -> r.albums.size
        ARTISTS -> r.artists.size
        PLAYLISTS -> r.playlists.size
    }
}

internal fun filtersFor(r: SearchResults): List<SearchFilter> = SearchFilter.entries.filter { it == SearchFilter.ALL || it.count(r) > 0 }

private val WideResults = 1000.dp
private val TopCardMinWidth = 320.dp
private val TopCardMaxWidth = 480.dp
private val TopCardMinHeight = 240.dp

// how many songs a layout lists before its songs tab
private fun topSongs(layout: Int, wide: Boolean): Int = when (layout) {
    PageLayout.SPOTLIGHT -> 5
    PageLayout.CONSOLE -> 8
    PageLayout.DRIFT, PageLayout.COVER -> 6
    else -> if (wide) 4 else 5
}

internal class TopHit(
    val kind: String,
    val id: String,
    val title: String,
    val type: String,
    val subtitle: String,
    val art: String,
    val accent: Color,
    val round: Boolean,
    val songIndex: Int = -1,
    val counts: List<String> = emptyList(),
) {
    val line: String get() = (listOf(subtitle) + counts).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun Artist.counts(r: SearchResults): List<String> = listOfNotNull(
    r.songs.count { it.artistId == id }.takeIf { it > 0 }?.let { appPlural(R.plurals.track_count, it) },
    r.albums.count { it.artist.equals(name, ignoreCase = true) }.takeIf { it > 0 }?.let { appPlural(R.plurals.album_count, it) },
)

internal fun Artist.hit(counts: List<String> = emptyList()) =
    TopHit("artist", id, name, appString(R.string.text_artist_6c3f3d), "", imageUrl, accentFor(id), round = true, counts = counts)

internal fun Album.hit() = TopHit("album", id, title, typeLabel.localizedMediaType(), artist, artworkUrl, accentFor(id), round = false)

internal fun Playlist.hit() = TopHit("playlist", id, title, appString(R.string.text_playlist_cd95b4), subtitle, coverUrl, accent, round = false)

internal fun topHit(query: String, r: SearchResults): TopHit? {
    val words = SearchQuery.parse(query).text
    fun score(name: String) = SearchText.matchScore(words, name)
    val hits = buildList {
        r.artists.firstOrNull()?.let { a: Artist ->
            add(score(a.name) to a.hit(a.counts(r)))
        }
        r.albums.firstOrNull()?.let { a: Album ->
            add(score(a.title) to a.hit())
        }
        r.songs.firstOrNull()?.let { s: Song ->
            add(score(s.title) to TopHit("song", s.id, s.title, appString(R.string.text_song_bd1189), s.artist, s.artworkUrl, s.accent, round = false, songIndex = 0))
        }
        r.playlists.firstOrNull()?.let { p: Playlist ->
            add(score(p.title) to p.hit())
        }
    }
    return hits.maxByOrNull { it.first }?.second
}

internal class SearchParts(
    val state: SearchUiState,
    val pane: SearchPane,
    // the results a layout's frame was drawn from, kept through the loading between two keystrokes
    val held: SearchPane?,
    val filter: SearchFilter,
    val jumpBackIn: List<Album>,
    val contentPadding: PaddingValues,
    val focus: FocusRequester,
    // the first song, where the down key goes from the field
    val first: FocusRequester,
    val calls: Int,
    val topSongs: Int,
    val likedIds: Set<String>,
    val currentSongId: String,
    val isPlaying: Boolean,
    val downloadedIds: Set<String>,
    val canDownload: Boolean,
    val onQuery: (String) -> Unit,
    val onClear: () -> Unit,
    val onCommit: () -> Unit,
    val onRetry: () -> Unit,
    val onDown: () -> Boolean,
    val onFilter: (SearchFilter) -> Unit,
    val onSelectSource: (String) -> Unit,
    val onToggleLongForm: () -> Unit,
    val refining: Boolean,
    val onRefine: () -> Unit,
    val onFilters: (SearchFilters) -> Unit,
    val onRecentClick: (String) -> Unit,
    val onRemoveRecent: (String) -> Unit,
    val onClearRecents: () -> Unit,
    val onPlayAll: (List<Song>, Int) -> Unit,
    val onOpenDetail: (String, String) -> Unit,
    val onJumpBack: (String, String) -> Unit,
    val onPlayCollection: ((String, String, Boolean) -> Unit)?,
    val onAddToQueue: (Song) -> Unit,
    val onPlayNext: (Song) -> Unit,
    val onToggleLike: (String) -> Unit,
    val onDownload: (Song) -> Unit,
    val onRemoveDownload: (String) -> Unit,
) {
    // fall back to ALL when chosen type has no results
    fun filterFor(r: SearchResults): SearchFilter = if (filter.count(r) > 0) filter else SearchFilter.ALL

    fun listed(r: SearchResults): List<Song> = when (filterFor(r)) {
        SearchFilter.ALL -> r.songs.take(topSongs)
        SearchFilter.SONGS -> r.songs
        else -> emptyList()
    }

    // set while songs are being picked: a click on the card of the best song picks it then, as on its row
    @Composable
    fun pickOf(hit: TopHit, songs: List<Song>): RowPick? {
        val song = songs.getOrNull(hit.songIndex) ?: return null
        return rememberRowPick(song, LocalSelectableSongs.current)?.takeIf { it.active }
    }

    fun open(hit: TopHit, songs: List<Song>) = if (hit.songIndex >= 0) onPlayAll(songs, hit.songIndex) else onOpenDetail(hit.kind, hit.id)

    fun play(hit: TopHit, songs: List<Song>, shuffle: Boolean = false): (() -> Unit)? = when {
        hit.songIndex < 0 -> onPlayCollection?.let { play -> { play(hit.kind, hit.id, shuffle) } }
        shuffle -> null
        else -> ({ onPlayAll(songs, hit.songIndex) })
    }
}

@Composable
fun SearchScreen(
    contentPadding: PaddingValues,
    state: SearchUiState,
    likedIds: Set<String>,
    currentSongId: String,
    isPlaying: Boolean,
    onQuery: (String) -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onAddToQueue: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    downloadedIds: Set<String>,
    onDownload: (Song) -> Unit,
    onRemoveDownload: (String) -> Unit,
    canDownload: Boolean = true,
    recentSearches: List<String> = emptyList(),
    onRecentClick: (String) -> Unit = {},
    onRemoveRecent: (String) -> Unit = {},
    onClearRecents: () -> Unit = {},
    onCommitSearch: () -> Unit = {},
    onRetry: () -> Unit = {},
    // counts the presses of the search shortcut; each one brings the keyboard back to the field
    calls: Int = 0,
    onSelectSource: (String) -> Unit = {},
    onToggleLongForm: () -> Unit = {},
    onFilters: (SearchFilters) -> Unit = {},
    jumpBackIn: List<Album> = emptyList(),
    onPlayCollection: ((kind: String, id: String, shuffle: Boolean) -> Unit)? = null,
) {
    val results = state.results
    val initialFilter = if (state.longForm) SearchFilter.SONGS else SearchFilter.ALL
    var refining by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable(state.longForm) { mutableStateOf(initialFilter) }
    // a tab stays while the search is refined; only an empty field starts over
    LaunchedEffect(state.searching) { if (!state.searching) filter = initialFilter }
    val focus = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // a click takes the focus out of the field; after these the typing goes on
    fun typing(action: () -> Unit) { action(); runCatching { focus.requestFocus() } }
    val commitAnd: (() -> Unit) -> Unit = { action -> onCommitSearch(); action() }
    val gutter = LocalPageGutter.current
    val empty = results.songs.isEmpty() && results.albums.isEmpty() && results.artists.isEmpty() && results.playlists.isEmpty()
    val kind = when {
        state.error != null -> Pane.ERROR
        !state.searching -> if (recentSearches.isEmpty()) Pane.HINT else Pane.RECENTS
        state.loading && empty -> Pane.LOADING
        empty -> Pane.NONE
        else -> Pane.RESULTS
    }
    val pane = remember(kind, state, recentSearches) { SearchPane(kind, state, recentSearches) }
    val held = remember { arrayOfNulls<SearchPane>(1) }
    if (kind == Pane.RESULTS) held[0] = pane else if (kind != Pane.LOADING) held[0] = null
    val layout = LocalUiPrefs.current.searchStyle
    // the arrow keys go on through what the page lists
    BoxWithConstraints(Modifier.fillMaxSize().onKeyEvent { event -> event.step?.let { focusManager.moveFocus(it) } == true }) {
    val parts = SearchParts(
        state, pane, held[0], filter, jumpBackIn, contentPadding, focus, first, calls, topSongs(layout, wide = maxWidth - gutter * 2 >= WideResults),
        likedIds, currentSongId, isPlaying, downloadedIds, canDownload,
        onQuery = onQuery, onClear = { typing { onQuery("") } }, onCommit = { onCommitSearch(); if (state.error != null) onRetry() }, onRetry = onRetry,
        onDown = {
            (kind == Pane.RESULTS || kind == Pane.RECENTS) &&
                (runCatching { first.requestFocus(FocusDirection.Down) }.getOrDefault(false) || focusManager.moveFocus(FocusDirection.Down))
        },
        onFilter = { filter = it }, onSelectSource = { typing { onSelectSource(it) } }, onToggleLongForm = onToggleLongForm,
        refining = refining, onRefine = { refining = !refining }, onFilters = onFilters,
        onRecentClick = { typing { onRecentClick(it) } }, onRemoveRecent = { typing { onRemoveRecent(it) } }, onClearRecents = { typing(onClearRecents) },
        onPlayAll = { songs, i -> commitAnd { onPlayAll(songs, i) } },
        onOpenDetail = { k, id -> commitAnd { onOpenDetail(k, id) } },
        onJumpBack = onOpenDetail,
        onPlayCollection = onPlayCollection?.let { play -> { k, id, shuffle -> commitAnd { play(k, id, shuffle) } } },
        onAddToQueue = onAddToQueue, onPlayNext = onPlayNext, onToggleLike = onToggleLike, onDownload = onDownload, onRemoveDownload = onRemoveDownload,
    )
    // picks outlive the query, so songs from several searches go together; selecting all takes what the open tab lists
    SongPicking(if (kind == Pane.RESULTS) parts.listed(results) else emptyList()) {
    when (layout) {
        PageLayout.SPOTLIGHT -> return@SongPicking SearchSpotlight(parts)
        PageLayout.CONSOLE -> return@SongPicking SearchConsole(parts)
        PageLayout.DRIFT -> return@SongPicking SearchDrift(parts)
        PageLayout.COVER -> return@SongPicking SearchCover(parts)
    }

    val text = rememberFieldText(state.query)
    parts.TakeKeyboard(text)
    Column(Modifier.fillMaxSize()) {
        PageHeader(appString(R.string.text_search_bce064), Modifier.padding(horizontal = gutter))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = gutter), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = text.value,
                onValueChange = { text.type(it, onQuery) },
                modifier = Modifier.weight(1f, fill = false).widthIn(max = PageMetrics.SearchFieldMaxWidth).fillMaxWidth().searchField(parts),
                placeholder = { Text(appString(R.string.text_artists_albums_or_songs_d1863c)) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        parts.Toggle()
                        if (state.query.isNotEmpty()) Icon(Icons.Filled.Close, appString(R.string.text_clear_719ea3), modifier = Modifier.size(36.dp).paperClip(CircleShape)
                            .clickable(onClick = parts.onClear).pointerHoverIcon(PointerIcon.Hand).padding(7.dp))
                    }
                },
                singleLine = true,
                shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(themedCorner(16.dp))),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { parts.onCommit() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
            )
            if (state.sources.size > 1) {
                Spacer(Modifier.width(12.dp))
                SourcePicker(state, parts.onSelectSource)
            }
        }

        parts.Refine(Modifier.padding(horizontal = gutter))
        Spacer(Modifier.height(16.dp))

        SearchPanes(pane) { shown ->
        when (shown.kind) {
            Pane.RECENTS -> RecentSearches(shown.recents, parts.onRecentClick, parts.onRemoveRecent, parts.onClearRecents, contentPadding)
            Pane.RESULTS -> Column {
                val found = shown.state.results
                val effective = parts.filterFor(found)
                FilterChips(effective, found) { filter = it }
                Results(effective, shown.state, parts)
            }
            else -> SearchNotice(parts, shown, Modifier.fillMaxSize())
        }
        }
    }
    }
    }
}

private val KeyEvent.step: FocusDirection? get() = when {
    type != KeyEventType.KeyDown || isCtrlPressed || isShiftPressed || isAltPressed || isMetaPressed -> null
    key == Key.DirectionDown -> FocusDirection.Down
    key == Key.DirectionUp -> FocusDirection.Up
    else -> null
}

private fun Modifier.searchField(p: SearchParts) = focusRequester(p.focus).onPreviewKeyEvent { it.step == FocusDirection.Down && p.onDown() }

@Composable
internal fun SearchPanes(pane: SearchPane, modifier: Modifier = Modifier, content: @Composable (SearchPane) -> Unit) = AnimatedContent(
    targetState = pane,
    modifier = modifier,
    transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null },
    contentKey = { it.kind },
    label = "searchPane",
) { content(it) }

@Composable
internal fun SearchNotice(p: SearchParts, pane: SearchPane, modifier: Modifier = Modifier) = when (pane.kind) {
    Pane.ERROR -> EmptyState(Icons.Outlined.ErrorOutline, appString(R.string.text_search_unavailable_c32b9f), modifier, subtitle = pane.state.error,
        action = appString(R.string.text_try_again_042c86), onAction = p.onRetry)
    Pane.LOADING ->
        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
            LottieLoader(modifier = Modifier.size(72.dp))
        }
    Pane.NONE -> NothingFound(pane.state, p.onFilters, modifier)
    else -> EmptyState(Icons.Filled.Search, appString(R.string.text_search_your_library_d9fa3f), modifier, subtitle = appString(R.string.text_find_any_artist_album_song_or_playlist_9fcb23))
}

@Composable
internal fun SearchBody(p: SearchParts, modifier: Modifier = Modifier, idle: @Composable (SearchPane) -> Unit, results: @Composable (SearchPane) -> Unit) =
    SearchPanes(p.pane, modifier) { shown ->
        when (shown.kind) {
            Pane.RESULTS -> results(shown)
            Pane.HINT, Pane.RECENTS -> idle(shown)
            else -> SearchNotice(p, shown, Modifier.fillMaxSize())
        }
    }

// the field has the keyboard when the page opens, and gets it back on ctrl+f with the last search ready to be typed over
@Composable
private fun SearchParts.TakeKeyboard(text: FieldText) {
    val opened = remember { calls }
    LaunchedEffect(calls) {
        runCatching { focus.requestFocus() }
        if (calls != opened) text.selectAll()
    }
}

@Composable
internal fun SearchInput(
    p: SearchParts,
    style: TextStyle,
    modifier: Modifier = Modifier,
    hint: String = appString(R.string.text_artists_albums_or_songs_d1863c),
    hintColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    caret: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val square = isPaperTheme()
    val text = rememberFieldText(p.state.query)
    val own = text.value
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var hintWidth by remember { mutableStateOf(0) }
    p.TakeKeyboard(text)
    BasicTextField(
        value = own,
        onValueChange = { text.type(it, p.onQuery) },
        modifier = modifier.searchField(p),
        textStyle = style.copy(color = colors.onSurface),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { p.onCommit() }),
        onTextLayout = { layout = it },
        cursorBrush = SolidColor(if (caret) Color.Unspecified else colors.primary),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (own.text.isEmpty()) Text(hint, style = style, color = hintColor, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { hintWidth = it.size.width })
                Box(Modifier.drawWithContent {
                    drawContent()
                    if (!caret || !own.selection.collapsed) return@drawWithContent
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    val at = own.selection.end
                    val edge = if (own.text.isEmpty()) (if (rtl) size.width - hintWidth else hintWidth.toFloat())
                    else layout?.takeIf { at <= it.layoutInput.text.length }?.getCursorRect(at)?.left ?: return@drawWithContent
                    val em = style.fontSize.toPx()
                    val gap = if (at == own.text.length) em * 0.08f else 0f
                    val bar = Size(maxOf(3.dp.toPx(), em * 0.05f), em * 0.8f)
                    drawRoundRect(colors.primary, Offset(if (rtl) edge - gap - bar.width else edge + gap, (size.height - bar.height) / 2f), bar,
                        if (square) CornerRadius.Zero else CornerRadius(bar.width / 2f))
                }) { field() }
            }
        },
    )
}

@Composable
internal fun SearchParts.Track(
    songs: List<Song>,
    i: Int,
    index: Int? = null,
    showArt: Boolean = true,
    lead: (@Composable () -> Unit)? = null,
    badge: String? = null,
    titleStyle: TextStyle? = null,
    tableMinWidth: Dp = PageMetrics.SongTableMinWidth,
) {
    val song = songs[i]
    val line = state.results.lyricLines[song.id]
    Column(if (i == 0) Modifier.focusRequester(first) else Modifier) {
        SongRow(
            song = song,
            isPlaying = song.id == currentSongId && isPlaying,
            isLiked = likedIds.contains(song.id),
            onClick = { onPlayAll(songs, i) },
            onToggleLike = { onToggleLike(song.id) },
            onAddToQueue = { onAddToQueue(song) },
            onPlayNext = { onPlayNext(song) },
            onGoToAlbum = if (song.albumId.isNotBlank()) ({ onOpenDetail("album", song.albumId) }) else null,
            onGoToArtist = if (song.artistId.isNotBlank()) ({ onOpenDetail("artist", song.artistId) }) else null,
            isDownloaded = canDownload && downloadedIds.contains(song.id),
            onDownload = if (canDownload) ({ onDownload(song) }) else null,
            onRemoveDownload = if (canDownload) ({ onRemoveDownload(song.id) }) else null,
            index = index, showArt = showArt, lead = lead, badge = badge, titleStyle = titleStyle, tableMinWidth = tableMinWidth,
        )
        // the lyric that was searched for goes under its song
        if (!line.isNullOrBlank()) LyricLineFound(line, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
    }
}

internal fun sourceIcon(id: String): ImageVector = when (id) {
    "library" -> Icons.Outlined.LibraryMusic
    "discovery" -> Icons.Outlined.PlayCircle
    "spotify" -> Icons.Outlined.GraphicEq
    "soundcloud" -> Icons.Outlined.Cloud
    "apple" -> Icons.Outlined.Album
    else -> Icons.Outlined.MusicNote
}

@Composable
private fun SourcePicker(state: SearchUiState, onSelectSource: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.sources.forEach { source ->
            val selected = source.id == state.selectedSource
            val fill by animateColorAsState(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "sourceFill")
            val tint by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "sourceTint")
            Box(
                Modifier.size(40.dp).paperClip(CircleShape)
                    .background(fill)
                    .selectable(selected = selected, role = Role.RadioButton) { onSelectSource(source.id) }
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(sourceIcon(source.id), source.label,
                    tint = tint,
                    modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun SearchParts.Toggle(modifier: Modifier = Modifier) = RefineToggle(refining || state.filters.active, onRefine, modifier, busy = state.loading && pane.kind == Pane.RESULTS)

@Composable
internal fun SearchParts.Refine(modifier: Modifier = Modifier) = SearchRefine(state, refining, onFilters, onToggleLongForm, modifier)

@Composable
private fun FilterChips(selected: SearchFilter, results: SearchResults, onSelect: (SearchFilter) -> Unit) {
    val available = filtersFor(results)
    val scroll = rememberLazyListState()
    LazyRow(
        Modifier.wheelScrollsHorizontally(scroll), scroll,
        contentPadding = PaddingValues(horizontal = LocalPageGutter.current),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(available.size) { i ->
            val f = available[i]
            val on = f == selected
            val fill by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "chipFill")
            val ink by animateColorAsState(if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "chipInk")
            Text(
                f.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 1,
                modifier = Modifier.paperClip(RoundedCornerShape(50))
                    .background(fill)
                    .selectable(selected = on, role = Role.Tab) { onSelect(f) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Results(filter: SearchFilter, state: SearchUiState, p: SearchParts) {
    val results = state.results
    val onFilter = p.onFilter
    val onOpenDetail = p.onOpenDetail
    val gutter = LocalPageGutter.current
    val listState = rememberResultsPlace(state, filter)
    val songs = results.songs
    val seeAll = appString(R.string.text_see_all_2941c5)
    val songRow: @Composable (Int) -> Unit = { i -> p.Track(songs, i) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - gutter * 2
        val gap = when (filter) {
            SearchFilter.ALL -> PageMetrics.SectionGap
            SearchFilter.SONGS -> 0.dp
            else -> 24.dp
        }
        val shelfFits = shelfColumns(width)
        fun more(count: Int) = seeAll.takeIf { count > shelfFits }
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = pagePadding(p.contentPadding, top = 24.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            when (filter) {
                SearchFilter.ALL -> {
                    val hit = if (width >= WideResults && songs.isNotEmpty()) topHit(state.query, results) else null
                    if (hit != null) {
                        item(key = "top") {
                            TopRow(
                                card = {
                                    TopResultCard(hit, p.pickOf(hit, songs), onOpen = { p.open(hit, songs) }, onPlay = if (hit.songIndex >= 0) p.play(hit, songs) else null)
                                },
                                list = {
                                    Column {
                                        SectionHeader(appString(R.string.text_songs_e1404b),
                                            action = seeAll.takeIf { songs.size > p.topSongs }, onAction = { onFilter(SearchFilter.SONGS) })
                                        Spacer(Modifier.height(PageMetrics.HeaderToContent))
                                        repeat(songs.size.coerceAtMost(p.topSongs)) { songRow(it) }
                                    }
                                },
                            )
                        }
                    } else if (songs.isNotEmpty()) {
                        item(key = "songs") {
                            PageSection(appString(R.string.text_songs_e1404b),
                                action = seeAll.takeIf { songs.size > p.topSongs }, onAction = { onFilter(SearchFilter.SONGS) }) {
                                repeat(songs.size.coerceAtMost(p.topSongs)) { songRow(it) }
                            }
                        }
                    }
                    if (results.artists.isNotEmpty()) item(key = "artists") {
                        PageSection(appString(R.string.text_artists_1528d8), action = more(results.artists.size), onAction = { onFilter(SearchFilter.ARTISTS) }) {
                            AdaptiveShelf(results.artists, bleed = gutter, state = rememberResultsPlace(state)) { artist, w ->
                                ArtistCircle(artist, onClick = { onOpenDetail("artist", artist.id) }, width = w)
                            }
                        }
                    }
                    if (results.albums.isNotEmpty()) item(key = "albums") {
                        PageSection(appString(R.string.text_albums_4c45e7), action = more(results.albums.size), onAction = { onFilter(SearchFilter.ALBUMS) }) {
                            AdaptiveShelf(results.albums, bleed = gutter, state = rememberResultsPlace(state)) { album, w ->
                                AlbumCard(album, onClick = { onOpenDetail("album", album.id) }, width = w)
                            }
                        }
                    }
                    if (results.playlists.isNotEmpty()) item(key = "playlists") {
                        PageSection(appString(R.string.text_playlists_77b69f), action = more(results.playlists.size), onAction = { onFilter(SearchFilter.PLAYLISTS) }) {
                            AdaptiveShelf(results.playlists, bleed = gutter, state = rememberResultsPlace(state)) { playlist, w ->
                                PlaylistCard(playlist, onClick = { onOpenDetail("playlist", playlist.id) }, width = w)
                            }
                        }
                    }
                }
                else -> oneKind(filter, results, width, p)
            }
        }
    }
}

internal fun LazyListScope.oneKind(filter: SearchFilter, results: SearchResults, width: Dp, p: SearchParts, numbered: Boolean = false, tableMinWidth: Dp = PageMetrics.SongTableMinWidth) {
    when (filter) {
        SearchFilter.ALBUMS -> grid(results.albums, width) { album, w ->
            AlbumCard(album, onClick = { p.onOpenDetail("album", album.id) }, width = w)
        }
        SearchFilter.ARTISTS -> grid(results.artists, width) { artist, w ->
            ArtistCircle(artist, onClick = { p.onOpenDetail("artist", artist.id) }, width = w)
        }
        SearchFilter.PLAYLISTS -> grid(results.playlists, width) { playlist, w ->
            PlaylistCard(playlist, onClick = { p.onOpenDetail("playlist", playlist.id) }, width = w)
        }
        else -> {
            item(key = "songs-header") { SongListHeader(showIndex = numbered, tableMinWidth = tableMinWidth) }
            items(results.songs.size) { i -> p.Track(results.songs, i, index = if (numbered) i + 1 else null, tableMinWidth = tableMinWidth) }
        }
    }
}

private fun <T> LazyListScope.grid(items: List<T>, width: Dp, card: @Composable (T, Dp) -> Unit) {
    val columns = shelfColumns(width)
    val itemWidth = shelfItemWidth(width)
    val rows = items.chunked(columns)
    items(rows.size) { r ->
        Row(horizontalArrangement = Arrangement.spacedBy(PageMetrics.ShelfSpacing)) {
            rows[r].forEach { card(it, itemWidth) }
        }
    }
}

@Composable
internal fun TopRow(card: @Composable () -> Unit, list: @Composable () -> Unit) {
    Layout(content = { card(); list() }) { measurables, constraints ->
        val gap = 24.dp.roundToPx()
        val width = constraints.maxWidth
        val cardWidth = ((width - gap) * 0.4f).roundToInt().coerceIn(TopCardMinWidth.roundToPx(), TopCardMaxWidth.roundToPx()).coerceAtMost(width)
        val listPlaceable = measurables[1].measure(Constraints.fixedWidth((width - gap - cardWidth).coerceAtLeast(0)))
        val height = maxOf(listPlaceable.height, TopCardMinHeight.roundToPx())
        val cardPlaceable = measurables[0].measure(Constraints.fixed(cardWidth, height))
        layout(width, height) {
            cardPlaceable.place(0, 0)
            listPlaceable.place(cardWidth + gap, 0)
        }
    }
}

@Composable
private fun TopResultCard(hit: TopHit, pick: RowPick?, onOpen: () -> Unit, onPlay: (() -> Unit)?) {
    val shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(themedCorner(24.dp)))
    Box(
        Modifier.fillMaxSize().auroraPanel(shape)
            .background(Brush.linearGradient(listOf(Color.Transparent, hit.accent.copy(alpha = if (isLightsTheme()) 0.06f else 0.18f))))
            .pressClickable(onClick = if (pick != null) pick::toggle else onOpen).pointerHoverIcon(PointerIcon.Hand)
            .padding(20.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Artwork(hit.art, hit.accent, Modifier.size(112.dp), corner = if (hit.round) 56.dp else 16.dp)
            Spacer(Modifier.weight(1f))
            Text(hit.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = if (onPlay != null) 68.dp else 0.dp))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.padding(end = if (onPlay != null) 68.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(hit.type, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.paperClip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                        .padding(horizontal = 10.dp, vertical = 4.dp))
                if (hit.subtitle.isNotBlank()) {
                    Spacer(Modifier.width(10.dp))
                    Text(hit.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pick != null) PickSpot(pick, Modifier.align(Alignment.BottomEnd).size(56.dp))
        else if (onPlay != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).size(56.dp).paperClip(CircleShape).background(MaterialTheme.colorScheme.primary)
                    .clickable(onClickLabel = appString(R.string.text_play_5d12bd), onClick = onPlay).pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(30.dp))
            }
        }
    }
}

@Composable
private fun RecentSearches(
    recents: List<String>,
    onClick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    contentPadding: PaddingValues,
) {
    val gutter = LocalPageGutter.current
    LazyColumn(
        Modifier.widthIn(max = PageMetrics.SearchFieldMaxWidth + gutter * 2).fillMaxWidth(),
        contentPadding = pagePadding(contentPadding),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(appString(R.string.text_recent_76eec7), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(appString(R.string.text_clear_719ea3), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.paperClip(RoundedCornerShape(50)).clickable(onClick = onClear).pointerHoverIcon(PointerIcon.Hand)
                        .padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
        items(recents.size) { i ->
            val q = recents[i]
            Row(
                Modifier.fillMaxWidth().paperClip(RoundedCornerShape(themedCorner(12.dp))).clickable { onClick(q) }.pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(14.dp))
                Text(q, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.Close, appString(R.string.text_remove_e96390), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp).paperClip(CircleShape).clickable { onRemove(q) }.pointerHoverIcon(PointerIcon.Hand).padding(7.dp))
            }
        }
    }
}

