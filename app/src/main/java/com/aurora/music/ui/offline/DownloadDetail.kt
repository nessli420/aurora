package com.aurora.music.ui.offline

import com.aurora.music.R
import com.aurora.music.data.DetailData
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.OfflineTrackState
import com.aurora.music.localization.appPlural
import com.aurora.music.localization.appString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** The header and overflow menu share a download request for the same playlist or Liked Songs view. */
internal suspend fun downloadDetail(
    repository: MusicRepository,
    manager: DownloadManager,
    kind: String,
    id: String,
    data: DetailData,
    account: String?,
    allowed: () -> Boolean,
): String = withContext(Dispatchers.IO) {
    val count: Int
    val started: Boolean
    if (kind == "playlist" || kind == "liked") {
        if (!allowed()) return@withContext appString(R.string.playlist_offline_network)
        val checklist = repository.collectionOffline(kind, id, data, account)
        val status = checklist.observe().first()
        count = status.missing.count { it.retryable || it.state == OfflineTrackState.DOWNLOADING }
        if (count == 0 && status.ready < status.total) return@withContext appString(R.string.playlist_offline_none_downloadable)
        started = checklist.downloadMissing(allowed)
    } else {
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
