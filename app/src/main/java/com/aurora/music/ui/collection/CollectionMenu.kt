package com.aurora.music.ui.collection

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.aurora.music.ui.theme.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.aurora.music.R
import com.aurora.music.data.AutoDownloadPlaylist
import com.aurora.music.data.DOWNLOADED_ALBUM
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.SongLink
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.LocalBlockArtist
import com.aurora.music.ui.components.LocalHiddenSongs
import com.aurora.music.ui.components.LocalSpokenFinished
import com.aurora.music.ui.components.LocalStartRadio
import com.aurora.music.ui.components.NameField
import com.aurora.music.ui.components.SpokenFinishedMenuItem
import com.aurora.music.ui.copying.LocalPlaylistSync
import com.aurora.music.ui.copying.rememberSyncable
import com.aurora.music.ui.explore.ExploreItems
import com.aurora.music.ui.explore.digList
import com.aurora.music.ui.offline.PlaylistOfflineDialog
import com.aurora.music.ui.playing.DetailPlaybackMenuItems
import com.aurora.music.ui.playing.FindPlayingSongMenuItem
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playlist.DeletePlaylistDialog
import com.aurora.music.ui.rating.LocalRate
import com.aurora.music.ui.rating.LocalSongRatings
import com.aurora.music.ui.rating.RateMenuItem
import com.aurora.music.ui.rating.RateRequest
import com.aurora.music.ui.rating.takesStars
import com.aurora.music.ui.screens.library.FolderEdits
import com.aurora.music.ui.screens.library.FolderPrompt
import com.aurora.music.ui.screens.library.FolderPromptDialog
import com.aurora.music.ui.screens.player.LocalSongSources
import com.aurora.music.ui.screens.player.linkIcon
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors
import com.aurora.music.util.tryLoad
import kotlinx.coroutines.launch

@Composable
internal fun CollectionMenu(item: CollectionItem, expanded: Boolean, page: CollectionPage? = null, onOpen: ((String, String) -> Unit)? = null, onDismiss: () -> Unit) {
    val menus = LocalCollectionMenus.current ?: return
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        var linking by remember { mutableStateOf(false) }
        if (linking) LinkItems(menus, item, onDismiss)
        else CollectionItems(menus, item, page, onOpen ?: menus.open, onLink = { linking = true }, onDismiss)
    }
}

@Composable
private fun CollectionItems(menus: CollectionMenus, item: CollectionItem, page: CollectionPage?, onOpen: (String, String) -> Unit,
                            onLink: () -> Unit, onDismiss: () -> Unit) {
    val kind = item.kind
    val connection = menus.connection()
    val playlist = kind == "playlist"
    val album = kind == "album" || kind == DOWNLOADED_ALBUM
    // some lists leave the artist out or have the year in its place
    val named = item.rated?.takeIf { it.artist.isNotBlank() && it.artist.toIntOrNull() == null }
    // love and hate are only for songs
    val rates = album && LocalRate.current != null && LocalSongRatings.current?.takesStars() == true && remember(item.id) { !menus.repository.isSpokenAlbum(item.id) }
    // only its page tells whether a playlist can be edited and where it is filed, whether a book is finished, and who made a pinned album
    val asks = playlist || kind == "album" && LocalSpokenFinished.current != null && menus.repository.hasSpokenSource || rates && named == null
    val data by produceState(page?.data, item.id, page?.data) { if (page == null && asks) value = tryLoad { menus.repository.detail(kind, item.id) }.getOrNull() }
    val tree by produceState<PlaylistFolder?>(null, item.id) {
        if (playlist && menus.repository.supportsPlaylistFolders()) value = tryLoad { menus.repository.playlistFolders() }.getOrNull()
    }
    val enabled = page == null || page.tracks.isNotEmpty()

    @Composable
    fun option(label: String, icon: ImageVector, tint: Color? = null, enabled: Boolean = true, onClick: () -> Unit) = DropdownMenuItem(
        text = { Text(label) }, enabled = enabled, onClick = { onDismiss(); onClick() },
        leadingIcon = { if (tint == null) Icon(icon, null) else Icon(icon, null, tint = tint) },
    )

    val queue = LocalQueuePlayback.current
    val here = queue.origin == QueueOrigin.of(kind, item.id)
    if (page != null || here) FindPlayingSongMenuItem(onDismiss)
    if (playlist || kind == "liked") option(appString(R.string.playlist_offline), Icons.Filled.OfflinePin) { menus.openOffline(item, page) }
    if (page != null) DetailPlaybackMenuItems(page.playback, enabled, onDismiss)
    else {
        val playing = here && queue.playing
        option(appString(if (playing) R.string.text_pause_781961 else R.string.text_play_5d12bd), if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow) {
            if (here) queue.toggle() else menus.play(item, shuffle = false)
        }
        option(appString(R.string.text_shuffle_5b772b), Icons.Filled.Shuffle) { menus.play(item, shuffle = true) }
    }
    option(appString(R.string.text_add_all_to_queue_6cb104), Icons.AutoMirrored.Filled.QueueMusic, enabled = enabled) { menus.queue(item, page) }
    SpokenPlayback.book(page?.tracks ?: data?.tracks.orEmpty())?.let { SpokenFinishedMenuItem(it, onDismiss) }
    if (playlist) AutoDownloadItem(menus, item.id, connection, onDismiss)
    LocalStartRadio.current?.let { start ->
        option(appString(R.string.discovery_start_radio), Icons.Filled.Radio, enabled = enabled) { menus.startRadio(item, page, start) }
    }
    digList(kind, item.id, item.title, item.artUrl, page?.tracks ?: data?.tracks.orEmpty())?.let { ExploreItems(it, enabled, onDismiss = onDismiss) }
    if (album) {
        val known = remember(page?.data) { page == null || page.data.artistId() != null }
        if (known) option(appString(R.string.text_go_to_artist_d8f70c), Icons.Filled.Person) { menus.openArtist(item, page, onOpen) }
    }
    if (kind == "artist") {
        val followed = item.id in menus.follows.ids.collectAsState().value
        option(appString(if (followed) R.string.unfollow else R.string.follow), if (followed) Icons.Filled.PersonRemove else Icons.Filled.PersonAdd) { menus.toggleFollow(item) }
        LocalBlockArtist.current?.let { block ->
            val blocked = LocalHiddenSongs.current.isBlocked(item.title)
            option(appString(if (blocked) R.string.unblock_artist else R.string.block_artist), Icons.Filled.Block) { block(item.title, !blocked) }
        }
    }
    if (kind == MIX_KIND || (kind == "album" || playlist) && menus.repository.canLike(item.id)) {
        val liked = item.id in menus.likedIds()
        option(appString(if (liked) R.string.text_unlike_e4fc40 else R.string.text_like_c7e02c), if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder) {
            menus.toggleLike(item.id, kind)
        }
    }
    if (rates) {
        val from = page?.data ?: data
        val rated = remember(item, from) { named ?: from?.ratingSubject() }
        // keeps its place until the page is there, so no row moves under the pointer
        if (rated != null || from == null) RateMenuItem(remember(rated) { rated?.let { RateRequest(null, it, item.artUrl) } }, onDismiss)
    }
    if (LocalSongSources.current != null && menus.repository.linksCollection(kind, item.id)) DropdownMenuItem(
        text = { Text(appString(R.string.song_menu_copy_link)) }, leadingIcon = { Icon(Icons.Filled.Link, null) }, onClick = onLink)
    // a generated mix lives on home only
    if (kind != MIX_KIND) {
        val pinned = connection.pins.any { it.id == item.id && it.kind == kind }
        option(appString(if (pinned) R.string.text_unpin_from_library_5b3f2e else R.string.text_pin_to_library_7b01e2),
            if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin) { menus.togglePin(item, page, pinned) }
    }
    if (playlist || kind == "smart" || kind == "liked") option(appString(R.string.text_export_as_m3u_5189ed), Icons.Filled.IosShare) { menus.export(item) }

    val sync = LocalPlaylistSync.current
    rememberSyncable(kind, item.id)?.let { own -> option(appString(R.string.copy_sync), Icons.Filled.Sync) { sync?.open(own) } }

    val warning = MaterialTheme.colorScheme.error
    if (kind == "smart") {
        option(appString(R.string.text_edit_rules_83bf03), Icons.Filled.Edit) { menus.editSmart(item.id) }
        option(appString(R.string.text_delete_f6fdbe), Icons.Filled.Delete, warning) { menus.dialog = CollectionDialog.Delete(item, page) }
    }
    if (playlist) {
        tree?.let { folders ->
            folders.folderOf(item.id)?.let { from ->
                option(appString(R.string.playlist_folder_move), Icons.AutoMirrored.Filled.DriveFileMove) { menus.dialog = CollectionDialog.Move(item.id, from.id, folders) }
            }
        }
        val info = data?.info
        val own = info != null && info.editable && info.typeLabel.equals("Playlist", true)
        if (own) option(appString(R.string.text_edit_playlist_1528d5), Icons.Filled.Edit) {
            menus.dialog = CollectionDialog.Edit(item.id, info.title, info.editableDescription.orEmpty())
        }
        if (own || item.inLibrary) option(appString(R.string.text_delete_playlist_b55b18), Icons.Filled.Delete, warning) { menus.dialog = CollectionDialog.Delete(item, page) }
    }
}

@Composable
private fun AutoDownloadItem(menus: CollectionMenus, id: String, connection: CollectionConnection, onDismiss: () -> Unit) {
    val account = connection.account?.takeIf { connection.keepsDownloads && (!connection.offline || menus.repository.isActivePlaylistDownload(id)) } ?: return
    val kept = menus.settings.autoDownloadPlaylists.collectAsState(null).value?.contains(AutoDownloadPlaylist(account, id)) ?: return
    // offline it can only be turned off
    if (!kept && connection.offline) return
    DropdownMenuItem(
        text = { Text(appString(R.string.playlist_auto_download)) },
        leadingIcon = { Checkbox(checked = kept, onCheckedChange = null) },
        modifier = Modifier.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(kept)
        },
        onClick = { onDismiss(); menus.setAutoDownload(account, id, !kept) },
    )
}

// the same page a song's copy link opens: one link copies at once, more are offered by source
@Composable
private fun LinkItems(menus: CollectionMenus, item: CollectionItem, onDismiss: () -> Unit) {
    val sources = LocalSongSources.current ?: return
    var links by remember { mutableStateOf<List<SongLink>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(item.id) {
        val found = tryLoad { menus.repository.collectionLinks(item.kind, item.id) }.onFailure { failed = true }.getOrDefault(emptyList())
        links = found
        found.singleOrNull()?.let { sources.copyLink(it); onDismiss() }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(appString(R.string.song_menu_copy_link_from), style = MaterialTheme.typography.labelMedium, color = quiet,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    val list = links
    when {
        list == null -> Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).size(width = 160.dp, height = 24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        list.isEmpty() -> Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            Text(appString(if (failed) R.string.text_couldn_t_load_8b7b6b else R.string.collection_no_link), style = MaterialTheme.typography.bodyMedium, color = quiet)
        }
        else -> list.forEach { link ->
            DropdownMenuItem(
                text = { Text(link.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(linkIcon(link.type), null) },
                onClick = { sources.copyLink(link); onDismiss() },
            )
        }
    }
}

/** The menu of a held or right-clicked card and what a picked option asks next. They sit at the app's root, as the card may be gone by then. */
@Composable
internal fun CollectionMenuHost(menus: CollectionMenus) {
    // outside it the menu would stay away without a word
    check(LocalCollectionMenus.current === menus) { "The menu host belongs inside what LocalCollectionMenus is provided to" }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.size(0.dp).onGloballyPositioned { origin = it.positionInWindow() }) {
        menus.shown?.let { shown ->
            val size = with(LocalDensity.current) { shown.anchor.size.toDpSize() }
            Box(Modifier.offset { (shown.anchor.topLeft - origin).round() }.wrapContentSize(AbsoluteAlignment.TopLeft, unbounded = true).size(size)) {
                CollectionMenu(shown.item, expanded = true, onOpen = shown.open) { menus.shown = null }
            }
        }
    }
    val close = { menus.dialog = null }
    when (val dialog = menus.dialog) {
        null -> Unit
        is CollectionDialog.Edit -> EditPlaylistDialog(dialog.name, dialog.description, { name, description -> menus.rename(dialog.id, name, description) }, close)
        is CollectionDialog.Delete -> DeletePlaylistDialog(dialog.item.title, close) { menus.delete(dialog.item, dialog.page) }
        is CollectionDialog.Move -> FolderPromptDialog(FolderPrompt.Move(dialog.id, dialog.from), dialog.tree,
            FolderEdits({ _, _ -> false }, { _, _ -> false }, { false }, menus::move), close)
        is CollectionDialog.Offline -> {
            val connection = menus.connection()
            PlaylistOfflineDialog(menus.repository, dialog.kind, dialog.id, dialog.data, connection.account,
                allowDownload = !connection.offline && connection.networkAllowed,
                checkDownloadAllowed = { menus.connection().let { !it.offline && it.networkAllowed } },
                offlineMode = connection.offline, onDismiss = close)
        }
    }
}

@Composable
private fun EditPlaylistDialog(initialName: String, initialDesc: String, onSave: suspend (String, String) -> Boolean, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initialName) }
    var desc by remember { mutableStateOf(initialDesc) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun save() {
        if (name.isBlank() || saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                if (onSave(name.trim(), desc.trim())) onDismiss() else failed = true
            } finally {
                saving = false
            }
        }
    }
    AlertDialog(
        containerColor = solidColors().surfaceContainerHigh,
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(appString(R.string.text_edit_playlist_1528d5), fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                NameField(name, { name = it; failed = false }, appString(R.string.text_name_709a23), ::save, enabled = !saving)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = desc, onValueChange = { desc = it; failed = false }, label = { Text(appString(R.string.text_description_55f8eb)) }, enabled = !saving)
                AnimatedVisibility(failed) {
                    Text(appString(R.string.playlist_update_failed), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::save, enabled = name.isNotBlank() && !saving) {
                Text(appString(if (saving) R.string.playlist_saving else R.string.text_save_efc007))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}
