package com.aurora.music.ui.components

import androidx.compose.foundation.combinedClickable
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.data.softTheme
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.ui.theme.themedCorner
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val GridRows = 4
private val GridRowHeight = 60.dp
private val GridCellWidth = 330.dp
private val GridColumnGap = 12.dp

// one streaming feed shelf; a shelf of songs reads like youtube music's quick picks, a compact grid you play from
@Composable
fun FeedSection(section: HomeFeedSection, bleed: Dp, onOpenDetail: (String, String) -> Unit, onPlayAll: (List<Song>, Int) -> Unit) {
    val hiddenSongs = LocalHiddenSongs.current
    @Suppress("NAME_SHADOWING") val section = remember(section, hiddenSongs) { hiddenSongs.visible(section) }
    if (section.items.isEmpty()) return
    val tracks = remember(section) { section.items.filterIsInstance<HomeFeedItem.Track>().map { it.song } }
    Column {
        SectionHeader(section.title)
        if (section.subtitle.isNotBlank()) Text(section.subtitle,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, top = 2.dp))
        Spacer(Modifier.height(PageMetrics.HeaderToContent))
        if (tracks.size == section.items.size && tracks.size >= GridRows * 2) {
            TrackGrid(tracks) { index -> onPlayAll(tracks, index) }
        } else AdaptiveShelf(section.items, bleed = bleed, key = { it.key }) { entry, width ->
            when (entry) {
                is HomeFeedItem.Record -> AlbumCard(entry.album, { onOpenDetail("album", entry.album.id) }, width = width, menuFor = entry.album.asCollection())
                is HomeFeedItem.Collection -> PlaylistCard(entry.playlist, { onOpenDetail("playlist", entry.playlist.id) }, width = width, menuFor = entry.playlist.asCollection())
                is HomeFeedItem.Performer -> ArtistCircle(entry.artist, { onOpenDetail("artist", entry.artist.id) }, width = width)
                is HomeFeedItem.Track -> FeedTrackCard(entry.song, width) {
                    onPlayAll(tracks, tracks.indexOfFirst { it.id == entry.song.id }.coerceAtLeast(0))
                }
            }
        }
    }
}

@Composable
fun TrackGrid(tracks: List<Song>, onPlay: (Int) -> Unit) {
    val rows = GridRows.coerceAtMost(tracks.size)
    val height = GridRowHeight * rows + 4.dp * (rows - 1)
    val state = rememberLazyGridState()
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    val column = with(LocalDensity.current) { (GridCellWidth + GridColumnGap).toPx() }
    fun page(direction: Int) = scope.launch {
        val shown = (state.layoutInfo.viewportSize.width / column).toInt().coerceAtLeast(1)
        val at = state.firstVisibleItemIndex / rows + (state.firstVisibleItemScrollOffset / column).roundToInt()
        state.animateScrollToItem(((at + direction * shown) * rows).coerceIn(0, tracks.size - 1))
    }
    // the wheel stays with the page, which so many rows would hold up
    Box(Modifier.hoverable(hover)) {
        LazyHorizontalGrid(
            rows = GridCells.Fixed(rows),
            modifier = Modifier.fillMaxWidth().height(height),
            state = state,
            horizontalArrangement = Arrangement.spacedBy(GridColumnGap),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(tracks.size, key = { tracks[it].id }) { index -> TrackGridRow(tracks[index]) { onPlay(index) } }
        }
        ShelfArrows(hovered, state, (height - ArrowSize) / 2) { page(it) }
    }
}

@Composable
private fun TrackGridRow(song: Song, onClick: () -> Unit) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        Modifier.width(GridCellWidth).height(GridRowHeight).paperClip(RoundedCornerShape(themedCorner(10.dp)))
            .background(if (hovered) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f) else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
            .hoverable(hover).clickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Artwork(song.artworkUrl, song.accent, Modifier.size(48.dp), corner = 6.dp)
            if (hovered) Box(Modifier.size(48.dp).paperClip(RoundedCornerShape(themedCorner(6.dp)))
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd), tint = androidx.compose.ui.graphics.Color.White)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun FeedTrackCard(song: Song, width: Dp, onClick: () -> Unit) {
    if (com.aurora.music.ui.theme.restyledLook() != com.aurora.music.data.PageLayout.CLASSIC) return LookCard(song.title, song.artist, song.artworkUrl, song.accent, width, onClick = onClick)
    val aurora = softTheme(LocalUiPrefs.current.themeStyle)
    val shape = if (isLightsTheme()) MaterialTheme.shapes.extraSmall else if (aurora) RoundedCornerShape(themedCorner(16.dp)) else MaterialTheme.shapes.medium
    val inset = if (aurora) 0.dp else 8.dp
    val art = width - inset * 2
    Column(
        Modifier.width(width).clip(shape)
            .then(if (aurora) Modifier else Modifier.auroraPanel(shape))
            .pressClickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand)
            .padding(inset),
    ) {
        Box {
            Artwork(song.artworkUrl, song.accent, Modifier.size(art), corner = 14.dp)
            Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).size(34.dp).paperClip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.PlayArrow, appString(R.string.text_play_5d12bd), tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (aurora) Spacer(Modifier.height(6.dp))
    }
}

// a row of choices such as which library or feed to show
@Composable
fun ChoiceTabs(options: List<Triple<String, String, ImageVector>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier,
    hold: (String) -> (() -> Unit)? = { null }) {
    val scroll = rememberLazyListState()
    LazyRow(modifier.fillMaxWidth().wheelScrollsHorizontally(scroll), scroll, horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
        items(options.size) { i ->
            val (id, label, icon) = options[i]
            val active = id == selected
            val fill by animateColorAsState(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "choiceFill")
            val tint by animateColorAsState(if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, Motion.state(), label = "choiceTint")
            val ink by animateColorAsState(if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "choiceInk")
            HoldTip(hold(id)) {
            Row(
                Modifier.height(36.dp).paperClip(RoundedCornerShape(50))
                    .background(fill)
                    .combinedClickable(onLongClick = hold(id)) { onSelect(id) }.pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.size(18.dp), tint = tint)
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                    color = ink, maxLines = 1)
            }
            }
        }
    }
}

// holding a feed switch flips home's base, and only the hover tells a mouse so
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HoldTip(hold: (() -> Unit)?, content: @Composable () -> Unit) {
    if (hold == null) content()
    else androidx.compose.foundation.TooltipArea(tooltip = { HoverTooltip(appString(R.string.home_hold_switch)) }, delayMillis = 400) { content() }
}

fun feedIcon(id: String): ImageVector = when (id) {
    "discovery", "youtube" -> Icons.Outlined.PlayCircle
    "spotify" -> Icons.Outlined.GraphicEq
    "soundcloud" -> Icons.Outlined.Cloud
    "apple" -> Icons.Outlined.Album
    else -> Icons.Outlined.LibraryMusic
}

// starts a radio from a song wherever a song offers its menu; absent where radio makes no sense
val LocalStartRadio = androidx.compose.runtime.staticCompositionLocalOf<((Song) -> Unit)?> { null }
