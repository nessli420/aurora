package com.aurora.music.ui.playlist

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Link
import com.aurora.music.R
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.ServerType
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.screens.player.songMenusFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// more than this is no longer a message to somebody, and soundcloud is asked about each song
private const val MOST_LINKS = 500
private const val ASKED_AT_ONCE = 4

/** Download, Remove Downloads and Copy Link for several songs, each where one of them alone would have it. */
internal fun selectionOffers(repository: MusicRepository, downloads: DownloadManager, scope: CoroutineScope, copy: (String) -> Unit, say: (String) -> Unit): List<SelectionOffer> = listOf(
    SelectionOffer(Icons.Filled.Download, R.string.text_download_a479c9,
        takes = { !repository.isOffline && repository.activeSession?.type != ServerType.LOCAL && !repository.isDownloaded(it.id) }) { songs, _ ->
        scope.launch {
            val started = withContext(Dispatchers.IO) { songs.count(downloads::downloadSong) }
            say(if (started == 0) appString(R.string.download_start_failed) else appString(R.string.downloading_tracks, appPlural(R.plurals.track_count, started)))
        }
    },
    SelectionOffer(Icons.Filled.DownloadDone, R.string.text_remove_downloads_cbe8be, takes = { repository.isDownloaded(it.id) }, asks = true) { songs, _ ->
        scope.launch {
            val removed = withContext(Dispatchers.IO) { repository.removeDownloads(songs.map { it.id }) }
            say(appString(R.string.selection_downloads_removed, removed))
        }
    },
    // the ones from your own server would have to be looked for on another source, one by one
    SelectionOffer(Icons.Filled.Link, R.string.song_menu_copy_link,
        takes = { repository.linksSongs && repository.sourceType(it)?.isCatalogue == true && songMenusFor(it) }) { songs, picked ->
        scope.launch {
            val links = songs.take(MOST_LINKS).chunked(ASKED_AT_ONCE).flatMap { some ->
                coroutineScope { some.map { async { ownLink(repository, it) } }.awaitAll() }
            }.filterNotNull()
            if (links.isNotEmpty()) copy(links.joinToString("\n"))
            say(if (links.isEmpty()) appString(R.string.like_no_match)
                else appString(R.string.selection_links_copied, if (links.size == picked) "$picked" else "${links.size}/$picked"))
        }
    },
)

private suspend fun ownLink(repository: MusicRepository, song: Song): String? =
    try { repository.ownLink(song) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
