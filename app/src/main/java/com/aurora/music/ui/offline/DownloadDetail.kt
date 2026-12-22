package com.aurora.music.ui.offline

import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadRow
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.OfflineTrackState
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

// held says why nothing can be fetched right now
internal fun downloadSong(repository: MusicRepository, manager: DownloadManager, song: Song, held: () -> String?): String {
    if (manager.needsNetwork(song)) held()?.let { return it }
    val already = repository.isDownloaded(song.id)
    val started = manager.downloadSong(song)
    return when {
        already -> appString(R.string.text_already_downloaded_8acc8a)
        !started -> appString(R.string.download_start_failed)
        else -> appString(R.string.text_downloading_7f12a1, song.title)
    }
}

// an unfinished album or playlist says how much of it plays offline
internal fun DownloadRow.offlineDetail(): String = if (saved < total) appString(R.string.playlist_offline_count, saved, total) else subtitle

/** The header and overflow menu share a download request for the same playlist or Liked Songs view. */
internal suspend fun downloadDetail(
    repository: MusicRepository,
    manager: DownloadManager,
    kind: String,
    id: String,
    data: DetailData,
    account: String?,
    held: () -> String?,
): String = withContext(Dispatchers.IO) {
    val count: Int
    val started: Boolean
    if (kind == "playlist" || kind == "liked") {
        held()?.let { return@withContext it }
        val checklist = repository.collectionOffline(kind, id, data, account)
        val status = checklist.observe().first()
        count = status.missing.count { it.retryable || it.state == OfflineTrackState.DOWNLOADING }
        if (count == 0 && status.ready < status.total) return@withContext appString(R.string.playlist_offline_none_downloadable)
        started = checklist.downloadMissing { held() == null }
    } else {
        if (data.tracks.any(manager::needsNetwork)) held()?.let { return@withContext it }
        count = data.tracks.count { !repository.isDownloaded(it.id) }
        started = if (kind == "album") {
            manager.downloadCollection(id, kind, data.info.title, data.info.subtitle, data.info.artUrl, data.tracks)
        } else manager.downloadAll(data.tracks)
    }
    when {
        !started -> appString(R.string.download_start_failed)
        count == 0 -> appString(R.string.text_already_downloaded_8acc8a)
        else -> appString(R.string.downloading_tracks, appPlural(R.plurals.track_count, count))
    }
}
