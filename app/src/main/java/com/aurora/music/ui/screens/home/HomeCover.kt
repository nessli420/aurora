package com.aurora.music.ui.screens.home

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.components.HomeTop
import com.aurora.music.ui.components.OpenSky
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.HomeSection
import com.aurora.music.data.starredQueue
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.localization.asPlaylist
import com.aurora.music.localization.mixRowsOf
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.CoverAlbum
import com.aurora.music.ui.components.CoverArtist
import com.aurora.music.ui.components.CoverCard
import com.aurora.music.ui.components.CoverCardWidth
import com.aurora.music.ui.components.CoverChoice
import com.aurora.music.ui.components.CoverGap
import com.aurora.music.ui.components.CoverGutter
import com.aurora.music.ui.components.CoverHeading
import com.aurora.music.ui.components.CoverPlaylist
import com.aurora.music.ui.components.CoverRow
import com.aurora.music.ui.components.CoverShelf
import com.aurora.music.ui.components.CoverTitle
import com.aurora.music.ui.components.LocalHiddenSongs
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.components.StatusBarScrim
import com.aurora.music.ui.components.collectionClickable
import com.aurora.music.ui.components.coverLine
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.screens.stats.RecapInboxButton
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.PaperTokens
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperFrame
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.accentFor
import com.aurora.music.viewmodel.HomeUiState

private const val COLUMN_ROWS = 3

@Composable
internal fun HomeCover(
    contentPadding: PaddingValues,
    state: HomeUiState,
    username: String,
    avatarUrl: String,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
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
) {
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val hiddenSongs = LocalHiddenSongs.current
    val data = remember(state.data, hiddenSongs) { state.data.copy(starred = hiddenSongs.visible(state.data.starred)) }
    val sections = remember(data.sections, hiddenSongs) { data.sections.map { hiddenSongs.visible(it) }.filter { it.items.isNotEmpty() } }
    val ui = LocalUiPrefs.current
    val hidden = ui.hiddenHomeSections
    val tablet = LocalWindowLayout.current.useNavigationRail
    val heroes = remember(data.newReleases, data.sections, hidden) { if (HomeSection.HERO in hidden) emptyList() else heroesOf(data) }
    val mixRows = remember(mixes, state.selectedFeed) { if (state.selectedFeed == "library") mixRowsOf(mixes) else emptyList() }
    val featured = data.starred.firstOrNull().takeIf { HomeSection.FAVOURITE !in hidden }
    val clock = rememberEntrance()
    val list = rememberLazyListState()
    val bare = tablet || heroes.isEmpty()
    // without artwork behind the clock the page opens on the sky
    val lit = bare && isLightsTheme()
    Box {
        LazyColumn(
            Modifier.fillMaxWidth(), state = list,
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(32.dp),
        ) {
            item(key = "top", contentType = "top") {
                val open = { hero: Hero -> onOpenDetail(hero.kind, hero.id) }
                val play = { hero: Hero, shuffle: Boolean -> if (hero.kind == "album" && !shuffle) onPlayAlbum(hero.id) else onPlayCollection(hero.kind, hero.id, shuffle) }
                val bar: @Composable () -> Unit = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = CoverGutter), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        HomeAvatar(username, avatarUrl, onOpenDrawer)
                        Box(Modifier.weight(1f)) {
                            if (state.feeds.size > 1) CoverChoice(state.feeds.map { it.id to it.label }, state.selectedFeed, filled = true,
                                onHold = state.holdFor("library", onSelectFeed), onSelect = onSelectFeed)
                        }
                        RecapInboxButton(onOpenNotifications)
                        IconPill(Icons.Outlined.Settings, appString(R.string.text_settings_c7f73b), onClick = onOpenSettings)
                    }
                }
                if (lit) Column {
                    HomeTop {
                        Column(Modifier.padding(top = topInset + 8.dp, bottom = 40.dp)) {
                            bar()
                            CoverTitle(greeting(), Modifier.padding(start = CoverGutter, end = CoverGutter, top = OpenSky))
                        }
                    }
                    if (tablet && heroes.isNotEmpty()) WideLead(heroes, 236.dp * ui.tabletHeroScale, clock, open, play)
                }
                else Box {
                    if (!bare) Lead(heroes, topInset, clock, open, play)
                    Column(Modifier.padding(top = topInset + 8.dp)) {
                        bar()
                        if (bare) CoverTitle(greeting(), Modifier.padding(start = CoverGutter, end = CoverGutter, top = 16.dp))
                        if (tablet && heroes.isNotEmpty()) WideLead(heroes, 236.dp * ui.tabletHeroScale, clock, open, play)
                    }
                }
            }

            mixRows.filter { it.second.isNotEmpty() }.forEachIndexed { at, (title, row) ->
                item(key = "mixes:$title") {
                    val tiles = remember(row) { row.map { it.asPlaylist() } }
                    CoverShelf(appString(title), if (at == 0) Modifier.rise(clock, 1) else Modifier) {
                        // mix names run long in some languages
                        items(tiles.size, key = { tiles[it].id }) { i ->
                            CoverPlaylist(tiles[i], Modifier.width(if (at == 0) 216.dp else CoverCardWidth), 2, MIX_KIND) { onOpenDetail(MIX_KIND, tiles[i].id) }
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

            if (data.recentlyPlayed.isNotEmpty() && HomeSection.RECENT !in hidden) item(key = "recent") {
                CoverShelf(appString(R.string.text_jump_back_in_1d9181), if (mixRows.isEmpty()) Modifier.rise(clock, 1) else Modifier) {
                    items(data.recentlyPlayed.size) { i -> CoverAlbum(data.recentlyPlayed[i]) { onOpenDetail("album", data.recentlyPlayed[i].id) } }
                }
            }
            if (data.mostPlayed.isNotEmpty() && HomeSection.MOST !in hidden) item(key = "most") {
                val top = remember(data.mostPlayed) { data.mostPlayed.take(9) }
                CoverColumns(appString(R.string.text_most_played_14202e), top.size) { i, last, modifier ->
                    val album = top[i]
                    CoverRow(album.title, album.coverLine(), album.artworkUrl, accentFor(album.id), modifier, last, album.asCollection()) { onOpenDetail("album", album.id) }
                }
            }
            if (featured != null) item(key = "favourite") {
                Column {
                    CoverHeading(appString(R.string.text_from_your_favourites_d39722))
                    Spacer(Modifier.height(4.dp))
                    CoverRow(featured.title, featured.artist, featured.artworkUrl, featured.accent, Modifier.fillMaxWidth().padding(horizontal = CoverGutter), last = true,
                        trailing = { Icon(Icons.Rounded.PlayArrow, appString(R.string.text_play_5d12bd), Modifier.padding(start = 12.dp).size(28.dp)) }) {
                        starredQueue(state.allStarred, data.starred, featured).let { (songs, at) -> onPlayAll(songs, at) }
                    }
                }
            }

            sections.forEach { section -> item(key = "feed:${section.id}") { CoverFeed(section, onOpenDetail, onPlayAll) } }
            if (data.continuation != null || state.error != null) item(key = "feed-more") { HomeFeedMore(state, onLoadMore, onRetry, CoverGutter) }

            if (data.playlists.isNotEmpty() && HomeSection.PLAYLISTS !in hidden) item(key = "playlists") {
                CoverShelf(appString(R.string.text_your_playlists_df03eb)) {
                    items(data.playlists.size) { i -> CoverPlaylist(data.playlists[i]) { onOpenDetail("playlist", data.playlists[i].id) } }
                }
            }
            listOf(
                Triple(HomeSection.RECOMMENDED, R.string.text_recommended_albums_36271e, data.random),
                Triple(HomeSection.NEW, R.string.text_new_releases_3cdd02, data.newReleases),
            ).forEach { (section, title, albums) ->
                if (albums.isNotEmpty() && section !in hidden) item(key = section) {
                    CoverShelf(appString(title)) { items(albums.size) { i -> CoverAlbum(albums[i]) { onOpenDetail("album", albums[i].id) } } }
                }
            }
            if (data.artists.isNotEmpty() && HomeSection.ARTISTS !in hidden) item(key = "artists") {
                CoverShelf(appString(R.string.text_artists_1528d8)) {
                    items(data.artists.size) { i -> CoverArtist(data.artists[i]) { onOpenDetail("artist", data.artists[i].id) } }
                }
            }
        }
        // the artwork carries the status bar itself until it has scrolled away
        val far = with(androidx.compose.ui.platform.LocalDensity.current) { 180.dp.roundToPx() }
        val past by remember(list, lit, far) { derivedStateOf { list.firstVisibleItemIndex > 0 || lit && list.firstVisibleItemScrollOffset > far } }
        AnimatedVisibility(bare && !lit || past, Modifier.align(Alignment.TopCenter), enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) { StatusBarScrim() }
    }
}

// artwork from edge to edge behind the status bar, melting into the page above its title like the cover player
@Composable
private fun Lead(heroes: List<Hero>, topInset: Dp, clock: Animatable<Float, AnimationVector1D>, onOpen: (Hero) -> Unit, onPlay: (Hero, Boolean) -> Unit) {
    val pager = rememberPagerState(pageCount = { heroes.size })
    val page = MaterialTheme.colorScheme.background
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val art = maxWidth + topInset * 0.5f
        Column {
            HorizontalPager(pager, verticalAlignment = Alignment.Top) { at ->
                val hero = heroes[at]
                Box(Modifier.fillMaxWidth().collectionClickable(hero.asCollection(), indication = null) { onOpen(hero) }) {
                    Artwork(hero.art, hero.accent, Modifier.fillMaxWidth().height(art).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; alpha = entrance(clock.value, 0) }
                        .drawWithContent {
                            drawContent()
                            drawRect(Brush.verticalGradient(0.55f to Color.Black, 0.78f to Color.Black.copy(alpha = 0.5f), 0.97f to Color.Transparent), blendMode = BlendMode.DstIn)
                        }, corner = 0.dp)
                    // keeps the clock readable on any cover
                    Spacer(Modifier.fillMaxWidth().height(topInset + 88.dp).drawBehind {
                        drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0.72f), 0.4f to page.copy(alpha = 0.42f), 1f to page.copy(alpha = 0f)))
                    })
                    Column(Modifier.fillMaxWidth().padding(start = CoverGutter, end = CoverGutter, top = art - 40.dp).rise(clock, 0)) { LeadText(hero) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = CoverGutter, end = CoverGutter, top = 16.dp).rise(clock, 1), verticalAlignment = Alignment.CenterVertically) {
                LeadButtons { shuffle -> heroes.getOrNull(pager.currentPage)?.let { onPlay(it, shuffle) } }
                Spacer(Modifier.weight(1f))
                Dots(heroes.size, pager.currentPage)
            }
        }
    }
}

@Composable
private fun WideLead(heroes: List<Hero>, cover: Dp, clock: Animatable<Float, AnimationVector1D>, onOpen: (Hero) -> Unit, onPlay: (Hero, Boolean) -> Unit) {
    val pager = rememberPagerState(pageCount = { heroes.size })
    HorizontalPager(pager, Modifier.padding(top = 20.dp).rise(clock, 0), contentPadding = PaddingValues(horizontal = CoverGutter), pageSpacing = CoverGutter) { at ->
        val hero = heroes[at]
        Row(verticalAlignment = Alignment.Bottom) {
            Artwork(hero.art, hero.accent, Modifier.size(cover).collectionClickable(hero.asCollection()) { onOpen(hero) }, corner = 14.dp)
            Column(Modifier.weight(1f).padding(start = 32.dp)) {
                LeadText(hero)
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LeadButtons { onPlay(hero, it) }
                    Spacer(Modifier.weight(1f))
                    Dots(heroes.size, pager.currentPage)
                }
            }
        }
    }
}

@Composable
private fun LeadText(hero: Hero) {
    val type = MaterialTheme.typography
    val soft = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
    Text(hero.label, style = type.titleSmall, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(hero.title, style = type.displayMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val line = listOf(hero.subtitle, hero.meta).filter { it.isNotBlank() }.joinToString(" · ")
    if (line.isNotBlank()) Text(line, style = type.bodyLarge, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun LeadButtons(onPlay: (shuffle: Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = if (isPaperTheme()) PaperTokens.ink else colors.inverseOnSurface
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.height(48.dp).paperFrame(CircleShape, { background(colors.inverseSurface) }, fill = PaperTokens.rose)
                .pressClickable(role = Role.Button) { onPlay(false) }.padding(start = 16.dp, end = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.PlayArrow, null, tint = ink, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(6.dp))
            Text(appString(R.string.text_play_5d12bd), style = MaterialTheme.typography.titleMedium, color = ink, maxLines = 1)
        }
        Box(
            Modifier.size(48.dp).paperFrame(CircleShape, { background(colors.onSurface.copy(alpha = 0.1f)) }).pressClickable(role = Role.Button) { onPlay(true) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Shuffle, appString(R.string.text_shuffle_5b772b), tint = colors.onSurface, modifier = Modifier.size(22.dp)) }
    }
}

@Composable
private fun Dots(count: Int, current: Int) {
    if (count < 2) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            val tint by animateColorAsState(MaterialTheme.colorScheme.onSurface.copy(alpha = if (i == current) 1f else 0.25f), Motion.state(), label = "leadDot")
            Box(Modifier.size(6.dp).paperClip(CircleShape).background(tint))
        }
    }
}

// three rows to a column, and the next column peeks in from the edge
@Composable
private fun CoverColumns(title: String, count: Int, row: @Composable (index: Int, last: Boolean, modifier: Modifier) -> Unit) {
    Column {
        CoverHeading(title)
        Spacer(Modifier.height(4.dp))
        BoxWithConstraints {
            val width = (maxWidth - CoverGutter * 2 - 24.dp).coerceAtMost(340.dp)
            LazyRow(contentPadding = PaddingValues(horizontal = CoverGutter), horizontalArrangement = Arrangement.spacedBy(CoverGap)) {
                items((count + COLUMN_ROWS - 1) / COLUMN_ROWS) { column ->
                    val from = column * COLUMN_ROWS
                    val until = minOf(from + COLUMN_ROWS, count)
                    Column(Modifier.width(width)) { for (i in from until until) row(i, i == until - 1, Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

@Composable
private fun CoverFeed(section: HomeFeedSection, onOpenDetail: (String, String) -> Unit, onPlayAll: (List<Song>, Int) -> Unit) {
    val tracks = remember(section) { section.items.filterIsInstance<HomeFeedItem.Track>().map { it.song } }
    if (tracks.size == section.items.size && tracks.size > COLUMN_ROWS) return CoverColumns(section.title, tracks.size) { i, last, modifier ->
        CoverRow(tracks[i].title, tracks[i].artist, tracks[i].artworkUrl, tracks[i].accent, modifier, last) { onPlayAll(tracks, i) }
    }
    CoverShelf(section.title) {
        items(section.items.size, key = { section.items[it].key }) { i ->
            when (val entry = section.items[i]) {
                is HomeFeedItem.Record -> CoverAlbum(entry.album) { onOpenDetail("album", entry.album.id) }
                is HomeFeedItem.Collection -> CoverPlaylist(entry.playlist) { onOpenDetail("playlist", entry.playlist.id) }
                is HomeFeedItem.Performer -> CoverArtist(entry.artist) { onOpenDetail("artist", entry.artist.id) }
                is HomeFeedItem.Track -> CoverCard(entry.song.title, entry.song.artist, entry.song.artworkUrl, entry.song.accent, Modifier.width(CoverCardWidth)) {
                    onPlayAll(tracks, tracks.indexOfFirst { it.id == entry.song.id }.coerceAtLeast(0))
                }
            }
        }
    }
}
