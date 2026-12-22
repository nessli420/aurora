package com.aurora.music.viewmodel

import com.aurora.music.data.ALL_LIBRARY_VIEW
import com.aurora.music.data.LibraryViewChoice
import com.aurora.music.data.LibraryWalk
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaylistFolder
import com.aurora.music.data.SpokenShelves
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class LibraryLists(
    val loading: Boolean = true,
    val views: List<LibraryViewChoice> = emptyList(),
    val view: String = ALL_LIBRARY_VIEW,
    val playlists: List<Playlist> = emptyList(),
    // the view's playlist folders, null where its source keeps playlists flat
    val playlistFolders: PlaylistFolder? = null,
    val albums: List<Album> = emptyList(),
    val spoken: SpokenShelves = SpokenShelves(),
    val artists: List<Artist> = emptyList(),
    val songs: List<Song> = emptyList(),
    // where the next page of songs starts, null at the end
    val nextSongs: Int? = null,
    val songsLoadingMore: Boolean = false,
    // songs is what a walk through the library found, not just the pages that were scrolled to
    val walked: Boolean = false,
    val likedSongCount: Int = 0,
    val supportsFolders: Boolean = false,
    // a guest source has no liked songs or playlists of its own
    val signedIn: Boolean = true,
) {
    val hasAlbums: Boolean get() = albums.isNotEmpty() || spoken.audiobooks.isNotEmpty() || spoken.shows.isNotEmpty()
    val isEmpty: Boolean get() = playlists.isEmpty() && !hasAlbums && artists.isEmpty() && songs.isEmpty()

    // a longer list stays until the walk that follows replaces it
    internal fun withFirstSongs(page: List<Song>, size: Int): LibraryLists =
        if (page.isNotEmpty() && songs.size > page.size) this else copy(songs = page, nextSongs = size.takeIf { page.size >= size }, walked = false)

    internal fun withMoreSongs(more: LibraryWalk): LibraryLists {
        if (more.failed) return this
        // servers can repeat songs at page seams, and one that ignores paging repeats them for ever
        val all = (songs + more.songs).distinctBy { it.id }
        return copy(songs = all, nextSongs = more.next.takeIf { all.size > songs.size })
    }

    // a walk that broke off only counts when it got further than the list on screen
    internal fun withWalk(walk: LibraryWalk): LibraryLists =
        if (walk.songs.isEmpty() || walk.failed && walk.songs.size <= songs.size) this
        else copy(songs = walk.songs, nextSongs = walk.next, walked = !walk.failed)
}

// songs that can play now, and a way to the others while the library is still being read
class SongQueue(val songs: List<Song>, val rest: (suspend () -> List<Song>)? = null) {
    // what follows [songs] on another device, null when that is all
    fun others(repository: MusicRepository): Flow<List<Song>>? = rest?.let { rest ->
        flow {
            val have = songs.mapTo(HashSet()) { it.id }
            emit(repository.visible(rest().filter { it.id.isNotEmpty() && it.id !in have }))
        }
    }
}
