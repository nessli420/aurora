package com.aurora.music.data

import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.IdentityHashMap

internal data class OfflineBatchKey(val account: String, val kind: String, val id: String) {
    // a downloaded playlist lists its songs, liked songs and the like leave no such list behind
    val loose get() = kind != "playlist"
}

enum class OfflineTrackState { READY, MISSING, DOWNLOADING, FAILED, UNAVAILABLE }

data class OfflineTrack(val song: Song, val state: OfflineTrackState) {
    val retryable get() = state == OfflineTrackState.MISSING || state == OfflineTrackState.FAILED
}

data class PlaylistOfflineStatus(val entries: List<OfflineTrack>, val total: Int, val listingFailed: Boolean, val downloading: Boolean) {
    val ready = entries.count { it.state == OfflineTrackState.READY }
    val missing = entries.filter { it.state != OfflineTrackState.READY }
    val unlisted = (total - entries.size).coerceAtLeast(0)
}

class PlaylistOffline internal constructor(
    private val songs: List<Song>,
    private val total: Int,
    private val listingFailed: Boolean,
    private val manager: DownloadManager,
    private val source: MediaBackend?,
    private val localPlaybackCopy: (Song) -> Song?,
    private val batchKey: OfflineBatchKey,
    private val info: DetailInfo,
    private val online: () -> Boolean,
) {
    private val ids = songs.mapTo(HashSet()) { it.id }

    // Ignore progress ticks and transfers in other playlists. File checks stay off the UI thread.
    fun observe() = flow {
        val localFiles = HashMap<String, Boolean>()
        val downloadedFiles = IdentityHashMap<DownloadedSong, Boolean>()
        fun localAudio(url: String) = localFiles.getOrPut(url) { manager.readableLocalAudio(url) }
        fun savedAudio(entry: DownloadedSong) = downloadedFiles.getOrPut(entry) { entry.hasAudioFile() }
        val transferStates = manager.states.map { states ->
            states.asSequence().filter { it.key in ids }.associate { (id, state) ->
                id to if (state is DownloadState.Downloading) DownloadState.Queued else state
            }
        }.distinctUntilChanged()
        val active = manager.offlineBatches.map { batchKey in it }.distinctUntilChanged()
        combine(manager.downloads, transferStates, active) { _, states, downloading ->
            val distinct = HashMap<Song, OfflineTrackState>()
            val entries = songs.map { song ->
                val state = distinct.getOrPut(song) { classify(song, states[song.id], ::localAudio, ::savedAudio) }
                OfflineTrack(song, state)
            }
            PlaylistOfflineStatus(entries, total.coerceAtLeast(entries.size), listingFailed, downloading)
        }.collect { emit(it) }
    }.flowOn(Dispatchers.IO)

    fun stopDownloading() = manager.stopOfflineBatch(batchKey)

    suspend fun downloadMissing(allowed: () -> Boolean = { true }): Boolean = manager.startOfflineBatch(batchKey) { batch ->
        if (!online() || !allowed()) return@startOfflineBatch false
        if (batchKey.kind == "playlist" && source != null) {
            // Even a partial list must respect other accounts' IDs. Only a complete one can replace the manifest.
            val complete = !listingFailed && songs.size >= total
            if (!manager.prepareOfflinePlaylist(batch, info, songs, source, complete)) return@startOfflineBatch false
        }
        var accepted = true
        val saved = HashSet<String>()
        for (song in songs.distinctBy { it.id }) {
            if (!manager.isCurrentBatch(batch)) break
            if (!online() || !allowed()) return@startOfflineBatch false
            val state = classify(song, manager.states.value[song.id])
            if (state == OfflineTrackState.MISSING || state == OfflineTrackState.FAILED || state == OfflineTrackState.DOWNLOADING) {
                // A deleted local match may still have a working original on its server.
                val original = if (song.playbackSource?.source == RuleSource.LOCAL_FILE && localUrl(song.streamUrl)) {
                    val remote = song.copy(playbackSource = null, streamUrl = "")
                    remote.copy(playbackSource = source?.playbackSourceIdentity(remote))
                } else song
                if (!manager.queueOfflineSong(batch, original)) accepted = false
            } else if (state == OfflineTrackState.READY) savedCopy(song)?.let { saved += it.id }
        }
        if (batchKey.loose) manager.markLoose(saved, true)
        accepted
    }

    private fun localUrl(url: String) = url.startsWith("file:") || url.startsWith("content:")

    private fun routed(song: Song) = source?.playbackSourceIdentity(song.copy(playbackSource = null, streamUrl = ""))

    private fun providerOf(song: Song, routed: PlaybackSourceIdentity? = routed(song)): String? =
        if (song.playbackSource?.source == RuleSource.LOCAL_FILE) routed?.providerId
        else song.playbackSource?.providerId ?: routed?.providerId

    private fun savedCopy(song: Song, provider: String? = providerOf(song)): DownloadedSong? {
        val owner = DownloadOwner(provider, source?.session?.server.orEmpty())
        val saved = provider?.let { manager.getByOriginalId(stripMergeNamespace(song.id), it) } ?: manager.get(song.id)
        return saved?.takeIf {
            owner.matches(DownloadOwner(it.playbackSource?.providerId, it.serverId.orEmpty())) ||
                (song.playbackSource?.source == RuleSource.DOWNLOAD && song.streamUrl == manager.fileUri(it.audioPath))
        }
    }

    private fun classify(
        song: Song,
        transfer: DownloadState?,
        readableLocal: (String) -> Boolean = manager::readableLocalAudio,
        readableSaved: (DownloadedSong) -> Boolean = DownloadedSong::hasAudioFile,
    ): OfflineTrackState {
        val direct = manager.get(song.id)
        val routed = routed(song)
        val provider = providerOf(song, routed)
        val owner = DownloadOwner(provider, source?.session?.server.orEmpty())
        val ownSaved = savedCopy(song, provider)
        if (ownSaved != null && readableSaved(ownSaved))
            return OfflineTrackState.READY
        if (localUrl(song.streamUrl) && song.playbackSource?.source != RuleSource.DOWNLOAD &&
            readableLocal(song.streamUrl)) return OfflineTrackState.READY
        val device = localPlaybackCopy(song)
        if (device?.playbackSource?.source == RuleSource.LOCAL_FILE && readableLocal(device.streamUrl))
            return OfflineTrackState.READY
        if (source == null || song.id.isBlank() || song.isRadio() ||
            direct != null && ownSaved == null && !manager.mayTakeOver(direct, song, owner, byHand = true) ||
            (provider != null && routed?.providerId != null && provider != routed.providerId)) return OfflineTrackState.UNAVAILABLE
        val url = when {
            song.streamUrl.isBlank() || localUrl(song.streamUrl) -> source.streamUrl(song.id, 0, true)
            else -> song.streamUrl
        }
        if (!manager.supportsDownloadUrl(url)) return OfflineTrackState.UNAVAILABLE
        return when (transfer) {
            DownloadState.Queued, is DownloadState.Downloading -> OfflineTrackState.DOWNLOADING
            DownloadState.Failed -> OfflineTrackState.FAILED
            else -> OfflineTrackState.MISSING
        }
    }
}
