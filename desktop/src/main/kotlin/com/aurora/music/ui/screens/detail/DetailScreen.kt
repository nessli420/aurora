package com.aurora.music.ui.screens.detail

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.draw.shadow
import com.aurora.music.ui.components.lightsTitle
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.rememberLightsSky
import com.aurora.music.ui.components.LightsTop
import com.aurora.music.ui.components.LightsSky
import com.aurora.music.lights.LightsSong
import com.aurora.music.ui.screens.home.spotlightTint
import com.aurora.music.ui.screens.home.FanStack
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.leadTint
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isBareLook
import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.data.PageLayout
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GraphicEq
import com.aurora.music.ui.theme.paperClip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.lerp as lerpTextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.aurora.music.R
import com.aurora.music.data.LIKE_BUCKET
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.data.likeWindow
import com.aurora.music.data.remote.ArtistInfo
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.DOWNLOADED_ALBUM
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.CollectionMenu
import com.aurora.music.ui.collection.CollectionPage
import com.aurora.music.ui.collection.ratingSubject
import com.aurora.music.ui.rating.albumStars
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.explore.digList
import com.aurora.music.ui.playing.rememberDetailPlayback
import com.aurora.music.model.accent
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.AlbumCard
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.artwork.LikedSongsArtwork
import com.aurora.music.ui.components.CoverKey
import com.aurora.music.ui.components.Eyebrow
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.ReflowingRow
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.components.SongListHeader
import com.aurora.music.ui.components.FullPageButton
import com.aurora.music.ui.components.HoverTooltip
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.playlist.playlistSuggestions
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.layout.pagePadding
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.readableAccent
import com.aurora.music.util.rememberDominantColor
import com.aurora.music.viewmodel.DetailUiState
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.ui.theme.themedCorner
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Sync
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.likePop
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.MotionTokens

private val MetaSeparator = Regex("\\s+[•·]\\s+|\\s*[•·]\\s*$")
private val YearPattern = Regex("(19|20)\\d{2}")
private val CountPattern = Regex("\\d+\\s+(songs?|tracks?)(\\s+you love)?", RegexOption.IGNORE_CASE)
private const val PopularPreview = 5
private val SectionHeaderHeight = 32.dp

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun DetailScreen(
    contentPadding: PaddingValues,
    onMix: (() -> Unit)? = null,
    state: DetailUiState,
    likedIds: Set<String>,
    currentSongId: String,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onShufflePlay: (List<Song>) -> Unit,
    onAddToQueue: (Song) -> Unit,
    // the whole collection in the order chosen here, also when only its first part is on the page
    onPlayNext: (Song) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenDetail: (String, String) -> Unit,
    itemKind: String,
    isItemLiked: Boolean,
    onToggleItemLike: () -> Unit,
    canLikeItem: Boolean = true,
    downloadedIds: Set<String>,
    onDownload: (Song) -> Unit,
    onRemoveDownload: (String) -> Unit,
    onDownloadAll: () -> Unit,
    onRemoveDownloads: () -> Unit,
    onLoadMore: () -> Unit = {},
    canDownload: Boolean = true,
    onEditTags: ((Song) -> Unit)? = null,
    serverTagEditing: Boolean = false,
    // the songs near the scroll position, which is what shows likes made on another account
    onVisibleSongs: (List<Song>) -> Unit = {},
    artistInfo: ArtistInfo? = null,
    onExpand: (() -> Unit)? = null,
    hiddenIds: Set<String> = emptySet(),
    onToggleHidden: ((Song) -> Unit)? = null,
    // "kind:id"; playlists and liked songs remember their sort under it
    collectionKey: String? = null,
    focus: com.aurora.music.data.SongFocus? = null,
    onFocusMissing: () -> Unit = {},
    // an artist page follows instead of liking
    follow: com.aurora.music.ui.components.FollowUi? = null,
    onToggleFollow: () -> Unit = {},
    // set where the playlist's songs can be taken out again
    onRemoveSongs: ((List<Song>, (PlaylistWrite) -> Unit) -> Unit)? = null,
    // reads the whole list, for selecting all of one that loads as it scrolls
    onAllTracks: (suspend () -> List<Song>)? = null,
    suggestions: com.aurora.music.ui.playlist.SuggestionsUi? = null,
    onPlayPlaylist: (List<Song>, Int?, Int, CollectionShuffle) -> Unit = { songs, index, _, mode ->
        if (index == null && mode != CollectionShuffle.OFF) onShufflePlay(songs) else onPlayAll(songs, index ?: 0)
    },
) {
    val sortStore = com.aurora.music.desktop.ui.LocalDesktopContainer.current.settingsStore
    val sorts by sortStore.trackSorts.collectAsStateWithLifecycle(initialValue = null)
    val sortScope = androidx.compose.runtime.rememberCoroutineScope()
    var headerMenu by remember { mutableStateOf(false) }
    // the search comes back with the page as it was left; another collection in the same pane starts without one
    var query by rememberSaveable(collectionKey) { mutableStateOf("") }
    var searchOpen by rememberSaveable(collectionKey) { mutableStateOf(false) }
    var genreChoice by rememberSaveable(collectionKey) { mutableStateOf<String?>(null) }
    var popularExpanded by rememberSaveable(collectionKey) { mutableStateOf(focus != null) }
    // only a search that was just opened takes the keyboard, not one that comes back or is scrolled to
    var justOpened by remember { mutableStateOf(false) }
    val toggleSearch: () -> Unit = { searchOpen = !searchOpen; justOpened = searchOpen; if (!searchOpen) query = "" }
    val searchFocus = remember { FocusRequester() }
    val gutter = LocalPageGutter.current
    val data = state.data
    BackHandler(searchOpen && data != null, toggleSearch)

    if (data == null) {
        Box(Modifier.fillMaxSize()) {
            HeaderIcon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), MaterialTheme.colorScheme.onSurface,
                Modifier.padding(start = gutter - 12.dp, top = 16.dp), onClick = onBack)
            if (onExpand != null) FullPageButton(onExpand, Modifier.align(Alignment.TopEnd).padding(end = gutter - 14.dp, top = 16.dp),
                tint = MaterialTheme.colorScheme.onSurface)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state.loading) LoadingState()
                else EmptyState(Icons.Filled.ErrorOutline, appString(R.string.text_couldn_t_load_8b7b6b))
            }
        }
        return
    }

    val info = data.info
    // play, shuffle and the list all follow the chosen sort
    // a podcast's page sorts its episodes too, newest first until the listener picks another order
    val podcastShow = itemKind == "album" && info.typeLabel.equals("Podcast", true)
    val sortKey = collectionKey?.takeIf { podcastShow ||
        info.typeLabel.equals("Playlist", true) || info.typeLabel.equals("Smart playlist", true) || info.typeLabel.equals("Liked", true)
    }
    val sortOrder = sortKey?.let { sorts?.get(it) } ?: TrackSortOrder()
    val tracks = remember(data.tracks, sortOrder) { sortOrder.apply(data.tracks) }
    val playback = rememberDetailPlayback(itemKind, collectionKey, tracks, info.songCount, onPlayAll, onShufflePlay, onPlayPlaylist)
    val effectiveArt = artistInfo?.imageUrl?.takeIf { info.isArtist && it.isNotBlank() } ?: info.artUrl
    val albumCover = if (itemKind == "album") CoverKey(info.title, info.subtitle,
        tracks.firstNotNullOfOrNull { CoverKey.localPath(it).takeIf(String::isNotBlank) }.orEmpty()) else null
    val tintArtwork = if (effectiveArt.startsWith(com.aurora.music.foryou.MIX_COVER_PREFIX)) effectiveArt.substringAfter('|', "") else effectiveArt
    val isLikedCollection = itemKind == "liked"
    // the northern lights keep their own accent, or take it from the playing song
    val lights = isLightsTheme()
    val accentTarget = if (isLikedCollection || lights) MaterialTheme.colorScheme.primary else rememberDominantColor(tintArtwork, info.accent).value
    // only the header and chips read the tween; the scheme and rows take the target once
    val accent by animateColorAsState(accentTarget, Motion.state(MotionTokens.SLOW), label = "dominant")
    val anchors = remember(data.tracks, itemKind, info.isArtist, info.title) {
        if (itemKind == "album" || info.isArtist) com.aurora.music.ui.screens.player.sourcesAnchors(data.tracks, itemKind == "album", info.title) else emptyList()
    }
    val baseScheme = MaterialTheme.colorScheme
    val accentInk = if (lights) baseScheme.secondary else readableAccent(accentTarget, baseScheme.onBackground.luminance() > 0.5f)
    val albumScheme = remember(baseScheme, accentInk, isLikedCollection) {
        if (isLikedCollection || lights) baseScheme else baseScheme.copy(primary = accentInk, onPrimary = com.aurora.music.ui.theme.onAccent(accentInk))
    }

    val listState = rememberLazyListState()
    val sky = if (isClassicLook() || isBareLook()) rememberLightsSky(listState, remember(collectionKey, info.title) { LightsSong.seed(collectionKey ?: info.title) }) else null
    LaunchedEffect(listState, state.canLoadMore) {
        snapshotFlow {
            val li = listState.layoutInfo
            (li.visibleItemsInfo.lastOrNull()?.index ?: 0) to li.totalItemsCount
        }.collect { (last, count) ->
            if (state.canLoadMore && count > 0 && last >= count - 6) onLoadMore()
        }
    }

    val isAlbum = itemKind == "album"
    val searchable = tracks.size > 5 || searchOpen
    val segments = remember(info.subtitle) { info.subtitle.split(MetaSeparator).map { it.trim() }.filter { it.isNotBlank() } }
    val year = if (isAlbum) segments.firstOrNull { YearPattern.matches(it) } else null
    val described = segments.filterNot { it == year || CountPattern.matches(it) || it.equals(info.typeLabel, true) }
    val albumArtist = if (isAlbum) described.firstOrNull() ?: tracks.map { it.artist }.distinct().singleOrNull() else null
    val albumArtistId = if (!isAlbum) null else tracks.map { it.artistId }.filter { it.isNotBlank() }.distinct().singleOrNull()
        ?: tracks.firstOrNull { it.artist.equals(albumArtist, true) && it.artistId.isNotBlank() }?.artistId
    val description = if (!isAlbum && !info.isArtist) described.joinToString("  •  ").takeIf { it.isNotBlank() } else null
    val metaParts = when {
        info.isArtist -> listOf(info.subtitle).filter { it.isNotBlank() }
        else -> {
            val count = maxOf(info.songCount, tracks.size)
            val seconds = if (tracks.size >= count) tracks.sumOf { it.durationSec } else 0
            buildList {
                if (isAlbum) addAll(described.drop(1))
                year?.let(::add)
                if (count > 0) add(appPlural(R.plurals.track_count, count))
                if (seconds > 0) add(totalLength(seconds))
            }
        }
    }
    val onArtist = albumArtistId?.let { id -> { onOpenDetail("artist", id) } }

    val searchToggle: @Composable (Modifier) -> Unit = { modifier ->
        HeaderIcon(
            if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
            appString(if (searchOpen) R.string.text_close_search_0906f9 else R.string.text_search_tracks_8bc43d),
            MaterialTheme.colorScheme.onSurfaceVariant, modifier, onClick = toggleSearch,
        )
    }
    val mixTools: @Composable (Modifier) -> Unit = { motion ->
        onMix?.let { mix ->
            HeaderIcon(Icons.Filled.GraphicEq, appString(R.string.text_mix_fd7391), MaterialTheme.colorScheme.onSurface, motion, enabled = tracks.size >= 2) { mix() }
        }
        digList(itemKind, collectionKey?.substringAfter(':').orEmpty(), info.title, effectiveArt, tracks)?.let { list ->
            ExploreButton(list, motion) { label, open ->
                TooltipArea(tooltip = { HoverTooltip(label) }, delayMillis = 400) {
                    HeaderIcon(Icons.Filled.Explore, label, MaterialTheme.colorScheme.onSurface, enabled = tracks.isNotEmpty(), onClick = open)
                }
            }
        }
    }
    val sync = com.aurora.music.ui.copying.LocalPlaylistSync.current
    val syncable = com.aurora.music.ui.copying.rememberSyncable(itemKind, collectionKey?.substringAfter(':').orEmpty())
    val listTools: @Composable (Modifier) -> Unit = { motion ->
        if (follow != null) com.aurora.music.ui.components.FollowButton(follow, onToggleFollow, motion.padding(end = 4.dp))
        if (sortKey != null) Box(motion) {
            com.aurora.music.ui.components.TrackSortButton(sortOrder, accent, enabled = tracks.size > 1,
                choices = if (podcastShow) com.aurora.music.ui.components.PODCAST_TRACK_SORTS else com.aurora.music.data.TrackSort.entries,
                label = { com.aurora.music.ui.components.trackSortLabel(it, podcastShow) }) { choice ->
                sortScope.launch { sortStore.setTrackSort(sortKey, sortOrder.pick(choice)) }
            }
        }
        syncable?.let { own ->
            val label = appString(R.string.copy_sync)
            TooltipArea(tooltip = { HoverTooltip(label) }, modifier = motion, delayMillis = 400) {
                HeaderIcon(Icons.Filled.Sync, label, MaterialTheme.colorScheme.onSurface) { sync?.open(own) }
            }
        }
        if (canLikeItem && (itemKind == "album" || itemKind == "playlist" || (itemKind == "artist" && follow == null) || itemKind == com.aurora.music.foryou.MIX_KIND)) {
            val likeTint by animateColorAsState(if (isItemLiked) accent else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "like")
            HeaderIcon(
                if (isItemLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                appString(if (isItemLiked) R.string.text_unlike_e4fc40 else R.string.text_like_c7e02c),
                likeTint, motion,
                glyph = Modifier.likePop(isItemLiked, collectionKey ?: info.title),
                onClick = onToggleItemLike,
            )
        }
        if (canDownload) {
            val allDownloaded = tracks.isNotEmpty() && tracks.all { downloadedIds.contains(it.id) }
            val downloadTint by animateColorAsState(if (allDownloaded) accent else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "download")
            HeaderIcon(
                if (allDownloaded) Icons.Filled.DownloadDone else Icons.Filled.Download,
                appString(if (allDownloaded) R.string.text_remove_downloads_cbe8be else R.string.text_download_a479c9),
                downloadTint, motion,
            ) { if (allDownloaded) onRemoveDownloads() else onDownloadAll() }
        }
        if (searchable) searchToggle(motion)
    }
    val actionsRow: @Composable (Modifier, Boolean) -> Unit = { rowModifier, wrap ->
        ReflowingRow(if (wrap) 4.dp else 0.dp, 4.dp, rowModifier) { motion ->
            com.aurora.music.ui.components.CollectionPlayButton(playback.playButtonOrigin, playback.clickPlay, motion,
                enabled = tracks.isNotEmpty(), accent = accent, showNowPlaying = playback.playlist)
            Spacer(Modifier.width(10.dp))
            val shuffleLabel = appString(playback.shuffleLabel)
            TooltipArea(tooltip = { HoverTooltip(shuffleLabel) }, modifier = motion, delayMillis = 400) {
                HeaderIcon(playback.shuffleIcon, shuffleLabel,
                    if (playback.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    enabled = tracks.isNotEmpty(), onClick = playback.clickShuffle)
            }
            mixTools(motion)
            if (!wrap) Spacer(Modifier.weight(1f))
            listTools(motion)
        }
    }
    val rated = remember(data, itemKind) { if (isAlbum || itemKind == DOWNLOADED_ALBUM) data.ratingSubject() else null }
    val stars = albumStars(rated, info.artUrl)
    val menuButton: @Composable (Color, Modifier) -> Unit = { tint, modifier ->
        Box(modifier) {
            HeaderIcon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), tint) { headerMenu = true }
            CollectionMenu(CollectionItem(itemKind, collectionKey?.substringAfter(':').orEmpty(), info.title, info.subtitle, info.artUrl),
                expanded = headerMenu, page = CollectionPage(data, tracks, playback, onBack), onOpen = onOpenDetail) { headerMenu = false }
        }
    }
    val sortedFocus = focus.takeIf { sortKey == null || sorts != null }
    val highlighted = com.aurora.music.ui.playing.highlightedSong(sortedFocus, tracks, listState, state.loadingMore,
        state.canLoadMore, onLoadMore, onFocusMissing, groupedPreview = if (info.isArtist) PopularPreview else 1)
    val trackRow: @Composable (List<Song>, Int, Int?, Modifier) -> Unit = { list, i, number, rowModifier ->
        val s = list[i]
        val focused = i == highlighted && s.id == focus?.id
        val row = if (focused) rowModifier.background(accentInk.copy(alpha = 0.20f)) else rowModifier
        // The first few artist tracks share one lazy item alongside the artist biography.
        val focusModifier = if (focused && info.isArtist && i < PopularPreview) {
            val requester = remember { BringIntoViewRequester() }
            LaunchedEffect(requester) { requester.bringIntoView() }
            row.bringIntoViewRequester(requester)
        } else row
        SongRow(
            song = s,
            isPlaying = s.id == currentSongId && isPlaying,
            isLiked = likedIds.contains(s.id),
            onClick = { playback.clickSong(list, i) },
            onToggleLike = { onToggleLike(s.id) },
            modifier = focusModifier,
            index = number,
            onAddToQueue = { onAddToQueue(s) },
            onPlayNext = { onPlayNext(s) },
            onGoToAlbum = if (!info.isArtist && s.albumId.isNotBlank()) ({ onOpenDetail("album", s.albumId) }) else null,
            onGoToArtist = if (s.artistId.isNotBlank()) ({ onOpenDetail("artist", s.artistId) }) else null,
            isDownloaded = canDownload && downloadedIds.contains(s.id),
            onDownload = if (canDownload) ({ onDownload(s) }) else null,
            onRemoveDownload = if (canDownload) ({ onRemoveDownload(s.id) }) else null,
            onEditTags = onEditTags?.let { cb -> { cb(s) } },
            serverTagEditing = serverTagEditing,
            showAlbum = !isAlbum,
            showArt = !isAlbum,
            hidden = com.aurora.music.data.stripMergeNamespace(s.id) in hiddenIds,
            onToggleHidden = onToggleHidden?.let { cb -> { cb(s) } },
        )
    }

    MaterialTheme(colorScheme = albumScheme) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val pageHeight = maxHeight
    // The lazy header has its own composition, so it must observe pane-mode changes there.
    val wideHeader by rememberUpdatedState(maxWidth >= 480.dp)
    val padding = pagePadding(contentPadding)
    val contentWidth = (maxWidth - gutter * 2).coerceAtLeast(0.dp)
    val aboutInfo = artistInfo?.takeIf {
        info.isArtist && (it.bio.isNotBlank() || it.tags.isNotEmpty() || it.country.isNotBlank() || it.yearsActive.isNotBlank())
    }
    val sideBySide = aboutInfo != null && maxWidth >= 1200.dp
    val columnGap = 32.dp
    val aboutWidth = ((contentWidth - columnGap) * 0.4f).coerceAtLeast(0.dp)
    val aboutProgress by animateFloatAsState(if (sideBySide) 1f else 0f, spring(stiffness = Spring.StiffnessMedium), label = "artistAbout")
    val popularWidth = (contentWidth - (aboutWidth + columnGap) * aboutProgress).coerceAtLeast(0.dp)

    val isSongMix = info.typeLabel.equals("Playlist", true) || info.typeLabel.equals("Smart playlist", true) || info.typeLabel.equals("Liked", true) || itemKind == com.aurora.music.foryou.MIX_KIND
    val genres = remember(tracks, isSongMix) {
        if (isSongMix) tracks.flatMap { com.aurora.music.data.GenreText.split(it.genre) }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() } else emptyList()
    }
    // one that no song has any more, or that has no chip to turn it off, would only hide songs
    val genreFilter = genreChoice?.takeIf { choice -> genres.size > 1 && genres.any { it.equals(choice, true) } }
    val filtering = searchOpen && query.isNotBlank()
    val found = com.aurora.music.ui.searching.rememberSongsFound(tracks, if (searchOpen) query else "")
    val shown = remember(found, genreFilter) {
        genreFilter?.let { g -> found.filter { com.aurora.music.data.GenreText.matches(it.genre, g) } } ?: found
    }
    val positions = remember(tracks) { tracks.withIndex().associate { it.value.id to it.index + 1 } }
    fun numberOf(i: Int) = if (shown === tracks) i + 1 else positions[shown[i].id]
    // header rows only shift the index down, which the window's margin absorbs
    LaunchedEffect(listState, shown) {
        snapshotFlow { listState.firstVisibleItemIndex / LIKE_BUCKET }.collect { onVisibleSongs(likeWindow(shown, it)) }
    }

    com.aurora.music.ui.playlist.SongPicking(if (info.isArtist && !popularExpanded && !filtering) shown.take(PopularPreview) else shown,
        collectionKey.orEmpty(), onRemoveSongs, all = tracks,
        fetchAll = onAllTracks.takeIf { (state.canLoadMore || state.loadingMore) && !info.isArtist && shown === tracks }) {
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = padding) {
        item(key = "header") {
            DetailHeaderLayout(wideHeader, Modifier.bleed(gutter)) { wide ->
                if (!isClassicLook()) {
                    val stacked = isSongMix && look() == PageLayout.DRIFT && !isLikedCollection
                    val head: @Composable () -> Unit = { DetailLookHeader(DetailHead(
                        kind = info.typeLabel.localizedMediaType(), title = info.title, by = albumArtist.orEmpty(), onBy = onArtist, description = description.orEmpty(), facts = metaParts,
                        artist = info.isArtist, tint = if (isLikedCollection) leadTint() else spotlightTint(tintArtwork, info.accent), enabled = tracks.isNotEmpty(), playback = playback, onBack = onBack,
                        artwork = { modifier, corner -> if (isLikedCollection) LikedSongsArtwork(modifier, corner = corner) else Artwork(effectiveArt, info.accent, modifier, corner = corner, animated = albumCover) },
                        stack = if (stacked) ({ cover -> FanStack(effectiveArt, info.accent, cover, { 1f }) }) else null,
                        corner = {
                            if (onExpand != null) FullPageButton(onExpand, tint = MaterialTheme.colorScheme.onSurface)
                            menuButton(MaterialTheme.colorScheme.onSurface, Modifier.offset(x = 12.dp))
                        },
                        titled = { title -> com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist, title) },
                        tools = { mixTools(Modifier); listTools(Modifier) }, stars = stars,
                    ), wide, pageHeight, gutter) }
                    if (sky != null) LightsTop(sky, Modifier.fillMaxWidth()) { head() } else head()
                } else if (sky != null) {
                    LightsDetailHeader(sky, info.title, pageHeight, gutter) { headerArt, titleStyle ->
                        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                            HeaderIcon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), MaterialTheme.colorScheme.onSurface,
                                Modifier.offset(x = (-12).dp), onClick = onBack)
                            Spacer(Modifier.weight(1f))
                            if (onExpand != null) FullPageButton(onExpand, Modifier.offset(x = 12.dp), tint = MaterialTheme.colorScheme.onSurface)
                            menuButton(MaterialTheme.colorScheme.onSurface, Modifier.offset(x = 12.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            val round = if (info.isArtist) CircleShape else RoundedCornerShape(10.dp)
                            Box(Modifier.shadow(18.dp, round, ambientColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f), spotColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))) {
                                if (isLikedCollection) LikedSongsArtwork(Modifier.size(headerArt), corner = 10.dp)
                                else Artwork(effectiveArt, info.accent, Modifier.size(headerArt), corner = if (info.isArtist) headerArt / 2 else 20.dp, animated = albumCover)
                            }
                            Spacer(Modifier.width(24.dp))
                            Column(Modifier.weight(1f)) {
                                com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                                    Text(info.title, style = titleStyle, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        modifier = it.animateContentSize(Motion.state()))
                                }
                                if (description != null) Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).widthIn(max = 640.dp))
                                Spacer(Modifier.height(4.dp))
                                MetaLine(albumArtist, onArtist, listOf(info.typeLabel.localizedMediaType()).filter { it.isNotBlank() } + metaParts, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant)
                                stars?.invoke(false)
                                Spacer(Modifier.height(if (stars == null) 12.dp else 4.dp))
                                actionsRow(Modifier.fillMaxWidth(), true)
                            }
                        }
                    }
                } else if (wide) {
                    WideDetailHeader(pageHeight, gutter, accent) { headerArt, artGap, titleStyle ->
                        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                            HeaderIcon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), MaterialTheme.colorScheme.onSurface,
                                Modifier.offset(x = (-12).dp), onClick = onBack)
                            Spacer(Modifier.weight(1f))
                            if (onExpand != null) FullPageButton(onExpand, Modifier.offset(x = 12.dp), tint = MaterialTheme.colorScheme.onSurface)
                            menuButton(MaterialTheme.colorScheme.onSurface, Modifier.offset(x = 12.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            if (isLikedCollection) LikedSongsArtwork(Modifier.size(headerArt), corner = 20.dp)
                            else Artwork(effectiveArt, info.accent, Modifier.size(headerArt), corner = if (info.isArtist) headerArt / 2 else 20.dp, animated = albumCover)
                            Spacer(Modifier.width(artGap))
                            Column(Modifier.weight(1f)) {
                                Eyebrow(info.typeLabel.localizedMediaType(), accentInk)
                                Spacer(Modifier.height(6.dp))
                                com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                                    Text(info.title, style = titleStyle, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = it.animateContentSize(Motion.state()))
                                }
                                if (description != null) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.animateContentSize(Motion.state()))
                                }
                                Spacer(Modifier.height(8.dp))
                                MetaLine(albumArtist, onArtist, metaParts, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant)
                                if (stars != null) { Spacer(Modifier.height(4.dp)); stars(false) }
                                Spacer(Modifier.height(if (stars == null) 16.dp else 8.dp))
                                actionsRow(Modifier.fillMaxWidth(), true)
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth()) {
                        Box(Modifier.fillMaxWidth().height(minOf(420.dp, pageHeight * 0.55f))) {
                            Box(Modifier.matchParentSize().detailArtworkFade()) {
                                if (isLikedCollection) LikedSongsArtwork(Modifier.matchParentSize(), corner = 0.dp)
                                else Artwork(effectiveArt, info.accent, Modifier.matchParentSize(), corner = 0.dp, animated = albumCover)
                                Box(Modifier.fillMaxWidth().height(130.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))))
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = gutter - 12.dp, end = gutter - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                HeaderIcon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), Color.White, onClick = onBack)
                                Spacer(Modifier.weight(1f))
                                if (onExpand != null) FullPageButton(onExpand, tint = Color.White)
                                menuButton(Color.White, Modifier)
                            }
                            // the art fades into the page, so light pages need dark type under the title
                            val lightPage = MaterialTheme.colorScheme.background.luminance() > 0.5f
                            val ink = if (lightPage) MaterialTheme.colorScheme.onSurface else Color.White
                            Column(Modifier.align(Alignment.BottomStart).padding(start = gutter, end = gutter, bottom = if (stars == null) 14.dp else 4.dp)) {
                                Eyebrow(info.typeLabel.localizedMediaType(), if (lightPage) MaterialTheme.colorScheme.primary else accent)
                                Spacer(Modifier.height(6.dp))
                                com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                                    Text(info.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black, color = ink,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = it)
                                }
                                if (description != null) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(description, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.85f),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.height(4.dp))
                                MetaLine(albumArtist, onArtist, metaParts, ink, ink.copy(alpha = 0.85f))
                            }
                        }
                        // below the fixed height of the artwork, where large text has room
                        if (stars != null) Box(Modifier.padding(start = gutter)) { stars(false) }
                        actionsRow(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 8.dp), false)
                    }
                }
            }
        }

        if (searchable) item(key = "search") {
            LaunchedEffect(justOpened) {
                if (justOpened) runCatching { searchFocus.requestFocus() }
                justOpened = false
            }
            AnimatedVisibility(visible = searchOpen) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.padding(top = 16.dp).widthIn(max = 480.dp).fillMaxWidth().focusRequester(searchFocus),
                    placeholder = { Text(appString(R.string.search_collection)) },
                    leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingIcon = {
                        if (query.isNotEmpty()) Icon(Icons.Filled.Close, appString(R.string.text_clear_719ea3),
                            modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { query = ""; searchFocus.requestFocus() }.pointerHoverIcon(PointerIcon.Hand).padding(8.dp))
                    },
                    singleLine = true,
                    shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(themedCorner(14.dp))),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = MaterialTheme.colorScheme.primary,
                    ),
                )
            }
        }

        if (genres.size > 1) item(key = "genres") {
            ReflowingRow(8.dp, 8.dp, Modifier.fillMaxWidth().padding(top = 16.dp)) { motion ->
                (listOf<String?>(null) + genres).forEach { genre ->
                    val selected = if (genre == null) genreFilter == null else genreFilter.equals(genre, true)
                    if (!isClassicLook()) {
                        FilterChip(selected, { genreChoice = genre }, { Text(genre ?: appString(R.string.text_all_6a7208)) }, motion)
                        return@forEach
                    }
                    val chipInk by animateColorAsState(if (selected) accent else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "genreInk")
                    val chipFill by animateColorAsState(if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "genreFill")
                    val chipLine by animateColorAsState(accent.copy(alpha = if (selected) 0.6f else 0f), Motion.state(), label = "genreLine")
                    Text(
                        genre ?: appString(R.string.text_all_6a7208),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Black else FontWeight.Medium,
                        color = chipInk,
                        modifier = motion
                            .paperClip(RoundedCornerShape(50))
                            .background(chipFill)
                            .border(1.dp, chipLine, com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(50)))
                            .selectable(selected, role = Role.Tab) { genreChoice = genre }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }
        }

        if (info.isArtist) {
            val popular = if (popularExpanded || filtering) shown else shown.take(PopularPreview)
            val popularHeader: @Composable (Modifier) -> Unit = { headerModifier ->
                SectionHeader(
                    appString(R.string.text_popular_9bc2c5),
                    headerModifier.heightIn(min = SectionHeaderHeight),
                    action = if (!filtering && shown.size > PopularPreview) appString(if (popularExpanded) R.string.text_show_less_4c852b else R.string.text_see_all_2941c5) else null,
                    onAction = { popularExpanded = !popularExpanded },
                )
            }
            if (popular.isNotEmpty() || sideBySide) {
                item(key = 0) {
                    Row(Modifier.fillMaxWidth().animateContentSize(Motion.state()).padding(top = 28.dp)) {
                        Column(Modifier.width(popularWidth)) {
                            popularHeader(Modifier)
                            Spacer(Modifier.height(PageMetrics.HeaderToContent))
                            repeat(minOf(popular.size, PopularPreview)) { i -> trackRow(popular, i, i + 1, Modifier) }
                            if (popular.isEmpty() && tracks.isNotEmpty()) EmptyState(Icons.Filled.Search, appString(R.string.text_no_results_b993b0))
                        }
                        if (aboutInfo != null && aboutProgress > 0f) {
                            Box(Modifier.weight(1f).clipToBounds()) {
                                ArtistAbout(aboutInfo, accent, Modifier.wrapContentWidth(Alignment.Start, unbounded = true)
                                    .width(aboutWidth + columnGap).padding(start = columnGap), card = true)
                            }
                        }
                    }
                }
                if (popular.size > PopularPreview) items(popular.size - PopularPreview, key = { it + 1 }) { j ->
                    val i = j + PopularPreview
                    trackRow(popular, i, i + 1, Modifier.width(popularWidth))
                }
            } else if (tracks.isNotEmpty()) {
                item(key = "empty") { EmptyState(Icons.Filled.Search, appString(R.string.text_no_results_b993b0)) }
            }

            val (short, full) = data.albums.partition { it.typeLabel == "EP" || it.typeLabel == "Single" }
            val shelves: List<Pair<String, List<Album>>> = if (short.size <= 2) {
                listOf(appString(if (full.isEmpty()) R.string.text_eps_singles_f6feb2 else R.string.text_albums_4c45e7) to full + short)
            } else {
                listOf(appString(R.string.text_albums_4c45e7) to full, appString(R.string.text_eps_singles_f6feb2) to short)
            }
            shelves.filter { it.second.isNotEmpty() }.forEach { (title, albums) ->
                item(key = "shelf-$title") {
                    PageSection(title, Modifier.padding(top = PageMetrics.SectionGap), count = albums.size.takeIf { it > 1 }) {
                        AdaptiveShelf(albums, bleed = gutter, key = { it.id }) { album, width ->
                            AlbumCard(album, onClick = { onOpenDetail("album", album.id) }, width = width)
                        }
                    }
                }
            }
            if (aboutInfo != null) item(key = "about") {
                AnimatedVisibility(!sideBySide) {
                    ArtistAbout(aboutInfo, accent, Modifier.padding(top = PageMetrics.SectionGap), card = false)
                }
            }
        } else {
            item(key = "columns") {
                SongListHeader(Modifier.padding(top = 20.dp), showIndex = true, showArt = !isAlbum, showAlbum = !isAlbum)
            }
            items(shown.size, key = { it }) { i -> trackRow(shown, i, numberOf(i), Modifier) }
            if (shown.isEmpty() && !state.loadingMore && !state.canLoadMore) item(key = "empty") {
                if (tracks.isEmpty()) EmptyState(Icons.Filled.MusicNote, appString(R.string.text_no_songs_e6bbe2))
                else EmptyState(Icons.Filled.Search, appString(R.string.text_no_results_b993b0))
            }
        }

        if (state.loadingMore) {
            item(key = "more") {
                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                    LottieLoader(modifier = Modifier.size(40.dp))
                }
            }
        }
        if (suggestions != null && genreFilter == null && !filtering && !state.loadingMore && !state.canLoadMore) playlistSuggestions(suggestions)
    }
    }
    }
    }
}

@Composable
private fun WideDetailHeader(
    pageHeight: Dp,
    gutter: Dp,
    accent: Color,
    content: @Composable (art: Dp, gap: Dp, title: TextStyle) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val heightRoom = ((pageHeight - 620.dp) / 160.dp).coerceIn(0f, 1f)
        val widthRoom = ((maxWidth - 640.dp) / 240.dp).coerceIn(0f, 1f)
        val largeRoom = ((maxWidth - 1200.dp) / 200.dp).coerceIn(0f, 1f)
        val art = lerp(144.dp, lerp(lerp(160.dp, 200.dp, widthRoom), 232.dp, largeRoom), heightRoom)
        val typography = MaterialTheme.typography
        val mediumTitle = lerpTextStyle(typography.headlineLarge, typography.displayMedium,
            ((maxWidth - 1000.dp) / 160.dp).coerceIn(0f, 1f) * heightRoom)
        Column(
            Modifier.padding(start = gutter / 2, end = gutter / 2, top = 12.dp)
                .detailHeaderGlow(accent)
                .padding(start = gutter / 2, end = gutter / 2, top = 4.dp, bottom = 24.dp),
        ) {
            content(art, lerp(24.dp, 32.dp, widthRoom), lerpTextStyle(mediumTitle, typography.displayLarge, largeRoom * heightRoom))
        }
    }
}

// the cover stands on the horizon under the curtain; a low or narrow page has less sky and a smaller cover
@Composable
private fun LightsDetailHeader(sky: LightsSky, name: String, pageHeight: Dp, gutter: Dp, content: @Composable ColumnScope.(art: Dp, title: TextStyle) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val tall = ((pageHeight - 400.dp) / 220.dp).coerceIn(0f, 1f)
    val wide = ((maxWidth - 520.dp) / 380.dp).coerceIn(0f, 1f)
    val large = ((maxWidth - 1200.dp) / 300.dp).coerceIn(0f, 1f) * ((pageHeight - 680.dp) / 140.dp).coerceIn(0f, 1f)
    val room = minOf(tall, wide)
    val art = lerp(lerp(128.dp, 188.dp, room), 232.dp, large)
    val type = MaterialTheme.typography
    LightsTop(sky, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(min = 64.dp + art + lerp(20.dp, 64.dp, tall)).padding(start = gutter, end = gutter, top = 4.dp, bottom = 16.dp)) {
            content(art, lerpTextStyle(type.headlineLarge, lightsTitle(name), room))
        }
    }
}

@Composable
private fun DetailHeaderLayout(wide: Boolean, modifier: Modifier, content: @Composable (Boolean) -> Unit) {
    // The transition keeps a composition for each mode. Both need the current cover size and callbacks mid-drag.
    val latestContent by rememberUpdatedState(content)
    AnimatedContent(
        targetState = wide,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()))
                .using(SizeTransform(clip = false) { _, _ -> spring(stiffness = Spring.StiffnessMedium) })
        },
        label = "detailHeaderLayout",
    ) { latestContent(it) }
}

private fun Modifier.bleed(amount: Dp): Modifier = layout { measurable, constraints ->
    val extra = amount.roundToPx()
    val width = constraints.maxWidth + extra * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

private fun totalLength(seconds: Int): String {
    val minutes = ((seconds + 30) / 60).coerceAtLeast(1)
    return if (minutes >= 60) appString(R.string.text_h_m_4dc25f, minutes / 60, minutes % 60)
    else appString(R.string.text_min_5c8f84, minutes)
}

@Composable
private fun HeaderIcon(
    icon: ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    glyph: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Icon(icon, label, tint = tint,
        modifier = modifier.size(48.dp).paperClip(CircleShape).clickable(enabled = enabled, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(12.dp).then(glyph))
}

@Composable
private fun MetaLine(artist: String?, onArtist: (() -> Unit)?, parts: List<String>, strong: Color, muted: Color) {
    if (artist.isNullOrBlank() && parts.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!artist.isNullOrBlank()) {
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Text(
                artist,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = strong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textDecoration = if (hovered && onArtist != null) TextDecoration.Underline else null,
                modifier = Modifier.weight(1f, fill = false).then(
                    if (onArtist != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onArtist).pointerHoverIcon(PointerIcon.Hand)
                    else Modifier
                ),
            )
        }
        if (parts.isNotEmpty()) {
            Text(
                (if (artist.isNullOrBlank()) "" else "  •  ") + parts.joinToString("  •  "),
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistAbout(info: ArtistInfo, accent: Color, modifier: Modifier, card: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    var clipped by remember(info.bio) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        SectionHeader(appString(R.string.text_about_6b21fb), Modifier.heightIn(min = SectionHeaderHeight))
        Spacer(Modifier.height(PageMetrics.HeaderToContent))
        Column(
            if (card && isClassicLook()) Modifier.fillMaxWidth().auroraPanel(MaterialTheme.shapes.large).padding(20.dp)
            else if (card && !isBareLook()) Modifier.fillMaxWidth().lookPanel().padding(20.dp)
            else Modifier.widthIn(max = PageMetrics.ReadingMaxWidth)
        ) {
            val meta = listOf(info.country, info.yearsActive).filter { it.isNotBlank() }.joinToString("  •  ")
            if (meta.isNotBlank()) {
                Text(meta, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = accent)
                Spacer(Modifier.height(8.dp))
            }
            if (info.bio.isNotBlank()) {
                Text(
                    info.bio,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 5,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
                    modifier = Modifier.widthIn(max = PageMetrics.ReadingMaxWidth).animateContentSize(Motion.state(MotionTokens.STANDARD)).clickable(enabled = clipped || expanded) { expanded = !expanded },
                )
                if (clipped || expanded) Text(
                    appString(if (expanded) R.string.text_show_less_4c852b else R.string.text_show_more_25911d),
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                    modifier = Modifier.paperClip(RoundedCornerShape(50)).clickable { expanded = !expanded }.pointerHoverIcon(PointerIcon.Hand).padding(vertical = 4.dp),
                )
            }
            if (info.tags.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                ReflowingRow(8.dp, 8.dp) { motion ->
                    info.tags.forEach { tag ->
                        Text(
                            tag,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = motion.paperClip(RoundedCornerShape(50))
                                .background(if (card) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}
