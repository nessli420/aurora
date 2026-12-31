package com.aurora.music.ui.screens.home

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import com.aurora.music.ui.components.rememberLightsSky
import com.aurora.music.ui.components.LightsHead
import com.aurora.music.R
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeSection
import com.aurora.music.data.TabletSetting
import com.aurora.music.data.starredQueue
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.localization.mixRowsOf
import com.aurora.music.localization.asPlaylist
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.components.AdaptiveShelf
import com.aurora.music.ui.components.AlbumCard
import com.aurora.music.ui.components.ArtistCircle
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.CoverLine
import com.aurora.music.ui.components.CoverLines
import com.aurora.music.ui.components.CoverTab
import com.aurora.music.ui.components.CoverTabs
import com.aurora.music.ui.components.FeedSection
import com.aurora.music.ui.components.LocalHiddenSongs
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.PageSection
import com.aurora.music.ui.components.PlaylistCard
import com.aurora.music.ui.components.collectionMenu
import com.aurora.music.ui.components.coverHover
import com.aurora.music.ui.components.coverLines
import com.aurora.music.ui.components.coverWash
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.layout.pagePadding
import com.aurora.music.ui.screens.stats.RecapInboxButton
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.MotionTokens
import com.aurora.music.util.accentFor
import com.aurora.music.viewmodel.HomeUiState
import kotlinx.coroutines.launch

private const val COLUMN_ROWS = 3

@Composable
internal fun HomeCover(
    contentPadding: PaddingValues,
    state: HomeUiState,
    onOpenDetail: (String, String) -> Unit,
    onPlayAlbum: (String) -> Unit,
    onPlayAll: (List<Song>, Int) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSelectFeed: (String) -> Unit,
    onOpenNotifications: () -> Unit,
    onAddSource: () -> Unit,
    mixes: List<GeneratedMix>,
    onPlayCollection: (kind: String, id: String, shuffle: Boolean) -> Unit,
    onOpenSearch: (() -> Unit)? = null,
) {
    val hiddenSongs = LocalHiddenSongs.current
    val data = remember(state.data, hiddenSongs) { state.data.copy(starred = hiddenSongs.visible(state.data.starred)) }
    val ui = LocalUiPrefs.current
    val hidden = ui.hiddenHomeSections
    val gutter = LocalPageGutter.current
    val heroes = remember(data.newReleases, data.sections, hidden) { if (HomeSection.HERO in hidden) emptyList() else heroesOf(data) }
    val heroAlbums = if (HomeSection.HERO in hidden) 0 else HeroCount
    val mixRows = remember(mixes, state.selectedFeed) {
        mixRowsOf(if (state.selectedFeed == "library") mixes else emptyList()).map { (title, row) -> title to row.map { it.asPlaylist() } }.filter { it.second.isNotEmpty() }
    }
    val pager = rememberPagerState(pageCount = { heroes.size })
    val lead = heroes.getOrNull(pager.currentPage)
    val wash by animateColorAsState(if (lead == null) Color.Transparent else spotlightTint(lead.art, lead.accent), Motion.state(MotionTokens.SLOW), label = "homeWash")
    val clock = rememberEntrance()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - gutter * 2
        val list = rememberLazyListState()
        val sky = rememberLightsSky(list, null, ui.lights.onHome)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(bottom = pagePadding(contentPadding).calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(PageMetrics.SectionGap),
        ) {
            val inset = Modifier.padding(horizontal = gutter)
            item(key = "top") {
                Column(Modifier.fillMaxWidth().then(if (sky == null) Modifier.coverWash(wash) else Modifier).padding(horizontal = gutter)) {
                    LightsHead(sky) { PageHeader(greeting()) { RecapInboxButton(onOpenNotifications) } }
                    if (onOpenSearch != null) HomeSearchBar(onOpenSearch, Modifier.padding(top = 8.dp))
                    if (state.feeds.size > 1) CoverTabs(Modifier.padding(top = 12.dp)) {
                        state.feeds.forEach { feed -> CoverTab(feed.label, feed.id == state.selectedFeed, state.holdFor(feed.id, onSelectFeed)) { onSelectFeed(feed.id) } }
                    }
                    if (heroes.isNotEmpty()) Lead(heroes, pager, width, ui.tabletHeroScale / TabletSetting.HERO.default, Modifier.padding(top = 24.dp).rise(clock, 0),
                        onOpen = { onOpenDetail(it.kind, it.id) },
                        onPlay = { hero, shuffle -> if (hero.kind == "album" && !shuffle) onPlayAlbum(hero.id) else onPlayCollection(hero.kind, hero.id, shuffle) })
                }
            }

            mixRows.forEachIndexed { at, (title, row) ->
                item(key = "mixes:$title") {
                    PageSection(appString(title), inset.rise(clock, 1)) {
                        AdaptiveShelf(row, bleed = gutter, minItemWidth = if (at == 0) LargeCard else PageMetrics.ShelfMinItemWidth) { mix, card ->
                            PlaylistCard(mix, onClick = { onOpenDetail(MIX_KIND, mix.id) }, width = card, menuFor = mix.asCollection(MIX_KIND))
                        }
                    }
                }
            }

            if (state.loading && data == HomeData()) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) { LottieLoader(modifier = Modifier.size(80.dp)) }
                }
                return@LazyColumn
            }
            if (state.nothingToShow(data)) {
                item(key = "empty") { HomeEmptyState(onAddSource) }
                return@LazyColumn
            }

            coverShelf("recent", R.string.text_jump_back_in_1d9181, data.recentlyPlayed.takeIf { HomeSection.RECENT !in hidden }, gutter, inset, onOpenDetail)

            if (data.mostPlayed.isNotEmpty() && HomeSection.MOST !in hidden) item(key = "most") {
                PageSection(appString(R.string.text_most_played_14202e), inset) {
                    CoverLines(coverLines(width, COLUMN_ROWS, data.mostPlayed.size)) { i, last ->
                        val album = data.mostPlayed[i]
                        CoverLine(album.title, album.artist, last = last, art = album.artworkUrl, accent = accentFor(album.id), menuFor = album.asCollection()) { onOpenDetail("album", album.id) }
                    }
                }
            }
            if (data.starred.isNotEmpty() && HomeSection.FAVOURITE !in hidden) item(key = "favourites") {
                PageSection(appString(R.string.text_from_your_favourites_d39722), inset, action = appString(R.string.text_see_all_2941c5), onAction = { onOpenDetail("liked", "liked") }) {
                    CoverLines(coverLines(width, COLUMN_ROWS, data.starred.size)) { i, last ->
                        val song = data.starred[i]
                        CoverLine(song.title, song.artist, last = last, art = song.artworkUrl, accent = song.accent, trailing = { hovered ->
                            if (hovered) Icon(Icons.Rounded.PlayArrow, appString(R.string.text_play_5d12bd), Modifier.size(24.dp))
                        }) { starredQueue(state.allStarred, data.starred, song).let { (songs, at) -> onPlayAll(songs, at) } }
                    }
                }
            }

            data.sections.forEach { section -> item(key = "feed:${section.id}") { Box(inset) { FeedSection(section, gutter, onOpenDetail, onPlayAll) } } }
            if (data.continuation != null || state.error != null) item(key = "feed-more") { Box(inset) { HomeFeedMore(state, onLoadMore, onRetry) } }

            if (data.playlists.isNotEmpty() && HomeSection.PLAYLISTS !in hidden) item(key = "playlists") {
                PageSection(appString(R.string.text_your_playlists_df03eb), inset) {
                    AdaptiveShelf(data.playlists, bleed = gutter) { playlist, card ->
                        PlaylistCard(playlist, onClick = { onOpenDetail("playlist", playlist.id) }, width = card, menuFor = playlist.asCollection())
                    }
                }
            }
            coverShelf("recommended", R.string.text_recommended_albums_36271e, data.random.takeIf { HomeSection.RECOMMENDED !in hidden }, gutter, inset, onOpenDetail)
            coverShelf("new", R.string.text_new_releases_3cdd02, data.newReleases.drop(heroAlbums).takeIf { HomeSection.NEW !in hidden }, gutter, inset, onOpenDetail)
            if (data.artists.isNotEmpty() && HomeSection.ARTISTS !in hidden) item(key = "artists") {
                PageSection(appString(R.string.text_artists_1528d8), inset) {
                    AdaptiveShelf(data.artists, bleed = gutter) { artist, card -> ArtistCircle(artist, onClick = { onOpenDetail("artist", artist.id) }, width = card) }
                }
            }
        }
    }
}

private val LargeCard = 208.dp

private fun LazyListScope.coverShelf(key: String, title: Int, albums: List<Album>?, gutter: Dp, inset: Modifier, onOpenDetail: (String, String) -> Unit) {
    if (albums.isNullOrEmpty()) return
    item(key = key) {
        PageSection(appString(title), inset) {
            AdaptiveShelf(albums, bleed = gutter) { album, card -> AlbumCard(album, onClick = { onOpenDetail("album", album.id) }, width = card, menuFor = album.asCollection()) }
        }
    }
}

// one record at a time, its cover large and everything about it beside it
@Composable
private fun Lead(heroes: List<Hero>, pager: PagerState, width: Dp, scale: Float, modifier: Modifier, onOpen: (Hero) -> Unit, onPlay: (Hero, Boolean) -> Unit) {
    val type = MaterialTheme.typography
    val quiet = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    val cover = minOf(280.dp * scale, width * 0.36f)
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.fillMaxWidth().hoverable(interaction)) {
        HorizontalPager(pager, contentPadding = PaddingValues(bottom = 20.dp), pageSpacing = 32.dp) { at ->
            val hero = heroes[at]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box((if (isPaperTheme()) Modifier else Modifier.shadow(12.dp, shape)).size(cover).paperClip(shape).collectionMenu(hero.asCollection()).pressClickable(role = Role.Button) { onOpen(hero) }
                    .semantics { contentDescription = hero.title }
                    .pointerHoverIcon(PointerIcon.Hand).coverHover(hero.art)) { Artwork(hero.art, hero.accent, Modifier.matchParentSize(), corner = 0.dp) }
                Column(Modifier.weight(1f).padding(start = 40.dp)) {
                    Text(hero.label, style = type.titleSmall, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(hero.title, style = if (width > 900.dp) type.displayLarge else type.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    val line = listOf(hero.subtitle, hero.meta).filter { it.isNotBlank() }.joinToString(" · ")
                    if (line.isNotBlank()) Text(line, style = type.titleMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    Row(Modifier.padding(top = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        PlayPill { onPlay(hero, false) }
                        ShuffleKey { onPlay(hero, true) }
                    }
                }
            }
        }
        if (heroes.size > 1) Row(Modifier.align(Alignment.BottomCenter), Arrangement.spacedBy(6.dp)) {
            repeat(heroes.size) { i ->
                val dot by animateColorAsState(MaterialTheme.colorScheme.onSurface.copy(alpha = if (i == pager.currentPage) 1f else 0.25f), Motion.state(), label = "leadDot")
                Box(Modifier.size(6.dp).paperClip(CircleShape).background(dot))
            }
        }
        AnimatedVisibility(hovered && pager.canScrollBackward, Modifier.align(Alignment.CenterStart).padding(start = 12.dp), enter = fadeIn(), exit = fadeOut()) {
            HeroArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, appString(R.string.text_previous_50f942)) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }
        }
        AnimatedVisibility(hovered && pager.canScrollForward, Modifier.align(Alignment.CenterEnd), enter = fadeIn(), exit = fadeOut()) {
            HeroArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, appString(R.string.text_next_bc9819)) { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }
        }
    }
}

@Composable
private fun PlayPill(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface
    Row(
        Modifier.height(44.dp).paperFrame(CircleShape, { background(colors.inverseSurface) }, fill = PaperTokens.rose)
            .pressClickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(start = 16.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PlayArrow, null, tint = ink, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(6.dp))
        Text(appString(R.string.text_play_5d12bd), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1)
    }
}

@Composable
private fun ShuffleKey(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).paperFrame(CircleShape, { background(colors.onSurface.copy(alpha = 0.1f)) }).pressClickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.Shuffle, appString(R.string.text_shuffle_5b772b), tint = colors.onSurface, modifier = Modifier.size(20.dp)) }
}
