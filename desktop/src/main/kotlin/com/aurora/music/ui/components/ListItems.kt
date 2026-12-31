package com.aurora.music.ui.components

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.data.softTheme
import com.aurora.music.ui.theme.leadTint
import com.aurora.music.ui.theme.songLook
import com.aurora.music.ui.theme.restyledLook
import com.aurora.music.data.PageLayout
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hub
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.ui.explore.LocalDig
import com.aurora.music.ui.explore.LocalRelated
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.playlist.LocalSelectableSongs
import com.aurora.music.ui.playlist.LocalSelectionController
import com.aurora.music.ui.playlist.PickMark
import com.aurora.music.ui.playlist.SelectionMenuItems
import com.aurora.music.ui.playlist.pickedRow
import com.aurora.music.ui.playlist.rememberRowPick
import com.aurora.music.ui.rating.SongRateItem
import com.aurora.music.ui.theme.pressClickable
import androidx.compose.material.icons.filled.VisibilityOff
import com.aurora.music.ui.theme.paperClip
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Radio
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.outlined.Explicit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.music.R
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.onlyOnDevice
import com.aurora.music.localization.appString
import com.aurora.music.localization.localizedMediaType
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.model.accent
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.paperSquare
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.aurora.music.ui.theme.themedCorner

private val RowInset = 8.dp
private val IndexWidth = 32.dp
private val ArtSize = 40.dp
private val CellGap = 12.dp
private val ColumnGap = 16.dp
private val ActionSize = 36.dp
private val DurationWidth = 52.dp
private val DateWidth = 120.dp
private val BadgeWidth = 104.dp
private val CardPanelPadding = 8.dp
private const val TitleWeight = 0.42f
private const val AlbumWeight = 0.33f
// not kept: the format belongs to the language at the time it was made
private val addedFormat get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

// Use the live width for both the heading and every visible row, including rows scrolled into view mid-drag.
@Composable
private fun songColumnReveal(width: Dp, tableMinWidth: Dp): Float {
    // the restyled lists show a column whole or not at all, classic fades it in as the window grows
    if (songLook() != PageLayout.CLASSIC) return if (width >= tableMinWidth) 1f else 0f
    val t = ((width - tableMinWidth + 48.dp) / 96.dp).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun RowScope.albumCell(weight: Float, reveal: Float) =
    Modifier.weight(weight).alpha(reveal).padding(start = ColumnGap * reveal)

private fun dateCell(reveal: Float) =
    Modifier.width(DateWidth * reveal).alpha(reveal).padding(start = ColumnGap * reveal)

// a guest source's songs, albums and artists can't be liked
val LocalCanLike = androidx.compose.runtime.staticCompositionLocalOf<(String) -> Boolean> { { true } }

// songs hidden from every list, and the action that hides one
val LocalHiddenSongs = androidx.compose.runtime.compositionLocalOf { com.aurora.music.data.HiddenSongs.NONE }
val LocalHideSong = androidx.compose.runtime.staticCompositionLocalOf<((Song, Boolean) -> Unit)?> { null }
// marks a book or episode listened to on its server, or not
val LocalSpokenFinished = androidx.compose.runtime.staticCompositionLocalOf<((Song, Boolean) -> Unit)?> { null }

/** Marks a book or an episode as finished, or takes the mark away. Nothing for music. */
@Composable
fun SpokenFinishedMenuItem(song: Song, close: () -> Unit) {
    val part = song.spokenPart ?: return
    val mark = LocalSpokenFinished.current ?: return
    DropdownMenuItem(
        text = { Text(appString(if (part.finished) R.string.spoken_mark_unfinished else R.string.spoken_mark_finished)) },
        onClick = { close(); mark(song, !part.finished) },
        leadingIcon = { Icon(if (part.finished) Icons.Filled.RemoveDone else Icons.Filled.DoneAll, null) },
    )
}
// a pointer hits a star right in the menu
internal const val STARS_BY_POINTER = true
val LocalBlockArtist = androidx.compose.runtime.staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }

@Composable
fun SongRow(
    song: Song,
    isPlaying: Boolean,
    isLiked: Boolean,
    onClick: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onGoToAlbum: (() -> Unit)? = null,
    onGoToArtist: (() -> Unit)? = null,
    isDownloaded: Boolean = false,
    onDownload: (() -> Unit)? = null,
    onRemoveDownload: (() -> Unit)? = null,
    onEditTags: (() -> Unit)? = null,
    serverTagEditing: Boolean = false,
    showAlbum: Boolean = true,
    showArt: Boolean = true,
    showDateAdded: Boolean = false,
    hidden: Boolean = false,
    onToggleHidden: (() -> Unit)? = null,
    lead: (@Composable () -> Unit)? = null,
    badge: String? = null,
    titleStyle: TextStyle? = null,
    tableMinWidth: Dp = PageMetrics.SongTableMinWidth,
) {
    var menuOpen by remember(song.id, song.playbackSource?.providerId) { mutableStateOf(false) }
    var contextAt by remember(song.id, song.playbackSource?.providerId) { mutableStateOf<Offset?>(null) }
    var linking by remember(song.id, song.playbackSource?.providerId) { mutableStateOf(false) }
    var showPlaylists by remember(song.id, song.playbackSource?.providerId) { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val look = songLook()
    val classic = look == PageLayout.CLASSIC
    val size = rowSize()
    val shape = if (classic) rowShape() else size.shape
    val hiddenSongs = LocalHiddenSongs.current
    val (blockedBy, hiddenAlone) = remember(song, hiddenSongs) { hiddenSongs.blockedArtist(song) to hiddenSongs.hidesSong(song) }
    val hiddenEverywhere = hiddenAlone || blockedBy != null
    val block = LocalBlockArtist.current
    val greyed = hidden || hiddenEverywhere
    val hide = LocalHideSong.current
    val canLike = LocalCanLike.current(song.id) && !hiddenEverywhere
    val pick = rememberRowPick(song, LocalSelectableSongs.current.takeUnless { hiddenEverywhere })
    val picking = pick?.active == true
    val selection = LocalSelectionController.current
    // the keys held at the press; a click from the keyboard has none
    val held = remember { arrayOfNulls<PointerKeyboardModifiers>(1) }
    val clickRow = {
        val keys = held[0].also { held[0] = null }
        when {
            pick == null -> onClick()
            keys?.isShiftPressed == true -> pick.stretch()
            pick.active || keys?.isCtrlPressed == true || keys?.isMetaPressed == true -> pick.toggle()
            else -> onClick()
        }
    }
    val menuItems: @Composable (close: () -> Unit) -> Unit = { close ->
        if (picking && pick?.picked == true && selection != null) SelectionMenuItems(selection, close)
        else if (hiddenEverywhere) {
            if (hiddenAlone) DropdownMenuItem(
                text = { Text(appString(R.string.hide_song_undo)) },
                onClick = { close(); hide?.invoke(song, false) },
                leadingIcon = { Icon(Icons.Filled.Visibility, null) },
            )
            if (blockedBy != null) DropdownMenuItem(
                text = { Text(appString(R.string.unblock_artist)) },
                onClick = { close(); block?.invoke(blockedBy, false) },
                leadingIcon = { Icon(Icons.Filled.Block, null) },
            )
        } else {
            DropdownMenuItem(
                text = { Text(appString(R.string.text_play_5d12bd)) },
                onClick = { close(); onClick() },
                leadingIcon = { Icon(Icons.Filled.PlayArrow, null) },
            )
            if (pick != null) DropdownMenuItem(
                text = { Text(appString(R.string.selection_start)) },
                onClick = { close(); pick.toggle() },
                leadingIcon = { Icon(Icons.Filled.Checklist, null) },
            )
            if (onPlayNext != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_play_next_40d33c)) },
                onClick = { close(); onPlayNext() },
                leadingIcon = { Icon(Icons.Filled.QueuePlayNext, null) },
            )
            if (onAddToQueue != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_add_to_queue_69b498)) },
                onClick = { close(); onAddToQueue() },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
            )
            if (canLike) DropdownMenuItem(
                text = { Text(if (isLiked) appString(R.string.text_remove_from_liked_9d1568) else appString(R.string.text_add_to_liked_b99f26)) },
                onClick = { close(); onToggleLike() },
                leadingIcon = { Icon(if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, null) },
            )
            SongRateItem(song, close)
            SpokenFinishedMenuItem(song, close)
            RepostMenuItem(song, close)
            com.aurora.music.ui.screens.player.CopyLinkMenuItem(song) { linking = true }
            if (if (hidden) onToggleHidden != null else hide != null) DropdownMenuItem(
                text = { Text(appString(if (hidden) R.string.hide_song_undo else R.string.hide_song)) },
                onClick = { close(); if (hidden) onToggleHidden?.invoke() else hide?.invoke(song, true) },
                leadingIcon = { Icon(if (hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, null) },
            )
            DropdownMenuItem(
                text = { Text(appString(R.string.track_swipe_playlists)) },
                onClick = { close(); showPlaylists = true },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
            )
            if (isDownloaded && onRemoveDownload != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_remove_download_147742)) },
                onClick = { close(); onRemoveDownload() },
                leadingIcon = { Icon(Icons.Filled.DownloadDone, null, tint = MaterialTheme.colorScheme.primary) },
            ) else if (onDownload != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_download_a479c9)) },
                onClick = { close(); onDownload() },
                leadingIcon = { Icon(Icons.Filled.Download, null) },
            )
            LocalStartRadio.current?.let { startRadio ->
                DropdownMenuItem(
                    text = { Text(appString(R.string.discovery_start_radio)) },
                    onClick = { close(); startRadio(song) },
                    leadingIcon = { Icon(Icons.Filled.Radio, null) },
                )
            }
            LocalRelated.current?.takeIf { ExploreEngine.isSong(song) }?.let { related ->
                DropdownMenuItem(
                    text = { Text(appString(R.string.discovery_related)) },
                    onClick = { close(); related(song) },
                    leadingIcon = { Icon(Icons.Filled.Hub, null) },
                )
            }
            LocalDig.current?.takeIf { ExploreEngine.isSong(song) }?.let { dig ->
                DropdownMenuItem(
                    text = { Text(appString(R.string.dig_from_song)) },
                    onClick = { close(); dig(song) },
                    leadingIcon = { Icon(Icons.Filled.Explore, null) },
                )
            }
            if (onGoToAlbum != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_go_to_album_e2d3b3)) },
                onClick = { close(); onGoToAlbum() },
                leadingIcon = { Icon(Icons.Filled.Album, null) },
            )
            if (onGoToArtist != null) DropdownMenuItem(
                text = { Text(appString(R.string.text_go_to_artist_d8f70c)) },
                onClick = { close(); onGoToArtist() },
                leadingIcon = { Icon(Icons.Filled.Person, null) },
            )
            if (onEditTags != null && (song.streamUrl.startsWith("file:") && com.aurora.music.data.CueClip.of(song.streamUrl) == null || serverTagEditing && !song.onlyOnDevice())) DropdownMenuItem(
                text = { Text(appString(R.string.text_edit_tags_d8a5fc)) },
                onClick = { close(); onEditTags() },
                leadingIcon = { Icon(Icons.Filled.Edit, null) },
            )
        }
    }
    key(song.id, song.playbackSource?.providerId) {
    Box(modifier.fillMaxWidth().pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press) held[0] = event.keyboardModifiers
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                    event.changes.forEach { it.consume() }
                    contextAt = event.changes.first().position
                }
            }
        }
    }) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val reveal = songColumnReveal(maxWidth, tableMinWidth)
    val albumWeight = if (showAlbum) AlbumWeight * reveal else 0f
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = size.height)
            .then(if (size.line) Modifier.rowLine(if (index != null) size.inset + size.index else if (showArt) size.inset + size.art + CellGap else size.inset) else Modifier)
            .clip(shape)
            .then(if (isPlaying && look == PageLayout.SPOTLIGHT) Modifier.background(leadTint()) else Modifier)
            .playingEdge(isPlaying && look == PageLayout.CONSOLE)
            .pickedRow(pick)
            .clickable(enabled = !hiddenEverywhere, interactionSource = interaction, indication = LocalIndication.current, onClick = clickRow)
            .pointerHoverIcon(if (hiddenEverywhere) PointerIcon.Default else PointerIcon.Hand)
            .alpha(if (greyed) 0.45f else 1f)
            .padding(horizontal = size.inset, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lead != null) {
            lead()
            Spacer(Modifier.width(CellGap))
        } else if (index != null && !classic) {
            Box(Modifier.width(size.index)) { TrackNumber(index, isPlaying) }
        } else if (index != null) {
            Box(Modifier.width(IndexWidth), contentAlignment = Alignment.CenterEnd) {
                if (isPlaying) PlayingBars(MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
                else Text(index.toString(), style = MaterialTheme.typography.labelLarge, color = muted, maxLines = 1)
            }
            Spacer(Modifier.width(CellGap))
        }
        if (showArt) {
            Box(contentAlignment = Alignment.Center) {
                Artwork(song.artworkUrl, song.accent, Modifier.size(size.art), corner = size.corner)
                if (isPlaying && index == null) {
                    Box(
                        Modifier.size(size.art).paperClip(RoundedCornerShape(themedCorner(size.corner)))
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayingBars(MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.width(CellGap))
        }
        Column(Modifier.weight(TitleWeight + AlbumWeight - albumWeight)) {
            Text(
                song.title,
                style = titleStyle ?: size.title,
                // the accent has no sure contrast on its own tint
                color = if (isPlaying && look != PageLayout.SPOTLIGHT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (look == PageLayout.CONSOLE && song.suffix.isNotBlank()) {
                    SongFormat(song)
                    Spacer(Modifier.width(6.dp))
                }
                if (song.explicit) {
                    Icon(Icons.Outlined.Explicit, null, tint = muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (greyed) {
                    Icon(Icons.Filled.VisibilityOff, appString(R.string.hide_song_hidden), tint = muted, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (song.spokenPart?.finished == true) {
                    Icon(Icons.Filled.CheckCircle, appString(R.string.spoken_finished), tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (isDownloaded) {
                    Icon(Icons.Filled.DownloadDone, appString(R.string.text_downloaded_c61970), tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(song.artist, style = size.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (albumWeight > 0f) {
            Text(
                song.album,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = albumCell(albumWeight, reveal),
            )
        }
        if (showDateAdded && reveal > 0f) {
            val added = remember(song.dateAddedSec) {
                song.dateAddedSec.takeIf { it > 0 }?.let { addedFormat.format(Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())) }.orEmpty()
            }
            Text(
                added,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = dateCell(reveal),
            )
        }
        // a column of its own, so a row with nothing to say still lines up with the others
        if (badge != null) Box(Modifier.width(BadgeWidth).padding(start = ColumnGap)) {
            if (badge.isNotBlank()) Text(
                badge,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, paperSquare(RoundedCornerShape(themedCorner(6.dp))))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(RowInset))
        if (canLike) RowAction(
            if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            appString(if (picking) R.string.selection_start else if (isLiked) R.string.text_remove_from_liked_9d1568 else R.string.text_add_to_liked_b99f26),
            tint = if (isLiked) MaterialTheme.colorScheme.primary else muted,
            visible = if (picking) isLiked else hovered || isLiked,
            // while picking, a click anywhere on the row picks it
            onClick = if (picking) clickRow else onToggleLike,
        ) else Spacer(Modifier.size(ActionSize))
        Text(
            if (song.durationSec > 0) formatTime(song.durationSec) else "—",
            style = MaterialTheme.typography.labelMedium,
            color = muted,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.width(DurationWidth).padding(end = 8.dp),
        )
        if (picking) Box(Modifier.size(ActionSize), contentAlignment = Alignment.Center) { PickMark(pick?.picked == true, Modifier.size(20.dp)) }
        else Box {
            RowAction(Icons.Outlined.MoreVert, appString(R.string.text_more_4bab2d), tint = muted, visible = hovered || menuOpen) { menuOpen = true }
            if (menuOpen && linking) com.aurora.music.ui.screens.player.CopyLinkMenu(song) { linking = false; menuOpen = false }
            DropdownMenu(expanded = menuOpen && !linking, onDismissRequest = { menuOpen = false }) { menuItems { menuOpen = false } }
        }
    }
    }
    contextAt?.let { at ->
        AtPointer(at) {
            if (linking) com.aurora.music.ui.screens.player.CopyLinkMenu(song) { linking = false; contextAt = null }
            DropdownMenu(expanded = !linking, onDismissRequest = { contextAt = null }) { menuItems { contextAt = null } }
        }
    }
    }
    }
    if (showPlaylists) TrackPlaylistsSheet(song, onDismiss = { showPlaylists = false })
}

@Composable
fun SongListHeader(
    modifier: Modifier = Modifier,
    showIndex: Boolean = true,
    showArt: Boolean = true,
    showAlbum: Boolean = true,
    showDateAdded: Boolean = false,
    badge: String? = null,
    tableMinWidth: Dp = PageMetrics.SongTableMinWidth,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val reveal = songColumnReveal(maxWidth, tableMinWidth)
        val albumWeight = if (showAlbum) AlbumWeight * reveal else 0f
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val size = rowSize()
        val classic = songLook() == PageLayout.CLASSIC
        val label: @Composable RowScope.(String, Modifier, TextAlign) -> Unit = { text, cell, align ->
            Text(text, style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = align, modifier = cell)
        }
        Column {
            Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = size.inset), verticalAlignment = Alignment.CenterVertically) {
                if (showIndex) {
                    label("#", Modifier.width(size.index), if (classic) TextAlign.End else TextAlign.Start)
                    if (classic) Spacer(Modifier.width(CellGap))
                }
                if (showArt) Spacer(Modifier.width(size.art + CellGap))
                label(appString(R.string.text_title_768e0c), Modifier.weight(TitleWeight + AlbumWeight - albumWeight), TextAlign.Start)
                if (albumWeight > 0f) label(appString(R.string.text_album_dfb4c9), albumCell(albumWeight, reveal), TextAlign.Start)
                if (showDateAdded && reveal > 0f) label(appString(R.string.text_date_added_56ab7a), dateCell(reveal), TextAlign.Start)
                if (badge != null) label(badge, Modifier.width(BadgeWidth).padding(start = ColumnGap), TextAlign.Start)
                Spacer(Modifier.width(RowInset + ActionSize))
                Box(Modifier.width(DurationWidth).padding(end = 8.dp), contentAlignment = Alignment.CenterEnd) {
                    Icon(Icons.Outlined.Schedule, null, tint = muted, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(ActionSize))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        }
    }
}

@Composable
private fun RowAction(icon: ImageVector, label: String, tint: Color, visible: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(ActionSize).alpha(if (visible) 1f else 0f).paperClip(CircleShape)
            .clickable(onClickLabel = label, onClick = onClick).pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp))
    }
}

private class RowSize(val inset: Dp, val index: Dp, val art: Dp, val corner: Dp, val height: Dp, val shape: Shape, val title: TextStyle, val artist: TextStyle, val line: Boolean)

// the measures of a phone's row, a little closer together for a pointer
@Composable
private fun rowSize(): RowSize {
    val type = MaterialTheme.typography
    val look = songLook()
    if (look == PageLayout.CLASSIC) return RowSize(RowInset, IndexWidth, ArtSize, 8.dp, PageMetrics.SongRowHeight, RectangleShape, type.titleSmall.copy(fontWeight = FontWeight.Medium), type.bodySmall, false)
    val index = when (look) { PageLayout.DRIFT -> 60.dp; PageLayout.CONSOLE -> 44.dp; else -> 48.dp }
    return songRowLook(look).let { RowSize(it.inset, index, it.art - 4.dp, it.corner, it.height - 4.dp, it.shape, it.title, it.artist, it.line) }
}

@Composable
private fun Modifier.rowLine(start: Dp): Modifier {
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    return drawBehind {
        val from = start.toPx()
        val tall = 1.dp.toPx()
        drawRect(line, Offset(if (layoutDirection == LayoutDirection.Rtl) 0f else from, size.height - tall), Size(size.width - from, tall))
    }
}

@Composable
private fun rowShape(): Shape = if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(themedCorner(12.dp)) else MaterialTheme.shapes.small

@Composable
private fun MediaCard(width: Dp, cover: String, onClick: () -> Unit, modifier: Modifier, menuFor: CollectionItem?, content: @Composable ColumnScope.(art: Dp) -> Unit) {
    val aurora = softTheme(LocalUiPrefs.current.themeStyle)
    val shape = if (isLightsTheme()) MaterialTheme.shapes.extraSmall else if (aurora) RoundedCornerShape(themedCorner(16.dp)) else MaterialTheme.shapes.medium
    Column(
        modifier = modifier
            .width(width)
            .clip(shape)
            .then(if (aurora) Modifier else Modifier.auroraPanel(shape))
            .collectionMenu(menuFor)
            .pressClickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .coverHover(cover)
            .padding(if (aurora) 0.dp else CardPanelPadding),
    ) {
        content(if (aurora) width else width - CardPanelPadding * 2)
        if (aurora) Spacer(Modifier.height(6.dp))
    }
}

@Composable
fun PlaylistCard(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = PageMetrics.CardWidth,
    // set where right-clicking the card opens its menu
    menuFor: CollectionItem? = null,
) {
    if (restyledLook() != PageLayout.CLASSIC) return LookCard(playlist.title, playlist.subtitle, playlist.coverUrl, playlist.accent, width, modifier, stack = true, menuFor = menuFor, onClick = onClick)
    MediaCard(width, playlist.coverUrl, onClick, modifier, menuFor) { art ->
        Artwork(playlist.coverUrl, playlist.accent, Modifier.size(art), corner = 14.dp)
        Spacer(Modifier.height(8.dp))
        Text(playlist.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            playlist.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun AlbumCard(album: Album, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = PageMetrics.CardWidth, menuFor: CollectionItem? = null) {
    if (restyledLook() != PageLayout.CLASSIC) {
        // a single or an ep says so in words, so no badge covers the artwork
        val kind = album.typeLabel.localizedMediaType().takeIf { it != appString(R.string.text_album_dfb4c9) }.orEmpty()
        val line = listOf(kind, album.artist, album.year.takeIf { it > 0 }?.toString().orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        return LookCard(album.title, line, album.artworkUrl, MaterialTheme.colorScheme.secondary, width, modifier, menuFor = menuFor, onClick = onClick)
    }
    MediaCard(width, album.artworkUrl, onClick, modifier, menuFor) { art ->
        Box {
            Artwork(album.artworkUrl, MaterialTheme.colorScheme.secondary, Modifier.size(art), corner = 14.dp)
            val label = album.typeLabel.localizedMediaType()
            if (label != appString(R.string.text_album_dfb4c9)) {
                Text(
                    label,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .paperClip(RoundedCornerShape(themedCorner(6.dp)))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(album.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOf(album.artist, album.year.takeIf { it > 0 }?.toString().orEmpty()).filter { it.isNotBlank() }.joinToString(" • "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ArtistCircle(artist: Artist, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = PageMetrics.CardWidth) {
    if (restyledLook() != PageLayout.CLASSIC) return LookCard(artist.name, "", artist.imageUrl, MaterialTheme.colorScheme.tertiary, width, modifier, circle = true, onClick = onClick)
    // the same panel album and playlist cards sit on, so a row of artists lines up with them
    val aurora = softTheme(LocalUiPrefs.current.themeStyle)
    val shape = if (isLightsTheme()) MaterialTheme.shapes.extraSmall else if (aurora) RoundedCornerShape(themedCorner(16.dp)) else MaterialTheme.shapes.medium
    val art = if (aurora) width else width - CardPanelPadding * 2
    Column(
        modifier = modifier
            .width(width)
            .clip(shape)
            .then(if (aurora) Modifier else Modifier.auroraPanel(shape))
            .pressClickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .then(if (aurora) Modifier.padding(bottom = 6.dp) else Modifier.padding(CardPanelPadding)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Artwork(artist.imageUrl, MaterialTheme.colorScheme.tertiary, Modifier.size(art), corner = art)
        Spacer(Modifier.height(8.dp))
        Text(artist.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(appString(R.string.text_artist_6c3f3d), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
