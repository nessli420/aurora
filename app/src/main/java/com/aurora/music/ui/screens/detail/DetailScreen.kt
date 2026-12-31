package com.aurora.music.ui.screens.detail

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.LitTop
import com.aurora.music.ui.components.OpenSky
import com.aurora.music.lights.LightsSong
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.shadow
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isCoverLook
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.ui.theme.paperClip

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GraphicEq
import com.aurora.music.ui.theme.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.model.Song
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.DOWNLOADED_ALBUM
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.CollectionMenu
import com.aurora.music.ui.copying.LocalPlaylistSync
import com.aurora.music.ui.copying.rememberSyncable
import com.aurora.music.ui.collection.CollectionPage
import com.aurora.music.ui.collection.ratingSubject
import com.aurora.music.ui.rating.albumStars
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.explore.digList
import com.aurora.music.ui.playing.rememberDetailPlayback
import com.aurora.music.ui.artwork.LikedSongsArtwork
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.CoverKey
import com.aurora.music.ui.components.Eyebrow
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.playlist.playlistSuggestions
import com.aurora.music.viewmodel.DetailUiState
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.model.accent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.ui.text.style.TextOverflow
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LoadingState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.likePop
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.MotionTokens
import com.aurora.music.ui.components.glass.GlassIconButton
import com.aurora.music.ui.theme.LocalGlassAmbient
import com.aurora.music.ui.theme.glassCard
import com.aurora.music.ui.theme.glassChip
import com.aurora.music.ui.theme.isGlassTheme
import com.aurora.music.ui.theme.liveGlassSupported
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    contentPadding: PaddingValues,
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
    // the tracks near the scroll position, for hearts liked on other accounts
    onVisibleSongs: (List<Song>) -> Unit = {},
    onMix: () -> Unit = {},
    canDownload: Boolean = true,
    onEditTags: ((Song) -> Unit)? = null,
    serverTagEditing: Boolean = false,
    artistInfo: com.aurora.music.data.remote.ArtistInfo? = null,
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
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val glass = isGlassTheme()
    val lights = isLightsTheme()
    // every page has folds of its own
    val seed = remember(collectionKey) { LightsSong.seed(collectionKey.orEmpty()) }
    val ambient = LocalGlassAmbient.current
    val sortStore = (androidx.compose.ui.platform.LocalContext.current.applicationContext as com.aurora.music.AuroraApplication).container.settingsStore
    val sorts by sortStore.trackSorts.collectAsStateWithLifecycle(initialValue = null)
    val sortScope = androidx.compose.runtime.rememberCoroutineScope()
    var headerMenu by remember { mutableStateOf(false) }
    // the search comes back with the page as it was left; another collection in the same pane starts without one
    var query by rememberSaveable(collectionKey) { mutableStateOf("") }
    var searchOpen by rememberSaveable(collectionKey) { mutableStateOf(false) }
    var genreChoice by rememberSaveable(collectionKey) { mutableStateOf<String?>(null) }
    // only a search that was just opened brings up the keyboard, not one that comes back or is scrolled to
    var justOpened by remember { mutableStateOf(false) }
    val toggleSearch: () -> Unit = { searchOpen = !searchOpen; justOpened = searchOpen; if (!searchOpen) query = "" }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val data = state.data
    androidx.activity.compose.BackHandler(searchOpen && data != null, toggleSearch)

    if (data == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (lights) LitTop(seed = seed) {}
            Row(Modifier.fillMaxWidth().padding(top = topInset + 6.dp, start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp))
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state.loading) LoadingState()
                else EmptyState(Icons.Filled.ErrorOutline, appString(R.string.text_couldn_t_load_8b7b6b))
            }
        }
        return
    }

    val info = data.info
    val isSongMix = info.typeLabel.equals("Playlist", true) || info.typeLabel.equals("Smart playlist", true) || info.typeLabel.equals("Liked", true) || itemKind == com.aurora.music.foryou.MIX_KIND
    // play, shuffle and the list all follow the chosen sort
    // a podcast's page sorts its episodes too, newest first until the listener picks another order
    val podcastShow = itemKind == "album" && info.typeLabel.equals("Podcast", true)
    val sortKey = collectionKey?.takeIf { podcastShow || isSongMix }
    val sortOrder = sortKey?.let { sorts?.get(it) } ?: com.aurora.music.data.TrackSortOrder()
    val tracks = remember(data.tracks, sortOrder) { sortOrder.apply(data.tracks) }
    val playback = rememberDetailPlayback(itemKind, collectionKey, tracks, info.songCount, onPlayAll, onShufflePlay, onPlayPlaylist)
    // artists often lack a server image fall back to enriched wiki photo
    val likedSongs = itemKind == "liked"
    val effectiveArt = info.artUrl.ifBlank { artistInfo?.imageUrl.orEmpty() }
    val albumCover = if (itemKind == "album") CoverKey(info.title, info.subtitle, tracks.firstOrNull { it.path.isNotBlank() }?.path.orEmpty()) else null
    val baseScheme = MaterialTheme.colorScheme
    // the northern lights keep their own accent, their colours can follow a cover by themselves
    val accentTarget = if (likedSongs || lights) baseScheme.primary else com.aurora.music.util.rememberDominantTarget(effectiveArt, info.accent).value
    val anchors = remember(data.tracks, itemKind, info.isArtist, info.title) {
        if (itemKind == "album" || info.isArtist) com.aurora.music.ui.screens.player.sourcesAnchors(data.tracks, itemKind == "album", info.title) else emptyList()
    }
    // only the header and chips read the tween; the scheme and rows take the target once
    val accent by androidx.compose.animation.animateColorAsState(accentTarget, Motion.state(MotionTokens.SLOW), label = "dominant")
    val accentInk = if (lights) baseScheme.primary else com.aurora.music.ui.theme.readableAccent(accentTarget, baseScheme.background.luminance() < 0.5f)
    com.aurora.music.ui.theme.ProvideContextAccent(accentInk)
    val albumScheme = if (likedSongs || lights) baseScheme else remember(baseScheme, accentInk) {
        baseScheme.copy(primary = accentInk, onPrimary = com.aurora.music.ui.theme.onAccent(accentInk))
    }
    val headerArtwork: @Composable (Modifier, Dp) -> Unit = { modifier, corner ->
        if (likedSongs) LikedSongsArtwork(modifier, corner = corner)
        else Artwork(effectiveArt, info.accent, modifier, corner = corner, animated = albumCover)
    }
    // the header accent animates on open so list derivations stay out of the per-frame path
    val genres = remember(tracks, isSongMix) {
        if (isSongMix) tracks.flatMap { com.aurora.music.data.GenreText.split(it.genre) }
            .distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER) else emptyList()
    }
    // one that no song has any more, or that has no chip to turn it off, would only hide songs
    val genreFilter = genreChoice?.takeIf { choice -> genres.size > 1 && genres.any { it.equals(choice, true) } }
    val found = com.aurora.music.ui.searching.rememberSongsFound(tracks, if (searchOpen) query else "")
    val shown = remember(found, genreFilter) {
        genreFilter?.let { g -> found.filter { com.aurora.music.data.GenreText.matches(it.genre, g) } } ?: found
    }
    val allDownloaded = remember(tracks, downloadedIds) { tracks.isNotEmpty() && tracks.all { downloadedIds.contains(it.id) } }
    val albumShelves = remember(data.albums) { data.albums.partition { it.typeLabel == "EP" || it.typeLabel == "Single" } }
    val collectionMeta = remember(tracks, info.songCount, info.followers, info.statsLine) {
        if (info.statsLine) collectionMeta(tracks, info.songCount, info.followers) else ""
    }

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val sortedFocus = focus.takeIf { sortKey == null || sorts != null }
    val highlighted = com.aurora.music.ui.playing.highlightedSong(sortedFocus, tracks, listState, state.loadingMore,
        state.canLoadMore, onLoadMore, onFocusMissing)
    androidx.compose.runtime.LaunchedEffect(listState, state.canLoadMore) {
        androidx.compose.runtime.snapshotFlow {
            val li = listState.layoutInfo
            (li.visibleItemsInfo.lastOrNull()?.index ?: 0) to li.totalItemsCount
        }.collect { (last, count) ->
            if (state.canLoadMore && count > 0 && last >= count - 6) onLoadMore()
        }
    }
    // header rows only shift the index down, which the window's margin absorbs
    androidx.compose.runtime.LaunchedEffect(listState, shown) {
        androidx.compose.runtime.snapshotFlow { listState.firstVisibleItemIndex / com.aurora.music.data.LIKE_BUCKET }
            .collect { onVisibleSongs(com.aurora.music.data.likeWindow(shown, it)) }
    }

    val likeable = canLikeItem && (itemKind == "album" || itemKind == "playlist" || (itemKind == "artist" && follow == null) || itemKind == com.aurora.music.foryou.MIX_KIND)
    val sync = LocalPlaylistSync.current
    val syncable = rememberSyncable(itemKind, collectionKey?.substringAfter(':').orEmpty())
    // sort, sync, like and download, in the header of either look
    val digButton: @Composable () -> Unit = {
        digList(itemKind, collectionKey?.substringAfter(':').orEmpty(), info.title, effectiveArt, tracks)?.let { list ->
            ExploreButton(list) { label, open ->
                Icon(Icons.Filled.Explore, label, tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(enabled = tracks.isNotEmpty(), onClick = open).padding(12.dp))
            }
        }
    }
    val tools: @Composable () -> Unit = {
                if (sortKey != null) com.aurora.music.ui.components.TrackSortButton(sortOrder, accent, enabled = tracks.size > 1,
                    choices = if (podcastShow) com.aurora.music.ui.components.PODCAST_TRACK_SORTS else com.aurora.music.data.TrackSort.entries,
                    label = { com.aurora.music.ui.components.trackSortLabel(it, podcastShow) }) { choice ->
                    sortScope.launch { sortStore.setTrackSort(sortKey, sortOrder.pick(choice)) }
                }
                syncable?.let { own ->
                    Icon(Icons.Filled.Sync, appString(R.string.copy_sync), tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable { sync?.open(own) }.padding(12.dp))
                }
                if (likeable) {
                    val likeTint by animateColorAsState(if (isItemLiked) accent else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "like")
                    Icon(
                        if (isItemLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (isItemLiked) appString(R.string.text_unlike_e4fc40) else appString(R.string.text_like_c7e02c),
                        tint = likeTint,
                        modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable { onToggleItemLike() }.padding(12.dp)
                            .likePop(isItemLiked, collectionKey ?: info.title),
                    )
                }
                if (canDownload) {
                    val downloadTint by animateColorAsState(if (allDownloaded) accent else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "download")
                    Icon(
                        if (allDownloaded) Icons.Filled.DownloadDone else Icons.Filled.Download,
                        if (allDownloaded) appString(R.string.text_remove_downloads_cbe8be) else appString(R.string.text_download_a479c9),
                        tint = downloadTint,
                        modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable {
                            if (allDownloaded) onRemoveDownloads() else onDownloadAll()
                        }.padding(12.dp),
                    )
                }
    }
    val actionsRow: @Composable (Modifier, Boolean) -> Unit = { rowModifier, wrap ->
            FlowRow(
                rowModifier,
                horizontalArrangement = if (wrap) Arrangement.spacedBy(4.dp) else Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // two groups, so a narrow or large-type screen wraps the secondary actions together instead of orphaning one
                Row(verticalAlignment = Alignment.CenterVertically) {
                com.aurora.music.ui.components.CollectionPlayButton(playback.playButtonOrigin, playback.clickPlay,
                    enabled = tracks.isNotEmpty(), accent = accent, showNowPlaying = playback.playlist)
                val shuffleTint = if (playback.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                if (glass) {
                    Spacer(Modifier.width(10.dp))
                    GlassIconButton(playback.shuffleIcon, appString(playback.shuffleLabel), onClick = playback.clickShuffle,
                        modifier = Modifier.size(44.dp), tint = shuffleTint, enabled = tracks.isNotEmpty())
                } else {
                Spacer(Modifier.width(6.dp))
                Icon(
                    playback.shuffleIcon, appString(playback.shuffleLabel), tint = shuffleTint,
                    modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(enabled = tracks.isNotEmpty(), onClick = playback.clickShuffle).padding(12.dp),
                )
                }
                com.aurora.music.ui.theme.TextButton(onClick = onMix, enabled = tracks.isNotEmpty()) {
                    Icon(Icons.Filled.GraphicEq, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp)); Text(appString(R.string.text_mix_fd7391), maxLines = 1)
                }
                if (follow == null) digButton()
                }
                if (follow != null) com.aurora.music.ui.components.FollowButton(follow, onToggleFollow, Modifier.padding(end = 4.dp))
                Row(if (glass && (sortKey != null || syncable != null || likeable || canDownload)) Modifier.glassChip() else Modifier, verticalAlignment = Alignment.CenterVertically) {
                // next to the follow button it would leave the download alone on a line
                if (follow != null) digButton()
                tools()
                }
            }
    }
    val rated = remember(data, itemKind) { if (itemKind == "album" || itemKind == DOWNLOADED_ALBUM) data.ratingSubject() else null }
    val stars = albumStars(rated, info.artUrl)
    val menuButton: @Composable (Color, Backdrop?) -> Unit = { tint, backdrop ->
                    Box {
                        if (glass) GlassIconButton(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), onClick = { headerMenu = true }, backdrop = backdrop)
                        else Icon(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), tint = tint, modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable { headerMenu = true }.padding(12.dp))
                        CollectionMenu(CollectionItem(itemKind, collectionKey?.substringAfter(':').orEmpty(), info.title, info.subtitle, info.artUrl),
                            expanded = headerMenu, page = CollectionPage(data, tracks, playback, onBack), onOpen = onOpenDetail) { headerMenu = false }
                    }
    }
    val tablet = com.aurora.music.ui.layout.LocalWindowLayout.current.useNavigationRail
    val look = !isClassicLook()
    val artistId = remember(tracks, itemKind) { if (itemKind == "album") tracks.mapTo(HashSet()) { it.artistId }.singleOrNull().orEmpty() else "" }
    // an album's rows count the tracks, its artwork is right above them
    val numbered = itemKind == "album" && com.aurora.music.ui.theme.songLook() != com.aurora.music.data.PageLayout.CLASSIC && tracks.none { it.spokenPart != null }

    val side = pageSide(if (lights) 20.dp else 16.dp)
    val songSide = com.aurora.music.ui.components.songEdge(side)
    MaterialTheme(colorScheme = albumScheme) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val compactHeader = tablet && maxWidth >= 480.dp
    val headerArt = if (maxWidth >= 800.dp) 220.dp else 176.dp
    val gutter = if (tablet) 24.dp else 20.dp
    com.aurora.music.ui.playlist.SongPicking(shown, collectionKey.orEmpty(), onRemoveSongs, all = tracks,
        fetchAll = onAllTracks.takeIf { (state.canLoadMore || state.loadingMore) && !info.isArtist && shown === tracks }) {
    LazyColumn(
        Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
    ) {
        if (look) item {
            val wide = compactHeader || this@BoxWithConstraints.maxWidth >= 700.dp
            val kind = info.typeLabel.localizedMediaType()
            val detail = CoverDetail(info.title, info.subtitle, info.description, listOf(kind, collectionMeta).filter { it.isNotBlank() }.joinToString(" · "),
                info.isArtist, if (artistId.isBlank()) null else ({ onOpenDetail("artist", artistId) }), stars)
            val menu: @Composable () -> Unit = { menuButton(MaterialTheme.colorScheme.onSurface, ambient) }
            val title: @Composable (@Composable (Modifier) -> Unit) -> Unit = { com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist, it) }
            val followed: (@Composable () -> Unit)? = follow?.let { { com.aurora.music.ui.components.FollowButton(it, onToggleFollow) } }
            val shared: @Composable () -> Unit = {
                tools()
                digButton()
                if (!info.isArtist && (tracks.size > 5 || searchOpen)) com.aurora.music.ui.components.CoverIcon(if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                    appString(if (searchOpen) R.string.text_close_search_0906f9 else R.string.text_search_tracks_8bc43d), MaterialTheme.colorScheme.onSurfaceVariant, toggleSearch)
            }
            if (isCoverLook()) DetailCoverHeader(detail, wide = wide, topInset = topInset, onBack = onBack, artwork = headerArtwork, menu = menu, title = title, seed = seed) { centered ->
                DetailCoverActions(playback, tracks.isNotEmpty(), centered, onMix, followed, shared)
            } else DetailLookHeader(DetailHead(detail, kind, collectionMeta.split(" · ").filter { it.isNotBlank() }, stack = isSongMix,
                tint = if (likedSongs) com.aurora.music.ui.theme.leadTint() else com.aurora.music.ui.screens.home.spotlightTint(effectiveArt, info.accent),
                enabled = tracks.isNotEmpty(), playback = playback, onBack = onBack, onMix = onMix, artwork = headerArtwork, menu = menu, title = title, follow = followed, tools = shared, seed = seed), wide, topInset)
        }
        if (lights && !look) item {
            val top: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().padding(top = topInset, start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack).padding(12.dp))
                    Spacer(Modifier.weight(1f))
                    menuButton(MaterialTheme.colorScheme.onSurface, null)
                }
            }
            val words: @Composable () -> Unit = {
                Eyebrow(info.typeLabel.localizedMediaType(), MaterialTheme.colorScheme.secondary)
                com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                    Text(info.title, style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = it.padding(vertical = 2.dp))
                }
                if (info.subtitle.isNotBlank()) Text(info.subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (collectionMeta.isNotBlank()) Text(collectionMeta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (info.description.isNotBlank()) Text(info.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
            val art = if (compactHeader) headerArt else 148.dp
            val picture: @Composable (Modifier) -> Unit = { place ->
                headerArtwork(place.size(art).shadow(14.dp, if (info.isArtist) CircleShape else RoundedCornerShape(com.aurora.music.ui.theme.cornerDp(com.aurora.music.ui.theme.LocalUiPrefs.current.cornerStyle, 8.dp)),
                    ambientColor = Color.Black.copy(alpha = .4f), spotColor = Color.Black.copy(alpha = .4f)), if (info.isArtist) art / 2 else 20.dp)
            }
            // the cover stands on the snow, with the folds over it
            if (compactHeader) LitTop(seed = seed) {
                Column(Modifier.padding(bottom = 16.dp)) {
                    top()
                    Spacer(Modifier.height(OpenSky + 8.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = gutter), verticalAlignment = Alignment.Bottom) {
                        picture(Modifier)
                        Spacer(Modifier.width(24.dp))
                        Column(Modifier.weight(1f)) {
                            words()
                            stars?.invoke(false)
                            Spacer(Modifier.height(if (stars == null) 16.dp else 4.dp))
                            actionsRow(Modifier.fillMaxWidth(), true)
                        }
                    }
                }
            } else Column {
                Box {
                    LitTop(least = maxOf(276.dp, topInset + 48.dp + OpenSky + art - 28.dp), seed = seed) { top() }
                    picture(Modifier.align(Alignment.BottomStart).padding(start = gutter).offset(y = 28.dp))
                }
                Column(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 44.dp)) { words() }
            }
        }
        if (compactHeader && !look && !lights) item {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(accent.copy(alpha = .22f), MaterialTheme.colorScheme.background)))
                    .padding(top = topInset + 4.dp, bottom = 8.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(12.dp))
                    Spacer(Modifier.weight(1f))
                    menuButton(MaterialTheme.colorScheme.onSurface, ambient)
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                    val art = headerArt
                    headerArtwork(Modifier.size(art), if (info.isArtist) art / 2 else 20.dp)
                    Spacer(Modifier.width(24.dp))
                    Column(Modifier.weight(1f)) {
                        Eyebrow(info.typeLabel.localizedMediaType(), accent)
                        Spacer(Modifier.height(6.dp))
                        com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                            Text(info.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black,
                                color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = it)
                        }
                        if (info.description.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(info.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(info.subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if (collectionMeta.isNotBlank()) Text(collectionMeta, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        stars?.invoke(false)
                        Spacer(Modifier.height(if (stars == null) 16.dp else 4.dp))
                        actionsRow(Modifier.fillMaxWidth(), true)
                    }
                }
            }
        }
        if (!compactHeader && !look && !lights) item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wideHeader = maxWidth >= 700.dp
                val headerForeground = if (wideHeader) MaterialTheme.colorScheme.onSurface else Color.White
                // the art fades into the page, so light pages need dark type under the title
                val lightPage = MaterialTheme.colorScheme.background.luminance() > 0.5f
                val titleForeground = if (lightPage) MaterialTheme.colorScheme.onSurface else headerForeground
                val cover = if (glass && liveGlassSupported && !wideHeader) rememberLayerBackdrop() else null
            Box(Modifier.fillMaxWidth().height(if (wideHeader) 360.dp else 420.dp)) {
                if (wideHeader) {
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        listOf(accent.copy(alpha = .22f), MaterialTheme.colorScheme.background))))
                    headerArtwork(Modifier.align(Alignment.CenterStart).padding(start = 24.dp, top = 48.dp).size(260.dp),
                        if (info.isArtist) 130.dp else 20.dp)
                } else {
                headerArtwork(Modifier.matchParentSize().then(if (cover != null) Modifier.layerBackdrop(cover) else Modifier), 0.dp)
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.Transparent,
                                0.42f to MaterialTheme.colorScheme.background.copy(alpha = 0.10f),
                                0.74f to MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                                1f to MaterialTheme.colorScheme.background,
                            )
                        )
                    )
                )
                Box(
                    Modifier.fillMaxWidth().height(130.dp).background(
                        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))
                    )
                )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = topInset + 6.dp).padding(horizontal = if (glass) 16.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val bent = if (wideHeader) ambient else cover
                    if (glass) GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), onBack, backdrop = bent)
                    else Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36), tint = headerForeground, modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).padding(8.dp))
                    Spacer(Modifier.weight(1f))
                    menuButton(headerForeground, bent)
                }
                Column(Modifier.align(if (wideHeader) Alignment.CenterStart else Alignment.BottomStart)
                    .padding(start = if (wideHeader) 320.dp else 20.dp, end = 20.dp,
                        top = if (wideHeader) 48.dp else 0.dp, bottom = if (stars == null) 14.dp else 0.dp)) {
                    Eyebrow(info.typeLabel.localizedMediaType(), if (lightPage) MaterialTheme.colorScheme.primary else accent)
                    Spacer(Modifier.height(6.dp))
                    com.aurora.music.ui.screens.player.SourcesTitle(anchors, !info.isArtist) {
                        Text(info.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, color = titleForeground,
                            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = it)
                    }
                    if (info.description.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(info.description, style = MaterialTheme.typography.bodyMedium, color = titleForeground.copy(alpha = 0.75f),
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(info.subtitle, style = MaterialTheme.typography.bodyMedium, color = titleForeground.copy(alpha = 0.85f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (collectionMeta.isNotBlank()) Text(collectionMeta, style = MaterialTheme.typography.bodySmall,
                        color = titleForeground.copy(alpha = 0.75f))
                }
            }
            }
        }

        if (!compactHeader && !look) item {
            Column {
            // below the fixed height of the artwork, where large text has room
            if (stars != null) Box(Modifier.padding(start = 20.dp)) { stars(false) }
            actionsRow(Modifier.fillMaxWidth().padding(start = 20.dp, end = if (glass) 20.dp else 8.dp, top = if (stars == null) 8.dp else 4.dp, bottom = 8.dp), false)
            }
        }

        if (info.isArtist && artistInfo != null &&
            (artistInfo.bio.isNotBlank() || artistInfo.tags.isNotEmpty() ||
                artistInfo.country.isNotBlank() || artistInfo.yearsActive.isNotBlank())
        ) {
            item { ArtistAbout(artistInfo, accent) }
        }

        if (info.isArtist && data.albums.isNotEmpty()) {
            // eps and singles get their own shelf so they stop masquerading as albums
            val (short, full) = albumShelves
            if (full.isNotEmpty()) {
                item {
                    SectionHeader(appString(R.string.text_albums_4c45e7), Modifier.padding(horizontal = pageSide(20.dp), vertical = 8.dp))
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = side - 8.dp)) {
                        items(full.size) { i ->
                            com.aurora.music.ui.components.AlbumCard(full[i], onClick = { onOpenDetail("album", full[i].id) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (short.isNotEmpty()) {
                item {
                    SectionHeader(appString(R.string.text_eps_singles_f6feb2), Modifier.padding(horizontal = pageSide(20.dp), vertical = 8.dp))
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = side - 8.dp)) {
                        items(short.size) { i ->
                            com.aurora.music.ui.components.AlbumCard(short[i], onClick = { onOpenDetail("album", short[i].id) })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        // the other layouts search from their header, and its songs need no heading
        if (!look || info.isArtist) item {
            Row(
                Modifier.fillMaxWidth().padding(start = pageSide(20.dp), end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(
                    if (info.isArtist) appString(R.string.text_popular_9bc2c5) else appString(R.string.text_tracks_3dd1a4),
                    Modifier.weight(1f),
                )
                if (tracks.size > 5 || searchOpen) {
                    Icon(
                        if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                        if (searchOpen) appString(R.string.text_close_search_0906f9) else appString(R.string.text_search_tracks_8bc43d),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp).paperClip(CircleShape)
                            .clickable(onClick = toggleSearch).padding(8.dp),
                    )
                }
            }
        }

        if (tracks.size > 5 || searchOpen) {
            item {
                androidx.compose.runtime.LaunchedEffect(justOpened) {
                    if (justOpened) runCatching { searchFocus.requestFocus() }
                    justOpened = false
                }
                androidx.compose.animation.AnimatedVisibility(visible = searchOpen) {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = side, vertical = 4.dp)
                            .then(if (glass && !look) Modifier.glassCard(RoundedCornerShape(14.dp)) else Modifier).focusRequester(searchFocus),
                        placeholder = { Text(appString(R.string.search_collection)) },
                        leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
                        trailingIcon = { if (query.isNotEmpty()) Icon(Icons.Filled.Close, appString(R.string.text_clear_719ea3), modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable { query = "" }.padding(8.dp)) },
                        singleLine = true,
                        shape = com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(14.dp)),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = if (glass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = if (glass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
        }

        // playlists mix genres so offer chips for the ones actually present
        if (genres.size > 1) {
            item {
                androidx.compose.foundation.lazy.LazyRow(
                    contentPadding = PaddingValues(horizontal = if (isCoverLook()) 16.dp else side, vertical = 4.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(if (isCoverLook()) 0.dp else 8.dp),
                ) {
                    items(genres.size + 1) { i ->
                        val label = if (i == 0) appString(R.string.text_all_6a7208) else genres[i - 1]
                        val selected = if (i == 0) genreFilter == null else genreFilter.equals(label, true)
                        if (look) {
                            val pick = { genreChoice = if (i == 0) null else label }
                            if (isCoverLook()) com.aurora.music.ui.components.CoverTab(label, selected, pick)
                            else com.aurora.music.ui.theme.FilterChip(selected, pick, { Text(label) })
                            return@items
                        }
                        val chipInk by animateColorAsState(if (selected) accent else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "genreInk")
                        val chipFill by animateColorAsState(if (selected) accent.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "genreFill")
                        val chipLine by animateColorAsState(accent.copy(alpha = if (selected) 0.6f else 0f), Motion.state(), label = "genreLine")
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Black else FontWeight.Medium,
                            color = chipInk,
                            modifier = Modifier
                                .then(if (glass) Modifier.glassCard(CircleShape, if (selected) accent else Color.Unspecified)
                                    else Modifier.paperClip(RoundedCornerShape(50)).background(chipFill)
                                        .border(1.dp, chipLine, com.aurora.music.ui.theme.paperSquare(RoundedCornerShape(50))))
                                .selectable(selected, role = Role.Tab) { genreChoice = if (i == 0) null else label }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }

        items(shown.size, key = { it }, contentType = { "song" }) { i ->
            val s = shown[i]
            SongRow(
                song = s,
                isPlaying = s.id == currentSongId && isPlaying,
                isLiked = likedIds.contains(s.id),
                onClick = { playback.clickSong(shown, i) },
                onToggleLike = { onToggleLike(s.id) },
                modifier = Modifier.padding(horizontal = songSide).then(if (i == highlighted && s.id == focus?.id)
                    Modifier.background(accentInk.copy(alpha = 0.20f)) else Modifier),
                onAddToQueue = { onAddToQueue(s) },
                onPlayNext = { onPlayNext(s) },
                onGoToAlbum = if (!info.isArtist && s.albumId.isNotBlank()) ({ onOpenDetail("album", s.albumId) }) else null,
                onGoToArtist = if (s.artistId.isNotBlank()) ({ onOpenDetail("artist", s.artistId) }) else null,
                isDownloaded = canDownload && downloadedIds.contains(s.id),
                onDownload = if (canDownload) ({ onDownload(s) }) else null,
                onRemoveDownload = if (canDownload) ({ onRemoveDownload(s.id) }) else null,
                onEditTags = onEditTags?.let { cb -> { cb(s) } },
                serverTagEditing = serverTagEditing,
                showAlbum = itemKind != "album",
                showArt = !numbered,
                lead = if (numbered) ({ com.aurora.music.ui.components.TrackNumber(if (s.trackNumber > 0) s.trackNumber else i + 1, s.id == currentSongId && isPlaying) }) else null,
                pageArtist = info.subtitle.takeIf { itemKind == "album" },
                hidden = com.aurora.music.data.stripMergeNamespace(s.id) in hiddenIds,
                onToggleHidden = onToggleHidden?.let { cb -> { cb(s) } },
            )
        }

        if (shown.isEmpty() && !state.loadingMore && !state.canLoadMore) {
            item {
                if (tracks.isEmpty()) EmptyState(Icons.Filled.MusicNote, appString(R.string.text_no_songs_e6bbe2))
                else EmptyState(Icons.Filled.Search, appString(R.string.text_no_results_b993b0))
            }
        }

        if (state.loadingMore) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                    com.aurora.music.ui.components.LottieLoader(modifier = Modifier.size(40.dp))
                }
            }
        }
        if (suggestions != null && genreFilter == null && (query.isBlank() || !searchOpen) && !state.loadingMore && !state.canLoadMore) playlistSuggestions(suggestions, sideMargin = songSide)
    }
    if (lights) com.aurora.music.ui.screens.home.LitTopScrim(listState, Modifier)
    }
    }
    }
}

// tracks, total length and saves; the length is estimated from the loaded tracks until all of them are in
private fun collectionMeta(tracks: List<Song>, total: Int, followers: Long): String {
    val count = maxOf(total, tracks.size)
    val parts = ArrayList<String>()
    if (count > 0) parts += com.aurora.music.localization.appPlural(R.plurals.track_count, count)
    val loaded = tracks.sumOf { it.durationSec.toLong() }
    if (loaded > 0) {
        val exact = tracks.size >= count
        val length = longDuration(if (exact) loaded else loaded * count / tracks.size)
        parts += if (exact) length else appString(R.string.detail_duration_about, length)
    }
    if (followers > 0) {
        val resources = com.aurora.music.localization.AppStrings.context.resources
        val number = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(followers)
        parts += resources.getQuantityString(R.plurals.save_count, followers.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), number)
    }
    return parts.joinToString(" · ")
}

private fun longDuration(seconds: Long): String {
    val minutes = maxOf(1L, (seconds + 30) / 60)
    return if (minutes >= 60) appString(R.string.detail_duration_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
    else appString(R.string.detail_duration_minutes, minutes.toInt())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistAbout(info: com.aurora.music.data.remote.ArtistInfo, accent: Color) {
    var expanded by remember { mutableStateOf(false) }
    val look = !isClassicLook()
    Column(Modifier.fillMaxWidth().padding(horizontal = pageSide(20.dp), vertical = 8.dp)) {
        if (!look) SectionHeader(appString(R.string.text_about_6b21fb))
        if (!look) Spacer(Modifier.height(10.dp))
        val meta = listOf(info.country, info.yearsActive).filter { it.isNotBlank() }.joinToString("  •  ")
        if (meta.isNotBlank()) {
            Text(meta, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = if (look) MaterialTheme.colorScheme.onSurface else accent)
            Spacer(Modifier.height(if (look) 4.dp else 8.dp))
        }
        if (info.bio.isNotBlank()) {
            Text(
                info.bio,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else if (look) 3 else 5,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.animateContentSize(Motion.state(MotionTokens.STANDARD)).clickable { expanded = !expanded },
            )
            Text(
                if (expanded) appString(R.string.text_show_less_4c852b) else appString(R.string.text_show_more_25911d),
                style = MaterialTheme.typography.labelLarge,
                color = accent,
                modifier = Modifier.paperClip(RoundedCornerShape(50)).clickable { expanded = !expanded }.padding(vertical = 4.dp),
            )
        }
        if (info.tags.isNotEmpty() && look) Text(info.tags.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (info.tags.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                info.tags.forEach { tag ->
                    Text(
                        tag,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.paperClip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
