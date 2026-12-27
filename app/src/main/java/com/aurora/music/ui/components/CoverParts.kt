package com.aurora.music.ui.components

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.accent
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.asCollection
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.glassChip
import com.aurora.music.ui.theme.isGlassTheme
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.util.accentFor

// the shared pieces of the cover layout: bare artwork, plain text under it, hairlines instead of boxes
internal val CoverGutter = 20.dp
internal val CoverGap = 12.dp
internal val CoverCorner = 10.dp
internal val CoverCardWidth = 164.dp

@Composable
internal fun CoverTitle(text: String, modifier: Modifier = Modifier) = Text(text, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold,
    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.semantics { heading() })

// the whole heading opens the full list when there is one
@Composable
internal fun CoverHeading(title: String, modifier: Modifier = Modifier, onMore: (() -> Unit)? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = CoverGutter), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).then(if (onMore != null) Modifier.paperClip(MaterialTheme.shapes.small)
                .clickable(onClickLabel = appString(R.string.text_see_all_2941c5), role = Role.Button, onClick = onMore).heightIn(min = 48.dp) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() })
            if (onMore != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
        trailing?.invoke(this)
    }
}

@Composable
internal fun CoverShelf(title: String, modifier: Modifier = Modifier, onMore: (() -> Unit)? = null, content: LazyListScope.() -> Unit) {
    Column(modifier) {
        CoverHeading(title, onMore = onMore)
        Spacer(Modifier.height(if (onMore == null) 8.dp else 4.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = CoverGutter), horizontalArrangement = Arrangement.spacedBy(CoverGap), content = content)
    }
}

// no box around it; the press only shrinks the card
@Composable
internal fun CoverCard(
    title: String, subtitle: String, art: String, accent: Color, modifier: Modifier = Modifier, circle: Boolean = false, titleLines: Int = 1,
    item: CollectionItem? = null, onOpen: ((String, String) -> Unit)? = null, picture: (@Composable (Modifier) -> Unit)? = null, onClick: () -> Unit,
) {
    Column(modifier.collectionClickable(item, onOpen = onOpen, onClick = onClick), horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start) {
        val square = Modifier.fillMaxWidth().aspectRatio(1f)
        if (picture != null) picture(square) else Artwork(art, accent, square, corner = if (circle) 500.dp else CoverCorner)
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = titleLines, overflow = TextOverflow.Ellipsis, textAlign = if (circle) TextAlign.Center else null)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun CoverAlbum(album: Album, modifier: Modifier = Modifier.width(CoverCardWidth), onClick: () -> Unit) =
    CoverCard(album.title, album.coverLine(), album.artworkUrl, accentFor(album.id), modifier, item = album.asCollection(), onClick = onClick)

@Composable
internal fun CoverPlaylist(playlist: Playlist, modifier: Modifier = Modifier.width(CoverCardWidth), titleLines: Int = 1, kind: String = "playlist", onClick: () -> Unit) =
    CoverCard(playlist.title, playlist.subtitle, playlist.coverUrl, playlist.accent, modifier, titleLines = titleLines, item = playlist.asCollection(kind), onClick = onClick)

@Composable
internal fun CoverArtist(artist: Artist, modifier: Modifier = Modifier.width(120.dp), onClick: () -> Unit) =
    CoverCard(artist.name, "", artist.imageUrl, accentFor(artist.id), modifier, circle = true, onClick = onClick)

// an ep or a single says so in words, so no badge covers the artwork
@Composable
internal fun Album.coverLine(): String {
    val label = typeLabel.localizedMediaType()
    return listOf(if (label == appString(R.string.text_album_dfb4c9)) "" else label, artist).filter { it.isNotBlank() }.joinToString(" · ")
}

@Composable
internal fun Modifier.coverHairline(start: Dp, end: Dp = 0.dp): Modifier {
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return drawBehind {
        val inset = start.toPx()
        val tail = end.toPx()
        val height = 1.dp.toPx()
        drawRect(line, Offset(if (rtl) tail else inset, size.height - height), Size(size.width - inset - tail, height))
    }
}

@Composable
internal fun CoverRow(
    title: String, subtitle: String, art: String, accent: Color, modifier: Modifier = Modifier, last: Boolean = false,
    item: CollectionItem? = null, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    Row(
        modifier.collectionClickable(item, indication = LocalIndication.current, onClick = onClick).then(if (last) Modifier else Modifier.coverHairline(64.dp))
            .heightIn(min = 64.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(art, accent, Modifier.size(52.dp), corner = 8.dp)
        Spacer(Modifier.width(CoverGap))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

// a 48 dp target around a bare icon
@Composable
internal fun CoverIcon(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) = Icon(icon, label, tint = tint,
    modifier = Modifier.size(48.dp).paperClip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(12.dp))

// the current source as a word with an arrow; the others wait in its menu
@Composable
internal fun CoverChoice(
    options: List<Pair<String, String>>, selected: String, modifier: Modifier = Modifier, filled: Boolean = false, onHold: (() -> Unit)? = null, onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val ink = if (filled) colors.onSurface else colors.onSurfaceVariant
    Box(modifier) {
        Row(
            Modifier.then(if (!filled) Modifier.paperClip(CircleShape) else if (isGlassTheme()) Modifier.glassChip() else Modifier.paperClip(CircleShape).background(colors.surfaceContainerHigh))
                .combinedClickable(role = Role.DropdownList, onLongClick = onHold, onLongClickLabel = onHold?.let { appString(R.string.home_hold_switch) }) { open = true }
                .heightIn(min = if (filled) 40.dp else 48.dp).padding(start = if (filled) 16.dp else 0.dp, end = if (filled) 10.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(options.firstOrNull { it.first == selected }?.second.orEmpty(), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = ink, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    trailingIcon = { if (id == selected) Icon(Icons.Rounded.Check, null, tint = colors.primary) },
                    onClick = { open = false; if (id != selected) onSelect(id) },
                )
            }
        }
    }
}

// back and the page's actions over a large title, so a long title has the whole width
@Composable
internal fun CoverTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, subtitle: String? = null, actions: (@Composable RowScope.() -> Unit)? = null) {
    val inset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(modifier.fillMaxWidth().padding(top = inset + 4.dp, bottom = 8.dp)) {
        if (onBack != null || actions != null) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) CoverIcon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), onClick = onBack)
            Spacer(Modifier.weight(1f))
            actions?.invoke(this)
        }
        Text(title, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = CoverGutter, end = CoverGutter, top = 4.dp).semantics { heading() })
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = CoverGutter))
    }
}

@Composable
internal fun CoverTabs(modifier: Modifier = Modifier, tabs: @Composable RowScope.() -> Unit) =
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = CoverGutter), content = tabs)

@Composable
internal fun CoverTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(colors.onSurface.copy(alpha = if (selected) 0.12f else 0f), Motion.state(), label = "coverTab")
    val ink by animateColorAsState(if (selected) colors.onSurface else colors.onSurfaceVariant, Motion.state(), label = "coverTabInk")
    Box(Modifier.heightIn(min = 48.dp).selectable(selected, interactionSource = null, indication = null, role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1,
            modifier = Modifier.paperClip(CircleShape).background(fill).padding(horizontal = 14.dp, vertical = 6.dp))
    }
}

// artwork that fades away into the page under it
internal fun Modifier.melt(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    drawRect(Brush.verticalGradient(0.55f to Color.Black, 0.78f to Color.Black.copy(alpha = 0.5f), 0.97f to Color.Transparent), blendMode = BlendMode.DstIn)
}
