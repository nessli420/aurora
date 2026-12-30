package com.aurora.music.ui.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.Follows
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.Pin
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.QueueOrigin
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.data.albumArtist
import com.aurora.music.data.albumArtistId
import com.aurora.music.data.ratingSubject
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.ui.playing.DetailPlayback
import com.aurora.music.ui.playlist.CoverChange
import com.aurora.music.ui.playlist.EditProblem
import com.aurora.music.ui.playlist.PlaylistDetails
import com.aurora.music.ui.rating.canBeRated
import com.aurora.music.util.tryLoad
import com.aurora.music.viewmodel.SongTaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

/** An album, playlist or anything else with a page of its own, as the card or row that stands for it knows it. */
@Immutable
data class CollectionItem(
    val kind: String,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val artUrl: String = "",
    // listed in the library, so it can be taken out of it without knowing who made it
    val inLibrary: Boolean = false,
    // what an album is rated as; null when only its page knows who made it
    val rated: RatingSubject? = null,
)

fun Album.asCollection() = CollectionItem("album", id, title, artist, artworkUrl, rated = ratingSubject())
fun Playlist.asCollection(kind: String = "playlist") = CollectionItem(kind, id, title, subtitle, coverUrl)

/** What the item's own page already loaded and does on its own; the menu asks for it itself anywhere else. */
internal class CollectionPage(
    val data: DetailData,
    val tracks: List<Song>,
    val playback: DetailPlayback,
    val leave: () -> Unit,
)

/** The account and connection the menu is opened under. */
@Immutable
data class CollectionConnection(
    val server: String,
    val account: String?,
    val offline: Boolean,
    val keepsDownloads: Boolean,
    val networkAllowed: Boolean = true,
    val pins: List<Pin> = emptyList(),
)

/** A menu opened by holding or right-clicking, at the spot in the window it belongs to. */
internal class ShownCollectionMenu(val item: CollectionItem, val anchor: Rect, val open: (String, String) -> Unit)

internal sealed interface CollectionDialog {
    class Edit(val playlist: PlaylistDetails) : CollectionDialog
    class Offline(val kind: String, val id: String, val data: DetailData) : CollectionDialog
    class Move(val id: String, val from: String, val tree: PlaylistFolder) : CollectionDialog
    class Delete(val item: CollectionItem, val page: CollectionPage?) : CollectionDialog
}

/** The one menu of albums, playlists and the like, behind the three dots of their page, the library and home. The app supplies what differs. */
class CollectionMenus(
    val repository: MusicRepository,
    val settings: SettingsStore,
    val follows: Follows,
    private val scope: CoroutineScope,
    private val taps: SongTaps,
    val connection: () -> CollectionConnection,
    val likedIds: @Composable () -> Set<String>,
    private val play: (kind: String, id: String, songs: List<Song>, total: Int, shuffle: Boolean) -> Unit,
    private val addToQueue: (List<Song>) -> Unit,
    val toggleLike: (id: String, kind: String) -> Unit,
    val open: (kind: String, id: String) -> Unit,
    val editSmart: (String) -> Unit,
    private val save: suspend (title: String, text: String) -> Unit,
    private val message: (String) -> Unit,
) {
    internal var dialog by mutableStateOf<CollectionDialog?>(null)
    internal var shown by mutableStateOf<ShownCollectionMenu?>(null)
    private val deletions = MutableSharedFlow<CollectionItem>()
    /** What was just deleted from a menu, for a page beside the library that still shows it. */
    val deleted: SharedFlow<CollectionItem> = deletions

    /** [anchor] is in window coordinates; an empty one is the pointer. */
    fun show(item: CollectionItem, anchor: Rect, onOpen: ((String, String) -> Unit)? = null) {
        shown = ShownCollectionMenu(item, anchor, onOpen ?: open)
    }

    // the menu closes as an option is picked, so a failed change says so by itself; songs that don't load are up to [taps]
    private fun change(failure: Int, work: suspend () -> Unit) {
        scope.launch { tryLoad(work).onFailure { message(appString(failure)) } }
    }

    private suspend fun load(item: CollectionItem): DetailData = repository.detail(item.kind, item.id) ?: throw IOException()

    // the order picked on the page goes for the whole collection wherever its menu is opened
    private suspend fun sort(item: CollectionItem): TrackSortOrder? =
        settings.trackSorts.first()[QueueOrigin.of(item.kind, item.id)]?.takeUnless { it.isDefault }

    internal fun play(item: CollectionItem, shuffle: Boolean) = taps.play({
        val data = load(item)
        val sort = sort(item)
        // sorting needs every song at once; otherwise the queue fills itself past the first page
        val songs = sort?.apply(repository.queueTracks(item.kind, item.id, data)) ?: data.tracks
        songs to if (sort != null) songs.size else data.info.songCount
    }) { (songs, total) -> if (songs.isNotEmpty()) play(item.kind, item.id, songs, total, shuffle) }

    internal fun queue(item: CollectionItem, page: CollectionPage?) = taps.load {
        val songs = repository.queueTracks(item.kind, item.id, page?.data).let { sort(item)?.apply(it) ?: it }
        if (songs.isEmpty()) return@load
        addToQueue(songs)
        message(appString(R.string.text_added_to_queue_88e96c, appPlural(R.plurals.track_count, songs.size)))
    }

    internal fun startRadio(item: CollectionItem, page: CollectionPage?, start: (Song) -> Unit) = taps.load {
        (page?.tracks ?: load(item).tracks).firstOrNull()?.let(start)
    }

    internal fun openArtist(item: CollectionItem, page: CollectionPage?, open: (String, String) -> Unit) = taps.load {
        val artist = (page?.data ?: load(item)).artistId()
        if (artist == null) message(appString(R.string.collection_no_artist)) else open("artist", artist)
    }

    internal fun openOffline(item: CollectionItem, page: CollectionPage?) = taps.load {
        dialog = CollectionDialog.Offline(item.kind, item.id, page?.data ?: load(item))
    }

    internal fun setAutoDownload(account: String, id: String, enabled: Boolean) = taps.load { settings.setPlaylistAutoDownload(account, id, enabled) }

    internal fun toggleFollow(item: CollectionItem) = follows.toggle(Artist(item.id, item.title, item.artUrl, 0))

    internal fun togglePin(item: CollectionItem, page: CollectionPage?, pinned: Boolean) = taps.load {
        // a pin keeps the page's own words, which a card may have shortened
        val data = page?.data ?: if (pinned) null
            else tryLoad { load(item) }.getOrNull()
        val info = data?.info
        // a cover of the listener's own is looked up as the pin shows, its file goes with the next one
        val own = item.kind == "playlist" && repository.ownCover(item.id) != null
        settings.togglePin(Pin(id = item.id, kind = item.kind, title = info?.title ?: item.title, subtitle = info?.subtitle ?: item.subtitle,
            coverUrl = if (own) data?.tracks?.firstOrNull()?.artworkUrl.orEmpty() else info?.artUrl ?: item.artUrl, serverId = connection().server))
    }

    internal fun export(item: CollectionItem) = taps.load {
        val text = repository.exportPlaylist(item.kind, item.id)
        if (text == null) message(appString(R.string.text_nothing_to_export_7faf33)) else save(item.title, text)
    }

    internal fun delete(item: CollectionItem, page: CollectionPage?) = change(R.string.playlist_delete_failed) {
        if (item.kind == "smart") settings.deleteSmartPlaylist(item.id)
        else check(repository.deletePlaylist(item.id))
        page?.leave?.invoke()
        deletions.emit(item)
    }

    internal suspend fun edit(was: PlaylistDetails, name: String, description: String, cover: CoverChange?): EditProblem? {
        val words = name to description
        if (words != was.saved) {
            if (!tryLoad { repository.updatePlaylist(was.id, name, description) }.getOrDefault(false)) return EditProblem.DETAILS
            was.saved = words
        }
        if (cover != null && !tryLoad { repository.setPlaylistCover(was.id, cover.image) }.getOrDefault(false)) return EditProblem.COVER
        return null
    }

    internal suspend fun move(id: String, folder: String): Boolean =
        tryLoad { repository.movePlaylistToFolder(id, folder) }.getOrDefault(false)
}

/** null while the album has no artist page to go to, as when several artists share it */
internal fun DetailData.artistId(): String? = albumArtistId(info.subtitle.substringBefore(" • "), tracks)

/** null for a book or a show, which only their songs tell from an album */
internal fun DetailData.ratingSubject(): RatingSubject? = tracks.firstOrNull()?.takeIf { it.canBeRated() }
    ?.let { RatingSubject(RatingKind.ALBUM, info.title, albumArtist(), mbid = info.mbid, partId = info.releaseMbid, itemId = it.albumId) }

val LocalCollectionMenus = staticCompositionLocalOf<CollectionMenus?> { null }
