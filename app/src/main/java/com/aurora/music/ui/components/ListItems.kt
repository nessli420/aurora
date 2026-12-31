package com.aurora.music.ui.components

import com.aurora.music.data.softTheme
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.foundation.layout.heightIn
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.isBareLook
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.songLook
import com.aurora.music.ui.screens.home.spotlightTint
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import com.aurora.music.explore.ExploreEngine
import com.aurora.music.ui.explore.LocalDig
import com.aurora.music.ui.explore.LocalRelated
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.playlist.LocalSelectableSongs
import com.aurora.music.ui.playlist.PickMark
import com.aurora.music.ui.playlist.pickedRow
import com.aurora.music.ui.playlist.rememberRowPick
import com.aurora.music.ui.rating.SongRateItem
import com.aurora.music.ui.theme.paperClip
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Block
import com.aurora.music.localization.localizedMediaType

import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.RemoveDone
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueuePlayNext
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.outlined.Explicit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreVert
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.screens.player.CopyLinkMenuItem
import com.aurora.music.ui.screens.player.PlaybackSourceMenuItems
import com.aurora.music.ui.screens.player.SongMenuPage
import com.aurora.music.ui.screens.player.SongPageMenu
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.onlyOnDevice
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.glassCard
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.model.accent
import com.aurora.music.ui.layout.cardHeight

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
// a finger needs the larger stars of the sheet
internal const val STARS_BY_POINTER = false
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
    hidden: Boolean = false,
    onToggleHidden: (() -> Unit)? = null,
    showArt: Boolean = true,
    titleStyle: androidx.compose.ui.text.TextStyle? = null,
    lead: (@Composable () -> Unit)? = null,
    tag: (@Composable () -> Unit)? = null,
    // an artist every row of the page shares, left out of the cover rows
    pageArtist: String? = null,
) {
    val style = songLook()
    val look = songRowLook(style)
    // every style but classic has the large targets and fewer marks
    val styled = style != PageLayout.CLASSIC
    val cover = style == PageLayout.COVER
    var menuOpen by remember(song.id, song.playbackSource?.providerId) { mutableStateOf(false) }
    var page by remember(song.id, song.playbackSource?.providerId) { mutableStateOf<SongMenuPage?>(null) }
    var showPlaylists by remember(song.id, song.playbackSource?.providerId) { mutableStateOf(false) }
    val shape = look.shape
    val glass = LocalUiPrefs.current.themeStyle == ThemeStyle.GLASS && !styled
    val tablet = com.aurora.music.ui.layout.LocalWindowLayout.current.useNavigationRail
    val hiddenSongs = LocalHiddenSongs.current
    val (blockedBy, hiddenAlone) = remember(song, hiddenSongs) { hiddenSongs.blockedArtist(song) to hiddenSongs.hidesSong(song) }
    val hiddenEverywhere = hiddenAlone || blockedBy != null
    val block = LocalBlockArtist.current
    val greyed = hidden || hiddenEverywhere
    val hide = LocalHideSong.current
    val canLike = LocalCanLike.current(song.id) && !hiddenEverywhere
    val itemKey = remember(song.id, song.playbackSource?.providerId) { song.id to song.playbackSource?.providerId }
    val pick = rememberRowPick(song, LocalSelectableSongs.current.takeUnless { hiddenEverywhere })
    val picking = pick?.active == true
    // a list can change under a finger that is down; the press ends there instead of reaching the song that took the place
    val first = remember { itemKey }
    androidx.compose.runtime.key(itemKey.takeIf { it != first }) {
    TrackSwipeActions(modifier, shape, isLiked, enabled = !menuOpen && !showPlaylists && !hiddenEverywhere && !picking, itemKey = itemKey,
        onPlayNext = onPlayNext, onQueue = onAddToQueue, onLike = onToggleLike.takeIf { canLike },
        onPlaylists = { showPlaylists = true }) {
    // only tablets need the measured width so phones skip the per-row subcomposition
    val wide: @Composable (Boolean) -> Unit = { albumColumn ->
    val target = if (tablet || styled) 48.dp else 36.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (glass) Modifier.padding(vertical = 3.dp).glassCard(shape, if (isPlaying) MaterialTheme.colorScheme.primary else Color.Unspecified)
                else Modifier.clip(shape))
            .then(if (isPlaying && style == PageLayout.SPOTLIGHT) Modifier.background(spotlightTint(song.artworkUrl, song.accent)) else Modifier.playingEdge(isPlaying && style == PageLayout.CONSOLE))
            .pickedRow(pick)
            .then(if (pick == null) Modifier.clickable(enabled = !hiddenEverywhere, onClick = onClick) else Modifier.combinedClickable(
                onLongClickLabel = appString(R.string.selection_start),
                // a second hold takes everything in between
                onLongClick = { if (pick.active) pick.stretch() else pick.toggle() },
                onClick = { if (pick.active) pick.toggle() else onClick() },
            ))
            .then(if (styled) (if (look.line) Modifier.coverHairline(look.inset + if (showArt) look.art + 12.dp else if (cover) 40.dp else 0.dp, look.inset) else Modifier)
                .heightIn(min = look.height).padding(start = look.inset, end = 4.dp, top = 6.dp, bottom = 6.dp)
                else Modifier.padding(horizontal = 8.dp, vertical = if (glass) 6.dp else 8.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lead?.invoke()
        if (showArt) Box(contentAlignment = Alignment.Center, modifier = Modifier.alpha(if (greyed) 0.4f else 1f)) {
            Artwork(song.artworkUrl, song.accent, Modifier.size(look.art), corner = look.corner)
            if (isPlaying) {
                Box(
                    Modifier.size(look.art).paperClip(RoundedCornerShape(look.corner))
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayingBars(MaterialTheme.colorScheme.primary, Modifier.size(20.dp).testTag("song-row-playing-bars"), animated = true)
                }
            }
        }
        if (showArt) Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(if (greyed) 0.45f else 1f)) {
            Text(
                song.title,
                style = titleStyle ?: look.title,
                // on spotlight's tinted row the accent would lose its contrast
                color = if (isPlaying && style != PageLayout.SPOTLIGHT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val artist = song.artist.takeUnless { styled && it == pageArtist }.orEmpty()
            val format = style == PageLayout.CONSOLE && tag == null && song.suffix.isNotBlank()
            if (artist.isNotEmpty() || tag != null || format || song.explicit) {
            if (!styled) Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (tag != null) {
                    tag()
                    Spacer(Modifier.width(6.dp))
                }
                if (format) {
                    SongFormat(song)
                    Spacer(Modifier.width(6.dp))
                }
                if (song.explicit) {
                    Icon(
                        Icons.Outlined.Explicit, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp).padding(end = 0.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    artist,
                    style = look.artist,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            }
        }
        if (albumColumn) {
            Text(
                song.album,
                style = look.artist,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.75f).padding(horizontal = 16.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        if (greyed) {
            Icon(Icons.Filled.VisibilityOff, appString(R.string.hide_song_hidden), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        if (song.spokenPart?.finished == true) {
            Icon(Icons.Filled.CheckCircle, appString(R.string.spoken_finished), tint = if (styled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        if (isDownloaded) {
            Icon(Icons.Filled.DownloadDone, appString(R.string.text_downloaded_c61970), tint = if (styled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        // on a phone the other styles keep the heart for liked songs; the menu and the swipe like the others
        if (canLike && (!styled || tablet || isLiked)) {
            val heart: @Composable () -> Unit = {
                Icon(
                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = appString(if (isLiked) R.string.text_remove_from_liked_9d1568 else R.string.text_add_to_liked_b99f26).takeUnless { picking },
                    tint = if (isLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(if (styled && !tablet) 15.dp else if (tablet) 12.dp else 6.dp),
                )
            }
            // while picking, a tap anywhere on the row picks it
            if (picking) Box(Modifier.size(target)) { heart() }
            else LikeHeart(song, onToggleLike, Modifier.size(if (styled && !tablet) 44.dp else target).paperClip(CircleShape)) { heart() }
        }
        if (look.time || tablet) Text(
            if (song.durationSec > 0) formatTime(song.durationSec) else "—",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (tablet) androidx.compose.ui.text.style.TextAlign.End else null,
            modifier = Modifier.padding(horizontal = 6.dp).then(if (tablet) Modifier.width(44.dp) else Modifier),
        )
        if (picking) PickMark(pick?.picked == true, Modifier.size(if (tablet || styled) 48.dp else 32.dp).padding(if (tablet || styled) 12.dp else 4.dp))
        else Box {
            Icon(
                if (cover || style == PageLayout.DRIFT) Icons.Rounded.MoreHoriz else Icons.Outlined.MoreVert, appString(R.string.text_more_4bab2d),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(if (tablet || styled) 48.dp else 32.dp).paperClip(CircleShape).clickable { menuOpen = true }
                    .padding(if (tablet || styled) 12.dp else 4.dp),
            )
            if (menuOpen) page?.let { SongPageMenu(song, it) { page = null; menuOpen = false } }
            SongMenu(expanded = menuOpen && page == null, onDismissRequest = { menuOpen = false }) {
                if (hiddenEverywhere) SongMenuSection(0) {
                    if (hiddenAlone) DropdownMenuItem(
                        text = { Text(appString(R.string.hide_song_undo)) },
                        onClick = { menuOpen = false; hide?.invoke(song, false) },
                        leadingIcon = { Icon(Icons.Filled.Visibility, null) },
                    )
                    if (blockedBy != null) DropdownMenuItem(
                        text = { Text(appString(R.string.unblock_artist)) },
                        onClick = { menuOpen = false; block?.invoke(blockedBy, false) },
                        leadingIcon = { Icon(Icons.Filled.Block, null) },
                    )
                } else {
                    SongMenuSection(0) {
                        DropdownMenuItem(
                            text = { Text(appString(R.string.text_play_5d12bd)) },
                            onClick = { menuOpen = false; onClick() },
                            leadingIcon = { Icon(Icons.Filled.PlayArrow, null) },
                        )
                        if (canLike) DropdownMenuItem(
                            text = { Text(if (isLiked) appString(R.string.text_remove_from_liked_9d1568) else appString(R.string.text_add_to_liked_b99f26)) },
                            onClick = { menuOpen = false; onToggleLike() },
                            leadingIcon = { Icon(if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, null) },
                        )
                        SongRateItem(song) { menuOpen = false }
                        SpokenFinishedMenuItem(song) { menuOpen = false }
                        DropdownMenuItem(
                            text = { Text(appString(R.string.track_swipe_playlists)) },
                            onClick = { menuOpen = false; showPlaylists = true },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                        )
                        if (isDownloaded && onRemoveDownload != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_remove_download_147742)) },
                            onClick = { menuOpen = false; onRemoveDownload() },
                            leadingIcon = { Icon(Icons.Filled.DownloadDone, null, tint = MaterialTheme.colorScheme.primary) },
                        ) else if (onDownload != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_download_a479c9)) },
                            onClick = { menuOpen = false; onDownload() },
                            leadingIcon = { Icon(Icons.Filled.Download, null) },
                        )
                        // tag edit only on files android lets us change or backends with metadata write
                        if (onEditTags != null && (com.aurora.music.data.tagFileOf(song) != null || serverTagEditing && !song.onlyOnDevice())) DropdownMenuItem(
                            text = { Text(appString(R.string.text_edit_tags_d8a5fc)) },
                            onClick = { menuOpen = false; onEditTags() },
                            leadingIcon = { Icon(Icons.Filled.Edit, null) },
                        )
                        // only the playing song can be swapped to another source or match
                        if (isPlaying) PlaybackSourceMenuItems(song, pick = { page = SongMenuPage.SOURCE }) { menuOpen = false }
                    }
                    SongMenuSection(1) {
                        if (onPlayNext != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_play_next_40d33c)) },
                            onClick = { menuOpen = false; onPlayNext() },
                            leadingIcon = { Icon(Icons.Filled.QueuePlayNext, null) },
                        )
                        if (onAddToQueue != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_add_to_queue_69b498)) },
                            onClick = { menuOpen = false; onAddToQueue() },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                        )
                        LocalStartRadio.current?.let { startRadio ->
                            DropdownMenuItem(
                                text = { Text(appString(R.string.discovery_start_radio)) },
                                onClick = { menuOpen = false; startRadio(song) },
                                leadingIcon = { Icon(Icons.Filled.Radio, null) },
                            )
                        }
                        LocalRelated.current?.takeIf { ExploreEngine.isSong(song) }?.let { related ->
                            DropdownMenuItem(
                                text = { Text(appString(R.string.discovery_related)) },
                                onClick = { menuOpen = false; related(song) },
                                leadingIcon = { Icon(Icons.Filled.Hub, null) },
                            )
                        }
                        LocalDig.current?.takeIf { ExploreEngine.isSong(song) }?.let { dig ->
                            DropdownMenuItem(
                                text = { Text(appString(R.string.dig_from_song)) },
                                onClick = { menuOpen = false; dig(song) },
                                leadingIcon = { Icon(Icons.Filled.Explore, null) },
                            )
                        }
                    }
                    SongMenuSection(2) {
                        if (onGoToAlbum != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_go_to_album_e2d3b3)) },
                            onClick = { menuOpen = false; onGoToAlbum() },
                            leadingIcon = { Icon(Icons.Filled.Album, null) },
                        )
                        if (onGoToArtist != null) DropdownMenuItem(
                            text = { Text(appString(R.string.text_go_to_artist_d8f70c)) },
                            onClick = { menuOpen = false; onGoToArtist() },
                            leadingIcon = { Icon(Icons.Filled.Person, null) },
                        )
                    }
                    SongMenuSection(3) {
                        RepostMenuItem(song) { menuOpen = false }
                        CopyLinkMenuItem(song) { page = SongMenuPage.LINK }
                        if (if (hidden) onToggleHidden != null else hide != null) DropdownMenuItem(
                            text = { Text(appString(if (hidden) R.string.hide_song_undo else R.string.hide_song)) },
                            onClick = { menuOpen = false; if (hidden) onToggleHidden?.invoke() else hide?.invoke(song, true) },
                            leadingIcon = { Icon(if (hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, null) },
                        )
                    }
                }
            }
        }
    }
    }
    if (tablet && showAlbum && song.album.isNotBlank()) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) { wide(maxWidth >= 680.dp) }
    } else wide(false)
    }
    }
    if (showPlaylists) TrackPlaylistsSheet(song, onDismiss = { showPlaylists = false })
}

@Composable
fun PlaylistCard(
    playlist: Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: androidx.compose.ui.unit.Dp = 156.dp,
    titleLines: Int = 1,
    // set where holding the card opens its menu
    menuFor: CollectionItem? = null,
) {
    if (!isClassicLook()) return LookCard(playlist.title, playlist.subtitle, playlist.coverUrl, playlist.accent, width, modifier, stack = true, titleLines = titleLines, item = menuFor, onClick = onClick)
    Column(
        modifier = modifier
            .width(width)
            .clip(if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(16.dp) else MaterialTheme.shapes.medium)
            .then(if (LocalUiPrefs.current.themeStyle.let { !softTheme(it) && it != ThemeStyle.GLASS }) Modifier.auroraPanel(MaterialTheme.shapes.medium) else Modifier)
            .collectionClickable(menuFor, onClick = onClick)
            .padding(8.dp),
    ) {
        Artwork(playlist.coverUrl, playlist.accent, Modifier.size(width - 16.dp), corner = 14.dp)
        Spacer(Modifier.height(10.dp))
        Text(
            playlist.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            playlist.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun AlbumCard(album: Album, onClick: () -> Unit, modifier: Modifier = Modifier, width: androidx.compose.ui.unit.Dp = 156.dp, menuFor: CollectionItem? = null) {
    if (!isClassicLook()) return LookCard(album.title, listOf(album.coverLine(), album.year.takeIf { it > 0 }?.toString().orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
        album.artworkUrl, MaterialTheme.colorScheme.secondary, width, modifier, item = menuFor, onClick = onClick)
    Column(
        modifier = modifier
            .width(width)
            .clip(if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(16.dp) else MaterialTheme.shapes.medium)
            .then(if (LocalUiPrefs.current.themeStyle.let { !softTheme(it) && it != ThemeStyle.GLASS }) Modifier.auroraPanel(MaterialTheme.shapes.medium) else Modifier)
            .collectionClickable(menuFor, onClick = onClick)
            .padding(8.dp),
    ) {
        Box {
            Artwork(album.artworkUrl, MaterialTheme.colorScheme.secondary, Modifier.size(width - 16.dp), corner = 14.dp)
            val label = album.typeLabel.localizedMediaType()
            if (label != appString(R.string.text_album_dfb4c9)) {
                Text(
                    label,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                        .paperClip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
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
fun ArtistCircle(artist: Artist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!isClassicLook()) return LookCard(artist.name, "", artist.imageUrl, MaterialTheme.colorScheme.tertiary, 132.dp, modifier, circle = true, onClick = onClick)
    Column(
        modifier = modifier
            .width(124.dp)
            .clip(if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA) RoundedCornerShape(16.dp) else MaterialTheme.shapes.medium)
            .pressClickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Artwork(artist.imageUrl, MaterialTheme.colorScheme.tertiary, Modifier.size(108.dp), corner = 108.dp)
        Spacer(Modifier.height(8.dp))
        Text(artist.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(appString(R.string.text_artist_6c3f3d), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun RecentTile(playlist: Playlist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val height = cardHeight(60.dp, MaterialTheme.typography.titleSmall, MaterialTheme.typography.titleSmall)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (isBareLook()) Modifier
                else if (!isClassicLook()) Modifier.lookPanel()
                else if (LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA)
                    Modifier.paperClip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                else Modifier.auroraPanel(MaterialTheme.shapes.small)
            )
            .pressClickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(playlist.coverUrl, playlist.accent, Modifier.size(height), corner = if (isBareLook()) 8.dp else 0.dp)
        Text(
            playlist.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp).weight(1f),
        )
    }
}
