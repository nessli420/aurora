package com.aurora.music.ui.explore

import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isBareLook
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.NotInterested
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.aurora.music.R
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.ServerType
import com.aurora.music.explore.Explore
import com.aurora.music.explore.ExploreBasis
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.explore.ExploreModel
import com.aurora.music.explore.ExplorePage
import com.aurora.music.explore.ExplorePart
import com.aurora.music.explore.ExploreSource
import com.aurora.music.explore.ExploreState
import com.aurora.music.explore.MapArtist
import com.aurora.music.explore.Reach
import com.aurora.music.explore.StartedAlbum
import com.aurora.music.explore.Trail
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.EmptyState
import com.aurora.music.ui.components.LocalStartRadio
import com.aurora.music.ui.theme.FilledTonalButton
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.panel
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.launch

private val WideFrom = 700.dp
private val PanelWidth = 340.dp
private val TwoTrailsFrom = 1500.dp

// how much of the panel a pick on a phone brings on screen: who it is, and the first song
private val PanelPeek = 220.dp

/** What the page was made from, for under its title. */
@Composable
fun exploreSubtitle(state: ExploreState): String? {
    val page = state.page ?: return if (state.building) appString(R.string.explore_building) else null
    return when {
        page.basis == ExploreBasis.LIKES -> appString(R.string.explore_from_likes)
        page.basis == ExploreBasis.PLAYS && page.plays > 0 -> appPlural(R.plurals.explore_from_plays, page.plays)
        else -> null
    }
}

/** Builds the page again; it turns while a page is being built. */
@Composable
fun ExploreRefresh(model: ExploreModel) {
    val state by model.state.collectAsState()
    if (state.building) Box(Modifier.size(44.dp, 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
    else IconTarget(Icons.Filled.Refresh, appString(R.string.text_refresh_56e3ba), model::refresh)
}

/** Explore from its sources down. [margin] is the page's own; a shelf the host draws brings its own margins. */
@Composable
fun ExploreList(model: ExploreModel, host: ExploreHost, online: Boolean, margin: Dp, gap: Dp, contentPadding: PaddingValues, modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null) {
    val state by model.state.collectAsState()
    LaunchedEffect(model, online, state.era) { if (online) model.open() }
    LifecycleStartEffect(host.previews) { onStopOrDispose { host.previews.stop() } }
    // what was sent away on this visit leaves a line to take it back; it is gone for good on the next
    val before = remember(state.page?.round, state.page?.day) { state.dismissed }
    var gone by remember { mutableStateOf<MapArtist?>(null) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var everySong by rememberSaveable { mutableStateOf(false) }
    var everyAlbum by rememberSaveable { mutableStateOf(false) }
    var everyMood by rememberSaveable { mutableStateOf(false) }
    var browsing by rememberSaveable { mutableStateOf<String?>(null) }
    val place = rememberLazyListState()

    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = maxWidth - margin * 2
        val wide = width >= WideFrom
        val inner = Modifier.padding(horizontal = margin)
        LazyColumn(Modifier.fillMaxSize(), state = place, contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(gap)) {
            if (header != null) item(key = "header") { Box(inner) { header() } }
            val page = state.shown
            if (page == null) {
                item(key = "waiting") {
                    when {
                        !online -> EmptyState(Icons.Filled.CloudOff, appString(R.string.explore_offline))
                        state.failed -> EmptyState(Icons.Filled.CloudOff, appString(R.string.discovery_explore_failed), action = appString(R.string.text_try_again_042c86), onAction = model::refresh)
                        else -> Waiting(wide, inner)
                    }
                }
                return@LazyColumn
            }
            if (page.sources.size > 1) item(key = "sources") { Sources(page.sources, model, margin) }
            host.dig?.let { dig -> item(key = "dig") { DigEntry(dig, host.openDig, wide, inner) } }
            if (state.failed) item(key = "failed") {
                EmptyState(Icons.Filled.CloudOff, appString(R.string.discovery_explore_failed), action = appString(R.string.text_try_again_042c86), onAction = model::refresh)
            } else if (page.basis == ExploreBasis.NOTHING) item(key = "new") {
                EmptyState(Icons.Outlined.Explore, appString(R.string.explore_new_title), subtitle = appString(R.string.explore_new_hint))
            } else item(key = "map") {
                Around(page, state.page?.map ?: page.map, state.reach, model, host, wide, width, contentPadding.calculateBottomPadding(), picked, gone, onPick = { picked = it; gone = null },
                    onGone = { gone = it; model.dismiss(Explore.artistMark(it)) }, onBack = { gone?.let { a -> model.bringBack(Explore.artistMark(a)); picked = a.key }; gone = null }, modifier = inner)
            }

            // a song sent away on this visit keeps its row, so the way back stays under the pointer
            val back = state.dismissed - before
            val listens = (state.page ?: page).let { all -> if (back.isEmpty()) page else all.copy(listens = all.listens.filter { it in page.listens || Explore.songMark(it.song) in back }) }.listens(state.reach)
            if (listens.isNotEmpty() || ExplorePart.LISTENS in page.pending && page.map.isNotEmpty()) item(key = "listens") {
                val playable = listens.filter { Explore.songMark(it.song) !in state.dismissed }.map { it.song }
                val few = if (wide) 9 else 6
                Column(inner) {
                    host.SectionTitle(appString(R.string.explore_listens), appString(R.string.explore_listens_hint),
                        action = appString(R.string.text_play_all_ebb2ff).takeIf { playable.isNotEmpty() }, onAction = { host.previews.stop(); host.play(playable, 0) })
                    Spacer(Modifier.height(12.dp))
                    if (listens.isEmpty()) Columns(List(few) { it }, width) { PlaceholderRow() }
                    else Columns(if (everySong) listens else listens.take(few), width) { listen ->
                        val mark = Explore.songMark(listen.song)
                        if (mark in state.dismissed) GoneRow(listen.song.title, { model.bringBack(mark) })
                        else DiscoveryRow(host, listen.song, listOfNotNull(listen.song.artist, page.sourceOf(listen.song.id)?.label).joinToString(" · "),
                            onPlay = { host.previews.stop(); host.play(playable, playable.indexOfFirst { it.id == listen.song.id }.coerceAtLeast(0)) },
                            near = if (listen.ring == 0) emptyList() else listen.near, note = appString(R.string.explore_you_play_them),
                            onNotForMe = { if (host.previews.state.value.song?.id == listen.song.id) host.previews.stop(); model.dismiss(mark) })
                    }
                    if (listens.size > few) MoreButton(everySong) { everySong = !everySong }
                }
            }
            if (page.trails.isNotEmpty()) item(key = "trails") {
                Column(inner) {
                    host.SectionTitle(appString(R.string.explore_trails), appString(R.string.explore_trails_hint))
                    Spacer(Modifier.height(12.dp))
                    val beside = if (width >= TwoTrailsFrom) 2 else 1
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        page.trails.chunked(beside).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { TrailCard(it, host, wide, Modifier.weight(1f)) } } }
                    }
                }
            }
            if (page.started.isNotEmpty()) item(key = "started") {
                Column(inner) {
                    host.SectionTitle(appString(R.string.explore_started), null)
                    Spacer(Modifier.height(12.dp))
                    Columns(if (everyAlbum || wide) page.started else page.started.take(4), width) { StartedRow(it, host) }
                    if (!wide && page.started.size > 4) MoreButton(everyAlbum) { everyAlbum = !everyAlbum }
                }
            }
            if (page.releases.isNotEmpty()) item(key = "releases") {
                val title = appString(R.string.explore_releases)
                host.shelf(remember(page.releases, title) { HomeFeedSection("explore-releases", title, items = page.releases.map { HomeFeedItem.Record(it.album) }) })
            }
            if (page.waiting.isNotEmpty()) item(key = "library") {
                val title = appString(R.string.explore_waiting)
                val hint = appString(R.string.explore_waiting_hint)
                host.shelf(remember(page.waiting, title) { HomeFeedSection("explore-waiting", title, hint, page.waiting.map { HomeFeedItem.Record(it) }) })
            }
            if (page.genres.isNotEmpty()) item(key = "genres") {
                Column(inner) {
                    host.SectionTitle(appString(R.string.explore_genres), null)
                    Spacer(Modifier.height(12.dp))
                    ChipFlow { page.genres.forEach { genre -> GenreChip(genre.name, { host.openGenre(genre.name) }) } }
                }
            }
            if (page.browsable.isNotEmpty()) browse(page, state, model, host, browsing, { browsing = it }, everyMood, { everyMood = !everyMood }, inner)
        }
    }
}

@Composable
private fun mapHeight(wide: Boolean): Dp = with(LocalDensity.current) { (if (wide) 480.dp else 440.dp) + MaterialTheme.typography.labelMedium.lineHeight.toDp() * 2 }

@Composable
private fun Sources(sources: List<ExploreSource>, model: ExploreModel, margin: Dp) {
    val silent = sources.filter { it.on && !it.answered }
    Column {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sources.forEach { source ->
                val colors = MaterialTheme.colorScheme
                if (!isClassicLook()) FilterChip(source.on, { model.setSource(source.key, !source.on) }, { Text(source.label) },
                    leadingIcon = if (source.on && !source.answered) ({ Icon(Icons.Filled.CloudOff, null, Modifier.size(16.dp), tint = colors.error) }) else null)
                else Row(Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp).paperClip(CircleShape).background(if (source.on) colors.surfaceContainerHigh else Color.Transparent)
                    .border(1.dp, if (source.on) Color.Transparent else colors.outlineVariant, paperSquare(CircleShape))
                    .toggleable(source.on, role = Role.Checkbox) { model.setSource(source.key, it) }.pointerHoverIcon(PointerIcon.Hand)
                    .heightIn(min = 40.dp).padding(start = if (source.on) 10.dp else 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (source.on) Icon(if (source.answered) Icons.Filled.Check else Icons.Filled.CloudOff, null, Modifier.padding(end = 6.dp).size(16.dp), tint = if (source.answered) colors.primary else colors.error)
                    Text(source.label, style = MaterialTheme.typography.labelLarge, color = if (source.on) colors.onSurface else colors.onSurfaceVariant)
                }
            }
        }
        if (silent.isNotEmpty()) Text(appString(R.string.explore_silent, silent.joinToString { it.label }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = margin, end = margin, top = 8.dp))
    }
}

@Composable
private fun Waiting(wide: Boolean, modifier: Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
    MapPlaceholder(Modifier.weight(1f).height(mapHeight(wide)))
    if (wide) Column(Modifier.width(PanelWidth).panel(paperSquare(RoundedCornerShape(20.dp))).padding(horizontal = 8.dp, vertical = 16.dp)) { repeat(4) { PlaceholderRow() } }
}

/** The map with who is picked on it: beside it on a wide page, under it on a narrow one. [under] of the page is behind the app's own bars. */
@Composable
private fun Around(page: ExplorePage, all: List<MapArtist>, reach: Reach, model: ExploreModel, host: ExploreHost, wide: Boolean, width: Dp, under: Dp, picked: String?, gone: MapArtist?, onPick: (String) -> Unit,
                   onGone: (MapArtist) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val sizes = mapSizes(wide)
    val height = mapHeight(wide)
    val mapWidth = if (wide) width - PanelWidth - 24.dp else width
    val artists = remember(page.map, reach, mapWidth, height, sizes.cellWidth, sizes.cellHeight) { mapArtists(page, reach, mapWidth, height, sizes) }
    // the closest one you don't play yet, until you pick somebody
    val chosen = artists.firstOrNull { it.key == picked } ?: artists.filter { it.ring in reach.rings && it.ring > 0 && it.songs.isNotEmpty() }.maxByOrNull { it.strength } ?: artists.firstOrNull()
    Column(modifier) {
        val names = listOf(Reach.NEAR to appString(R.string.explore_reach_near), Reach.FURTHER to appString(R.string.explore_reach_further), Reach.FAR to appString(R.string.explore_reach_far))
        val hint = appString(when (reach) { Reach.NEAR -> R.string.explore_reach_near_hint; Reach.FURTHER -> R.string.explore_reach_further_hint; Reach.FAR -> R.string.explore_reach_far_hint })
        if (wide && !bigText()) Row(verticalAlignment = Alignment.CenterVertically) {
            host.SectionTitle(appString(R.string.explore_map), hint, Modifier.weight(1f))
            Choices(names, reach, model::setReach)
        } else {
            host.SectionTitle(appString(R.string.explore_map), hint)
            // side by side on a phone, big text would break in the middle of a choice
            Choices(names, reach, model::setReach, Modifier.padding(top = 12.dp), stacked = !wide && bigText())
        }
        Spacer(Modifier.height(16.dp))
        if (artists.isEmpty()) MapPlaceholder(Modifier.fillMaxWidth().height(height))
        else if (wide) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            TasteMap(artists, all, reach, chosen?.key, sizes, onPick, Modifier.weight(1f).height(height))
            ArtistPanel(chosen, gone, page, host, onGone, onBack, Modifier.width(PanelWidth))
        } else {
            // the panel can be below the screen, and then a pick would seem to do nothing
            val view = remember { BringIntoViewRequester() }
            val scope = rememberCoroutineScope()
            val reveal = with(LocalDensity.current) { Rect(0f, 0f, 1f, (PanelPeek + under).toPx()) }
            TasteMap(artists, all, reach, chosen?.key, sizes, { key -> onPick(key); scope.launch { view.bringIntoView(reveal) } }, Modifier.fillMaxWidth().height(height))
            Spacer(Modifier.height(16.dp))
            ArtistPanel(chosen, gone, page, host, onGone, onBack, Modifier.fillMaxWidth().bringIntoViewRequester(view))
        }
    }
}

@Composable
private fun ArtistPanel(artist: MapArtist?, gone: MapArtist?, page: ExplorePage, host: ExploreHost, onGone: (MapArtist) -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val inset = if (isBareLook()) 0.dp else 16.dp
    Column(modifier.panel(paperSquare(RoundedCornerShape(20.dp))).padding(vertical = 16.dp)) {
        if (gone != null) GoneRow(gone.name, onBack, Modifier.padding(horizontal = inset / 2))
        if (artist == null) return@Column
        Row(Modifier.padding(start = inset, end = inset / 2), verticalAlignment = Alignment.CenterVertically) {
            Portrait(artist, Modifier.size(64.dp))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(artist.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                (if (artist.ring == 0) artistLine(artist) else nextTo(page.leading(artist)))?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (artist.ring > 0) IconTarget(Icons.Filled.NotInterested, appString(R.string.explore_not_for_me), { host.previews.stop(); onGone(artist) })
        }
        if (artist.songs.isNotEmpty()) {
            Text(appString(R.string.explore_unheard), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = inset, end = inset, top = 16.dp, bottom = 4.dp))
            artist.songs.take(4).forEachIndexed { i, song ->
                DiscoveryRow(host, song, listOfNotNull(page.sourceOf(song.id)?.label, song.album.takeIf { it.isNotBlank() && it != song.title }).joinToString(" · ").ifBlank { song.artist },
                    onPlay = { host.previews.stop(); host.play(artist.songs, i) }, modifier = Modifier.padding(horizontal = inset / 2))
            }
        }
        val radio = LocalStartRadio.current
        ChipFlow(Modifier.padding(start = inset, end = inset, top = 12.dp)) {
            val seed = artist.songs.firstOrNull()
            if (radio != null && seed != null) FilledTonalButton(onClick = { host.previews.stop(); radio(seed) }) { Text(appString(R.string.discovery_start_radio)) }
            if (artist.artistId.isNotBlank()) TextButton(onClick = { host.open("artist", artist.artistId) }) { Text(appString(R.string.text_go_to_artist_d8f70c)) }
        }
    }
}

@Composable
private fun MoreButton(open: Boolean, onClick: () -> Unit) = Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
    TextButton(onClick = onClick) { Text(appString(if (open) R.string.text_show_less_4c852b else R.string.copy_show_all)) }
}

/** The songs of a trail on the line they are walked along. */
@Composable
private fun TrailCard(trail: Trail, host: ExploreHost, wide: Boolean, modifier: Modifier) {
    val name = appString(R.string.explore_trail_name, ExploreEngine.leadOf(trail.from.artist), ExploreEngine.leadOf(trail.to.artist))
    val play = { i: Int -> host.previews.stop(); host.play(trail.songs, i) }
    val color = MaterialTheme.colorScheme.primary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val save: @Composable () -> Unit = { TextButton(onClick = { host.savePlaylist(name, trail.songs) }) { Text(appString(R.string.explore_trail_save)) } }
    val inset = if (isBareLook()) 0.dp else 16.dp
    Column(modifier.panel(paperSquare(RoundedCornerShape(20.dp))).padding(vertical = 16.dp)) {
        Row(Modifier.padding(horizontal = inset), verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 8.dp))
            if (wide) save()
            Spacer(Modifier.width(4.dp))
            PlayCircle(appString(R.string.text_play_5d12bd)) { play(0) }
        }
        Spacer(Modifier.height(12.dp))
        val steps: @Composable (Modifier) -> Unit = { each ->
            trail.songs.forEachIndexed { i, song ->
                Column(each.paperClip(RoundedCornerShape(8.dp)).pressClickable(onClickLabel = appString(R.string.text_play_5d12bd), role = Role.Button) { play(i) }.pointerHoverIcon(PointerIcon.Hand).drawBehind {
                    val y = StepArt.toPx() / 2
                    val cover = (StepArt / 2 + 4.dp).toPx()
                    val first = i == (if (rtl) trail.songs.lastIndex else 0)
                    val last = i == (if (rtl) 0 else trail.songs.lastIndex)
                    if (!first) drawLine(color, Offset(0f, y), Offset(size.width / 2 - cover, y), 2.dp.toPx())
                    if (!last) drawLine(color, Offset(size.width / 2 + cover, y), Offset(size.width, y), 2.dp.toPx())
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Artwork(song.artworkUrl, song.accent, Modifier.size(StepArt), corner = 8.dp)
                    Text(song.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp))
                    Text(song.artist, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp))
                }
            }
        }
        if (wide) Row(Modifier.fillMaxWidth().padding(horizontal = inset / 2)) { steps(Modifier.weight(1f)) }
        else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = inset / 4)) { steps(Modifier.width(104.dp)) }
            Box(Modifier.padding(start = inset / 4, top = 8.dp)) { save() }
        }
    }
}

private val StepArt = 64.dp

@Composable
private fun PlayCircle(label: String, onClick: () -> Unit) = Box(Modifier.size(48.dp).paperClip(CircleShape).background(MaterialTheme.colorScheme.primary).pressClickable(role = Role.Button, onClick = onClick)
    .pointerHoverIcon(PointerIcon.Hand), contentAlignment = Alignment.Center) { Icon(Icons.Filled.PlayArrow, label, tint = MaterialTheme.colorScheme.onPrimary) }

@Composable
private fun StartedRow(started: StartedAlbum, host: ExploreHost) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).pressClickable(role = Role.Button) { host.open("album", started.album.id) }.pointerHoverIcon(PointerIcon.Hand)
        .padding(start = if (isBareLook()) 0.dp else 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(started.album.artworkUrl, Color(accentArgbFor(started.album.id).toInt()), Modifier.size(72.dp), corner = 10.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(started.album.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(started.album.artist, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 8.dp, bottom = 4.dp).fillMaxWidth().height(4.dp).paperClip(CircleShape).background(colors.onSurface.copy(alpha = 0.14f)).clearAndSetSemantics { }) {
                Box(Modifier.fillMaxWidth(started.heard / started.total.toFloat()).fillMaxHeight().background(colors.primary))
            }
            Text(appString(R.string.explore_started_heard, started.heard, started.total), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        IconTarget(Icons.Filled.PlayArrow, appString(R.string.explore_started_rest), { host.previews.stop(); host.play(started.rest, 0) }, tint = colors.primary)
    }
}

private fun LazyListScope.browse(page: ExplorePage, state: ExploreState, model: ExploreModel, host: ExploreHost, browsing: String?, onBrowse: (String) -> Unit, everyMood: Boolean, onMoods: () -> Unit, inner: Modifier) {
    val source = page.browsable.firstOrNull { it.key == browsing } ?: page.browsable.first()
    val shelves = state.shelves[source.key]
    item(key = "browse") {
        LaunchedEffect(source.key, shelves == null) { if (shelves == null) model.browse(source.key) }
        Column(inner) {
            host.SectionTitle(appString(R.string.explore_browse), appString(R.string.explore_browse_hint))
            if (page.browsable.size > 1) Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState())) {
                Choices(page.browsable.map { it.key to it.label }, source.key, onBrowse, scrolls = true)
            }
            when {
                shelves == null || shelves.loading -> Column(Modifier.padding(top = 12.dp)) { repeat(3) { PlaceholderRow() } }
                shelves.failed -> Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appString(R.string.explore_browse_failed, source.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { model.browse(source.key, again = true) }) { Text(appString(R.string.text_try_again_042c86)) }
                }
            }
        }
    }
    shelves?.sections.orEmpty().forEach { section -> item(key = "browse:${source.key}:${section.id}") { host.shelf(section) } }
    if (source.type == ServerType.YOUTUBE_MUSIC && shelves?.loading == false) state.groups.forEach { group ->
        item(key = "moods:${group.title}") {
            Column(inner) {
                host.SectionTitle(group.title, null)
                Spacer(Modifier.height(12.dp))
                ChipFlow {
                    (if (everyMood) group.categories else group.categories.take(MOODS)).forEach { c ->
                        GenreChip(c.title, { host.openCategory(c) }, if (c.colorArgb != 0L) Color(c.colorArgb.toInt()) else MaterialTheme.colorScheme.primary)
                    }
                }
                if (group.categories.size > MOODS) MoreButton(everyMood, onMoods)
            }
        }
    }
}

private const val MOODS = 12
