package com.aurora.music.ui.explore

import com.aurora.music.ui.components.LookSegments
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isBareLook
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotInterested
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.ExploreCategory
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.PreviewState
import com.aurora.music.data.SongPreviews
import com.aurora.music.explore.DigModel
import com.aurora.music.explore.MapArtist
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.LocalCanLike
import com.aurora.music.ui.components.LocalStartRadio
import com.aurora.music.ui.components.SectionHeader
import com.aurora.music.ui.components.TrackPlaylistsSheet
import com.aurora.music.ui.rating.SongRateItem
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.pressClickable

/** What Explore needs of the app around it. */
@Stable
class ExploreHost(
    val previews: SongPreviews,
    val open: (kind: String, id: String) -> Unit,
    val play: (List<Song>, Int) -> Unit,
    val playNext: (Song) -> Unit,
    val addToQueue: (Song) -> Unit,
    val isLiked: @Composable (Song) -> Boolean,
    val toggleLike: (Song) -> Unit,
    val savePlaylist: (name: String, songs: List<Song>) -> Unit,
    val openGenre: (String) -> Unit,
    val openCategory: (ExploreCategory) -> Unit,
    val dig: DigModel? = null,
    val openDig: () -> Unit = {},
    /** Where the line under a shelf's title starts, so the page's own sections line up with [shelf]. */
    val hintIndent: @Composable () -> Dp = { 0.dp },
    /** A shelf of albums, playlists, artists or songs as the rest of the app draws them, margins included. */
    val shelf: @Composable (HomeFeedSection) -> Unit,
) {
    // for the player and sheets: [leave] closes them and then opens the page, and [shelf] has no page margins to keep to
    fun over(leave: (() -> Unit) -> Unit, shelf: @Composable (HomeFeedSection, (String, String) -> Unit) -> Unit): ExploreHost {
        val openPage = { kind: String, id: String -> leave { open(kind, id) } }
        return ExploreHost(previews, openPage, play, playNext, addToQueue, isLiked, toggleLike, savePlaylist, openGenre, openCategory, dig, openDig, hintIndent) { shelf(it, openPage) }
    }
}

internal val ArtSize = 52.dp

@Composable
internal fun nextTo(names: List<String>): String? = when (names.size) {
    0 -> null
    1 -> appString(R.string.explore_next_to_one, names[0])
    else -> appString(R.string.explore_next_to_two, names[0], names[1])
}

/** What to say about an artist where only their name and place are known. */
@Composable
internal fun artistLine(artist: MapArtist): String? = if (artist.plays > 0) appPlural(R.plurals.history_import_plays, artist.plays) else null

@Composable
internal fun ExploreHost.SectionTitle(title: String, hint: String?, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null) = Column(modifier.fillMaxWidth()) {
    // big text needs the whole line for the title
    val below = bigText() && action != null && onAction != null
    SectionHeader(title, action = action.takeUnless { below }, onAction = onAction.takeUnless { below })
    // only classic and spotlight have a bar in front of the title
    val indent = if (isClassicLook() || look() == PageLayout.SPOTLIGHT) hintIndent() else 0.dp
    if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = indent, top = 4.dp))
    if (below && action != null && onAction != null) TextButton(onClick = onAction, modifier = Modifier.padding(start = indent), contentPadding = PaddingValues(0.dp)) { Text(action) }
}

/** One of a few choices that belong together, the picked one filled. They share the width, or with [scrolls] take what they need; [stacked] puts them under each other. */
@Composable
internal fun <T> Choices(options: List<Pair<T, String>>, picked: T, onPick: (T) -> Unit, modifier: Modifier = Modifier, scrolls: Boolean = false, stacked: Boolean = false) {
    if (!isClassicLook()) {
        val chips: @Composable (Modifier) -> Unit = { each -> options.forEach { (value, label) -> FilterChip(value == picked, { onPick(value) }, { Text(label) }, each) } }
        return if (stacked) Column(modifier) { chips(Modifier.fillMaxWidth()) }
            else if (scrolls) Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) { chips(Modifier) }
            else LookSegments(options.map { it.second }, options.indexOfFirst { it.first == picked }, modifier.widthIn(max = 420.dp)) { onPick(options[it].first) }
    }
    val colors = MaterialTheme.colorScheme
    val choice: @Composable (Pair<T, String>, Modifier) -> Unit = { (value, label), each ->
        val on = value == picked
        Box(each.heightIn(min = 40.dp).paperClip(CircleShape).background(if (on) colors.primary else Color.Transparent)
            .selectable(on, role = Role.RadioButton) { onPick(value) }.pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) colors.onPrimary else colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
    val ground = modifier.selectableGroup().paperClip(RoundedCornerShape(24.dp)).background(colors.surfaceContainerHigh).padding(4.dp)
    if (stacked) Column(ground, verticalArrangement = Arrangement.spacedBy(4.dp)) { options.forEach { choice(it, Modifier.fillMaxWidth()) } }
    else Row(ground, horizontalArrangement = Arrangement.spacedBy(4.dp)) { options.forEach { choice(it, if (scrolls) Modifier else Modifier.weight(1f, fill = false)) } }
}

@Composable
internal fun bigText(): Boolean = LocalDensity.current.fontScale >= 1.5f

/** A song you haven't heard: a press plays it, the headphones play a short part. [near] are the artists that led to it. */
@Composable
internal fun DiscoveryRow(host: ExploreHost, song: Song, second: String, onPlay: () -> Unit, modifier: Modifier = Modifier, near: List<String> = emptyList(), note: String? = null, onNotForMe: (() -> Unit)? = null) {
    val preview by host.previews.state.collectAsState()
    val mine = preview.takeIf { it.song?.id == song.id }
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().paperClip(RoundedCornerShape(12.dp)).clickable(onClickLabel = appString(R.string.text_play_5d12bd), role = Role.Button, onClick = onPlay)
        .pointerHoverIcon(PointerIcon.Hand).heightIn(min = 64.dp).padding(start = if (isClassicLook()) 8.dp else 0.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song.artworkUrl, song.accent, Modifier.size(ArtSize), corner = 8.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = if (bigText()) 2 else 1, overflow = TextOverflow.Ellipsis,
                color = if (mine == null) colors.onSurface else colors.primary)
            Text(second, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val spoken = nextTo(near)
            if (spoken != null) Row(Modifier.padding(top = 2.dp).clearAndSetSemantics { contentDescription = spoken }, verticalAlignment = Alignment.CenterVertically) {
                Link(Modifier.padding(end = 6.dp))
                Text(near.take(2).joinToString(), style = MaterialTheme.typography.bodySmall, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        PreviewButton(mine) { host.previews.toggle(song) }
        SongOptions(host, song, onNotForMe)
    }
}

/** The map's line in small: someone of yours, and who they lead to. */
@Composable
internal fun Link(modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Box(modifier.size(18.dp, 8.dp).drawBehind {
        val r = 2.5.dp.toPx()
        val y = size.height / 2
        drawLine(color, Offset(r * 2, y), Offset(size.width - r * 2, y), 1.dp.toPx())
        drawCircle(color, r, Offset(r, y))
        drawCircle(color, r, Offset(size.width - r, y), style = Stroke(1.dp.toPx()))
    })
}

@Composable
private fun PreviewButton(preview: PreviewState?, onClick: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(preview?.startedAt) {
        val from = preview?.startedAt?.takeIf { it > 0 }
        if (from == null) { progress.snapTo(0f); return@LaunchedEffect }
        val left = preview.lengthMs - (System.nanoTime() - from) / 1_000_000
        progress.snapTo((1f - left.toFloat() / preview.lengthMs).coerceIn(0f, 1f))
        progress.animateTo(1f, tween(left.toInt().coerceAtLeast(0), easing = LinearEasing))
    }
    val ring = MaterialTheme.colorScheme.primary
    IconTarget(if (preview == null) Icons.Outlined.Headphones else Icons.Filled.Stop, appString(if (preview == null) R.string.suggest_preview else R.string.suggest_stop),
        tint = if (preview == null) MaterialTheme.colorScheme.onSurfaceVariant else ring, onClick = onClick, modifier = Modifier.drawBehind {
            if (progress.value <= 0f) return@drawBehind
            val across = 32.dp.toPx()
            drawArc(ring, -90f, 360f * progress.value, false, Offset((size.width - across) / 2, (size.height - across) / 2), Size(across, across), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }) { if (preview != null && preview.startedAt == 0L) CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 2.dp) }
}

@Composable
internal fun IconTarget(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant, over: @Composable () -> Unit = {}) {
    Box(modifier.size(44.dp, 48.dp).paperClip(CircleShape).clickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand), contentAlignment = Alignment.Center) {
        over()
        Icon(icon, label, Modifier.size(20.dp), tint = tint)
    }
}

@Composable
internal fun SongOptions(host: ExploreHost, song: Song, onNotForMe: (() -> Unit)?) {
    var open by remember(song.id) { mutableStateOf(false) }
    var filing by remember(song.id) { mutableStateOf(false) }
    Box {
        IconTarget(Icons.Filled.MoreVert, appString(R.string.text_more_4bab2d), { open = true })
        DropdownMenu(open, { open = false }) {
            @Composable fun option(label: String, icon: ImageVector, onClick: () -> Unit) =
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onClick() }, leadingIcon = { Icon(icon, null) })
            option(appString(R.string.text_play_next_40d33c), Icons.Filled.QueuePlayNext) { host.playNext(song) }
            option(appString(R.string.text_add_to_queue_69b498), Icons.AutoMirrored.Filled.QueueMusic) { host.addToQueue(song) }
            if (LocalCanLike.current(song.id)) {
                val liked = host.isLiked(song)
                option(appString(if (liked) R.string.text_remove_from_liked_9d1568 else R.string.text_add_to_liked_b99f26), if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder) { host.toggleLike(song) }
            }
            SongRateItem(song) { open = false }
            option(appString(R.string.track_playlists_add), Icons.AutoMirrored.Filled.PlaylistAdd) { filing = true }
            LocalStartRadio.current?.let { start -> option(appString(R.string.discovery_start_radio), Icons.Filled.Radio) { start(song) } }
            LocalRelated.current?.let { related -> option(appString(R.string.discovery_related), Icons.Filled.Hub) { related(song) } }
            LocalDig.current?.let { dig -> option(appString(R.string.dig_from_song), Icons.Filled.Explore) { dig(song) } }
            if (song.artistId.isNotBlank()) option(appString(R.string.text_go_to_artist_d8f70c), Icons.Filled.Person) { host.open("artist", song.artistId) }
            if (song.albumId.isNotBlank()) option(appString(R.string.text_go_to_album_e2d3b3), Icons.Filled.Album) { host.open("album", song.albumId) }
            if (onNotForMe != null) option(appString(R.string.explore_not_for_me), Icons.Filled.NotInterested, onNotForMe)
        }
    }
    if (filing) TrackPlaylistsSheet(song) { filing = false }
}

/** Where something was before it was sent away, for as long as the page is open. */
@Composable
internal fun GoneRow(name: String, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(appString(R.string.explore_gone, name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = onUndo) { Text(appString(R.string.text_undo_39fc72)) }
    }
}

@Composable
internal fun PlaceholderRow() {
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ArtSize).paperClip(RoundedCornerShape(8.dp)).background(fill))
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(160.dp, 12.dp).paperClip(RoundedCornerShape(6.dp)).background(fill))
            Box(Modifier.size(96.dp, 10.dp).paperClip(RoundedCornerShape(6.dp)).background(fill))
        }
    }
}

/** [items] in as many columns as fit, read row by row. */
@Composable
internal fun <T> Columns(items: List<T>, width: Dp, gap: Dp = 16.dp, content: @Composable (T) -> Unit) {
    val columns = ((width + gap) / (CellWidth + gap)).toInt().coerceIn(1, 3)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { Box(Modifier.weight(1f)) { content(it) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private val CellWidth = 340.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipFlow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

/** A mood or genre, in the colour its source gives it. */
@Composable
internal fun GenreChip(name: String, onClick: () -> Unit, color: Color = MaterialTheme.colorScheme.primary) {
    Row(Modifier.height(IntrinsicSize.Min).heightIn(min = 48.dp).widthIn(min = 96.dp).paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .pressClickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(if (isPaperTheme()) 4.dp else 6.dp).fillMaxHeight().background(color))
        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp, end = 16.dp))
    }
}
