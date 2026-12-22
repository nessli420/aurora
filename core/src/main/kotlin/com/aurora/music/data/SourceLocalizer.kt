package com.aurora.music.data

import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import java.io.File
import java.net.URI
import java.net.URLEncoder

class SourceLocalizer(
    private val localSession: Session,
    private val downloads: DownloadManager,
    private val preferLocal: () -> Boolean,
    private val priority: () -> List<String>,
    private val isLocalUrl: (String) -> Boolean,
    private val findLocal: (artist: String, title: String, durationSec: Int) -> Song?,
    private val catalogueMatch: () -> CatalogueMatchPrefs = { CatalogueMatchPrefs() },
) {
    // false while a merge leaves the device out, so no song looks for an on-device copy
    @Volatile var deviceLibrary: Boolean = true

    // rewrites only streamUrl/metadata id stays the server's so server features keep working
    fun localize(song: Song): Song {
        if (!preferLocal()) return song
        val alreadyLocal = isLocalUrl(song.streamUrl)
        for (tier in priority()) {
            when (tier) {
                // chapters of different books share their names, so a book never takes a device file by title
                "local" -> if (!alreadyLocal && deviceLibrary && song.spokenPart == null) {
                    findLocal(song.artist, song.title, song.durationSec)?.let { return fromFile(song, it) }
                }
                "downloaded" -> downloads.getByOriginalId(song.id, song.playbackSource?.providerId)
                    ?.let { return fromDownload(song, it.toSong(downloads.fileUri)) }
                "stream" -> return song
            }
        }
        return song
    }

    // for songs loaded or queued a while ago: a download that arrived since plays, and one that was deleted streams
    // from [source] again
    fun withDownload(song: Song, source: MediaBackend? = null, maxBitrate: Int = 0): Song {
        // an id is only unique within its source; a book's id names its server itself
        val provider = song.playbackSource?.providerId
        if (provider == null && song.spokenPart == null) return song
        val account = provider?.let { "${providerNamespace(it)}$MERGE_NAMESPACE_SEP" }.orEmpty()
        val id = song.id.removePrefix(account)
        val saved = downloads.getByOriginalId(song.id, provider) ?: provider?.let { downloads.getByOriginalId(id, it) }
        if (isLocalUrl(song.streamUrl)) {
            val deleted = saved == null && song.playbackSource?.source == RuleSource.DOWNLOAD &&
                runCatching { !File(URI(song.streamUrl)).exists() }.getOrDefault(false)
            // a queue outlives its account, and another server can have a different song under the same id
            val address = when {
                !deleted || provider == null -> ""
                source is MergedBackend -> source.streamUrl(account + id, maxBitrate, maxBitrate <= 0)
                source != null && mergeNamespace(source.session) == providerNamespace(provider) -> source.streamUrl(id, maxBitrate, maxBitrate <= 0)
                else -> ""
            }
            if (address.isBlank()) return song
            // a song without audio of its own is searched by its name, which the id doesn't tell
            val search = if (address.startsWith("aurora-yt://") && !address.startsWith("aurora-yt://video/") && '?' !in address)
                "?q=${URLEncoder.encode("${song.title} ${song.artist}".trim(), "UTF-8")}&dur=${song.durationSec}" else ""
            return song.copy(streamUrl = address + search, playbackSource = song.playbackSource?.copy(source = RuleSource.STREAM))
        }
        if (saved == null || !preferLocal() || "downloaded" !in priority().takeWhile { it != "stream" }) return song
        return fromDownload(song, saved.toSong(downloads.fileUri))
    }

    // carry the file's replaygain + format so loudness/ui match what actually plays
    fun fromFile(song: Song, local: Song): Song = song.copy(
        streamUrl = local.streamUrl,
        artworkUrl = song.artworkUrl.ifBlank { local.artworkUrl },
        replayGainTrack = local.replayGainTrack,
        replayGainAlbum = local.replayGainAlbum,
        suffix = local.suffix,
        bitrateKbps = local.bitrateKbps,
        sampleRateHz = local.sampleRateHz,
        bitDepth = local.bitDepth,
        path = local.path,
        playbackSource = PlaybackSourceIdentity.fromSession(localSession, local.albumId, RuleSource.LOCAL_FILE),
    )

    fun fromDownload(song: Song, local: Song): Song = song.copy(
        streamUrl = local.streamUrl,
        artworkUrl = local.artworkUrl.ifBlank { song.artworkUrl },
        suffix = local.suffix,
        bitrateKbps = local.bitrateKbps,
        sampleRateHz = local.sampleRateHz,
        bitDepth = local.bitDepth,
        playbackSource = local.playbackSource,
    )

    fun mergedBackend(
        session: Session,
        mergeKeys: Set<String>,
        saved: List<Session>,
        local: (deviceFiles: Boolean) -> MediaBackend,
        eligible: (Session) -> Boolean = { true },
        build: (Session) -> MediaBackend?,
        withDevice: Boolean = true,
    ): MergedBackend {
        // empty = all eligible servers MERGE_NONE sentinel = local files only
        val serverSessions = if (mergeKeys == setOf(MERGE_NONE)) emptyList() else (saved + session)
            .filter { eligible(it) && it.type.supportsMergedLibrary && it.type != ServerType.LOCAL }
            .filter { mergeKeys.isEmpty() || it.accountKey() in mergeKeys }
            .distinctBy { it.accountKey() }
            .let { all ->
                // spotify accounts share one web player page, so only one of them takes part
                val spotify = all.filter { it.type == ServerType.SPOTIFY }
                val kept = spotify.firstOrNull { it.accountKey() == session.accountKey() } ?: spotify.firstOrNull()
                all.filter { it.type != ServerType.SPOTIFY || it == kept }
            }
        val others = serverSessions.mapNotNull(build)
        // the device's own playlists always take part; its files only when picked, or when nothing else is left
        val device = withDevice || session.type == ServerType.LOCAL || others.isEmpty()
        deviceLibrary = device
        val sources = listOf(local(device)) + others
        return MergedBackend(sources, session,
            priority = { if (preferLocal()) priority() else listOf("stream", "local", "downloaded") },
            catalogueMatch = catalogueMatch,
            downloads = { song ->
                val title = recordingKey(song.title)
                downloads.downloads.value.values.filter { recordingKey(it.title) == title && File(it.audioPath).isFile }.map { it.toSong(downloads.fileUri) }
            })
    }
}
