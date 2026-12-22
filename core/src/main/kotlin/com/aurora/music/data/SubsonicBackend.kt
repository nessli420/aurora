package com.aurora.music.data

import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.remote.AlbumDto
import com.aurora.music.data.remote.ArtistDto
import com.aurora.music.data.remote.PlaylistDto
import com.aurora.music.data.remote.SongDto
import com.aurora.music.data.remote.Starred2Dto
import com.aurora.music.data.remote.SubsonicEnvelope
import com.aurora.music.util.TrackMatch
import kotlin.math.abs
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.data.remote.SubsonicResponse
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException

class SubsonicBackend(
    private val client: SubsonicClient,
    private val maxBitrateProvider: () -> Int,
    private val localize: (Song) -> Song,
) : MediaBackend {

    override val session: Session get() = client.session

    private val c: SubsonicClient get() = client
    private val playbackCapabilitiesLock = Mutex()
    private var playbackReportSupported: Boolean? = null
    private val starredScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var starredCall: Pair<Long, Deferred<SubsonicEnvelope>>? = null

    // home, likes and counts ask within seconds of each other at launch; share one getStarred2
    private suspend fun starred2(): SubsonicEnvelope {
        val call = synchronized(this) {
            starredCall?.takeIf { (at, call) -> !call.isCancelled && (!call.isCompleted || System.nanoTime() - at < STARRED_REUSE_NS) }
                ?: (System.nanoTime() to starredScope.async { c.api.getStarred2() }).also { starredCall = it }
        }
        return call.second.await()
    }

    private fun SongDto.toModel(): Song {
        val bitrate = maxBitrateProvider()
        val base = Song(
            id = id,
            title = title,
            year = year,
            artist = artist ?: "Unknown Artist",
            album = album ?: "",
            artworkUrl = ArtworkUrls.subsonicCover(coverArt?.takeIf { it.isNotBlank() }?.let { c.coverArtUrl(it) }.orEmpty(),
                artist.orEmpty(), album.orEmpty(), title, duration),
            durationSec = duration,
            liked = starred != null,
            explicit = explicitStatus.equals("explicit", true),
            accentArgb = accentArgbFor(id),
            streamUrl = streamUrl(id, bitrate, bitrate == 0 || bitRate in 1..bitrate),
            albumId = albumId ?: parent ?: "",
            artistId = artistId ?: "",
            suffix = suffix ?: "",
            bitrateKbps = bitRate,
            sampleRateHz = samplingRate,
            bitDepth = bitDepth,
            replayGainTrack = replayGain?.trackGain?.toFloat() ?: 0f,
            replayGainAlbum = replayGain?.albumGain?.toFloat() ?: 0f,
            path = path ?: "",
            genre = genre ?: "",
            playCount = playCount,
            dateAddedSec = com.aurora.music.util.parseIsoEpochSec(created),
            trackNumber = track,
            discNumber = discNumber,
        )
        return localize(base)
    }

    private fun AlbumDto.toModel(): Album = Album(
        id = id,
        title = name,
        artist = displayArtist ?: artist ?: "Unknown Artist",
        artworkUrl = ArtworkUrls.subsonicCover(coverArt?.takeIf { it.isNotBlank() }?.let { c.coverArtUrl(it) }.orEmpty(),
            displayArtist ?: artist.orEmpty(), name),
        year = year,
        songCount = songCount,
        durationSec = duration,
        releaseType = releaseTypes?.firstOrNull { it.isNotBlank() } ?: "",
        playCount = playCount,
    )

    private fun ArtistDto.toModel(): Artist = Artist(
        id = id,
        name = name,
        imageUrl = coverArt?.takeIf { it.isNotBlank() }?.let { c.coverArtUrl(it) }.orEmpty(),
        monthlyListeners = albumCount.toLong(),
    )

    private fun PlaylistDto.toModel(): Playlist = Playlist(
        id = id,
        title = name,
        subtitle = comment?.takeIf { it.isNotBlank() } ?: "$songCount songs",
        coverUrl = coverArt?.takeIf { it.isNotBlank() }?.let { c.coverArtUrl(it) }.orEmpty(),
        songCount = songCount,
        accentArgb = accentArgbFor(id),
    )

    override suspend fun ping(): Boolean =
        runCatching { c.api.ping().response.isOk }.getOrDefault(false)

    private suspend fun albumList(type: String, size: Int = 20, offset: Int = 0): List<Album> = runCatching {
        c.api.getAlbumList2(type, size, offset).response.albumList2?.album?.map { it.toModel() }.orEmpty()
    }.getOrDefault(emptyList())

    override suspend fun home(): HomeData = coroutineScope {
        val newReleases = shelf { albumList("newest", 12) }
        val recent = shelf { albumList("recent", 12) }
        val frequent = shelf { albumList("frequent", 12) }
        val random = shelf { albumList("random", 12) }
        val playlists = shelf { c.api.getPlaylists().response.playlists?.playlist?.map { it.toModel() }.orEmpty() }
        val artists = shelf { c.api.getArtists().response.artists?.index?.flatMap { it.artist }?.take(20)?.map { it.toModel() }.orEmpty() }
        val starred = shelf { starred2().response.starred2?.song?.take(50)?.map { it.toModel() }.orEmpty() }
        HomeData(newReleases.await(), recent.await(), frequent.await(), random.await(), playlists.await(), artists.await(), starred.await())
    }

    override suspend fun allAlbums(): List<Album> = pagedAlbums { offset, size -> albumList("alphabeticalByName", size, offset) }

    override suspend fun allArtists(): List<Artist> = runCatching {
        c.api.getArtists().response.artists?.index?.flatMap { it.artist }?.map { it.toModel() }.orEmpty()
    }.getOrDefault(emptyList())

    override suspend fun allPlaylists(): List<Playlist> = runCatching {
        c.api.getPlaylists().response.playlists?.playlist?.map { it.toModel() }.orEmpty()
    }.getOrDefault(emptyList())

    override suspend fun allSongs(): List<Song> = fetchSongs { c.api.getRandomSongs(200).response.randomSongs?.song }

    // navidrome returns the whole library for an empty search3 query
    override suspend fun librarySongs(limit: Int): List<Song> = songsPage(0, limit)

    // random songs stand in where the server lists nothing for the empty query, not where the request failed
    override suspend fun songsPage(offset: Int, count: Int): List<Song> {
        val page = cataloguePage(offset, count) ?: return emptyList()
        return page.ifEmpty { if (offset == 0) allSongs() else emptyList() }
    }

    // null when the request failed
    private suspend fun cataloguePage(offset: Int, count: Int): List<Song>? = attempt(null) {
        c.api.search3("", artistCount = 0, albumCount = 0, songCount = count, songOffset = offset).response.searchResult3?.song.toSongs()
    }

    private suspend fun fetchSongs(request: suspend () -> List<SongDto>?): List<Song> = attempt(emptyList()) { request().toSongs() }

    private fun List<SongDto>?.toSongs(): List<Song> = orEmpty().filter { it.id.isNotBlank() && !it.isDir }.map { it.toModel() }

    override suspend fun starredSongs(): List<Song> = runCatching {
        starred2().response.starred2?.song?.map { it.toModel() }.orEmpty()
    }.getOrDefault(emptyList())

    // throws when the server didn't answer: nothing at all reads as nothing liked and clears every heart
    private suspend fun starredLibrary(): Starred2Dto {
        val response = starred2().response
        check(response.isOk) { "Subsonic starred items failed (${response.error?.code ?: 0})" }
        return response.starred2 ?: Starred2Dto()
    }

    // a starred artist is a followed one
    override suspend fun followsOnServer(artistId: String) = true
    override suspend fun followedArtists(): List<Artist> = starredLibrary().artist.map { it.toModel() }

    override suspend fun starredCount(): Int = runCatching { starred2().response.starred2?.song?.size ?: 0 }.getOrDefault(0)

    override suspend fun starredIds(): Set<String> = starredLibrary().run { (song.map { it.id } + album.map { it.id } + artist.map { it.id }).toSet() }

    override suspend fun songFor(id: String): Song? =
        runCatching { c.api.getSong(id).response.song?.toModel() }.getOrNull()

    override suspend fun search(query: String): SearchResults = runCatching {
        val r = c.api.search3(query).response.searchResult3
        SearchResults(
            songs = r?.song?.map { it.toModel() }.orEmpty(),
            albums = r?.album?.map { it.toModel() }.orEmpty(),
            artists = r?.artist?.map { it.toModel() }.orEmpty(),
        )
    }.getOrDefault(SearchResults())

    override suspend fun scrobble(id: String) {
        c.api.scrobble(id).response.checkPlaybackSuccess()
    }

    override suspend fun reportPlayback(report: PlaybackReport) {
        if (report.event == PlaybackReportEvent.SCROBBLE) {
            c.api.scrobble(report.song.id, time = report.startedAtMs.coerceAtLeast(0L))
                .response.checkPlaybackSuccess()
            return
        }
        if (supportsPlaybackReport()) {
            try {
                val rate = report.playbackRate.takeIf { it.isFinite() && it > 0f } ?: 1f
                if (report.event == PlaybackReportEvent.START) {
                    c.api.reportPlayback(report.song.id, report.positionMs.coerceAtLeast(0L), "starting", rate)
                        .response.checkPlaybackSuccess()
                }
                val state = when (report.state) {
                    PlaybackReportState.PLAYING -> "playing"
                    PlaybackReportState.STOPPED -> "stopped"
                    PlaybackReportState.PAUSED, PlaybackReportState.BUFFERING -> "paused"
                }
                c.api.reportPlayback(report.song.id, report.positionMs.coerceAtLeast(0L), state, rate)
                    .response.checkPlaybackSuccess()
                return
            } catch (e: HttpException) {
                if (e.code() !in listOf(404, 405, 501)) throw e
                playbackReportSupported = false
            }
        }
        if (report.state == PlaybackReportState.PLAYING) {
            c.api.scrobble(report.song.id, submission = false).response.checkPlaybackSuccess()
        }
    }

    private suspend fun supportsPlaybackReport(): Boolean = playbackCapabilitiesLock.withLock {
        playbackReportSupported?.let { return@withLock it }
        val supported = try {
            val response = c.api.getOpenSubsonicExtensions().response
            if (!response.isOk && response.error?.code in listOf(40, 41, 42, 43, 44, 50)) {
                response.checkPlaybackSuccess()
            }
            response.isOk && response.openSubsonicExtensions.orEmpty().any {
                it.name == "playbackReport" && 1 in it.versions.orEmpty()
            }
        } catch (e: HttpException) {
            if (e.code() !in listOf(404, 405, 501)) throw e
            false
        }
        supported.also { playbackReportSupported = it }
    }

    private fun SubsonicResponse.checkPlaybackSuccess() {
        check(isOk) { "Subsonic playback report failed (${error?.code ?: 0})" }
    }

    override suspend fun matchingSongs(song: Song): List<Song> = c.api.search3(recordingTitle(song.title),
        artistCount = 0, albumCount = 0, songCount = 200).response.searchResult3?.song?.map { it.toModel() }.orEmpty()

    override suspend fun internetRadioStations(): List<RadioStation> {
        val response = try {
            c.api.getInternetRadioStations().response
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        }
        if (!response.isOk) return emptyList()
        val namespace = mergeNamespace(session)
        return response.internetRadioStations?.internetRadioStation.orEmpty().mapNotNull { station ->
            val id = station.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val stream = station.streamUrl?.trim()?.takeIf { it.toHttpUrlOrNull() != null } ?: return@mapNotNull null
            RadioStation(
                uuid = "subsonic:$namespace:$id",
                name = station.name,
                streamUrl = stream,
                homepage = station.homePageUrl,
                faviconUrl = c.coverArtUrl(station.coverArt),
            )
        }.distinctBy { it.uuid }
    }

    override suspend fun radio(seedId: String): List<Song> =
        fetchSongs { c.api.getSimilarSongs2(seedId).response.similarSongs2?.song }
            .ifEmpty { fetchSongs { c.api.getRandomSongs(30).response.randomSongs?.song } }

    override suspend fun autoplayAlternatives(seedIds: List<String>, accepts: (Song) -> Boolean): List<Song> {
        val eligible: (Song) -> Boolean = { it.id !in seedIds && accepts(it) }
        val sample = allSongs().filter(eligible)
        if (sample.isNotEmpty()) return sample
        val seen = HashSet<String>()
        var offset = 0
        while (true) {
            val page = cataloguePage(offset, 200).orEmpty()
            val fresh = page.filter { seen.add(it.id) }
            if (fresh.isEmpty()) return emptyList() // Some servers ignore the offset.
            val playable = fresh.filter(eligible)
            if (playable.isNotEmpty()) return playable.shuffled()
            offset += page.size
        }
    }

    override suspend fun createPlaylist(name: String): Boolean =
        runCatching { c.api.createPlaylist(name).response.isOk }.getOrDefault(false)

    override suspend fun createPlaylistWithId(name: String): String? = try {
        val created = c.api.createPlaylist(name).response
        if (!created.isOk) null else {
            // older servers dont return the created playlist fall back to a lookup. one with songs was there before
            created.playlist?.id?.takeIf { it.isNotBlank() }
                ?: c.api.getPlaylists().response.takeIf { it.isOk }?.playlists?.playlist?.lastOrNull { it.name == name && it.songCount == 0 }?.id
        }
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) { null }

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Boolean =
        runCatching { c.api.updatePlaylist(playlistId, songIdToAdd = trackIds).response.isOk }.getOrDefault(false)

    override suspend fun playlistsForSong(songId: String): List<Playlist> =
        c.api.getPlaylists().response.let { response ->
            check(response.isOk)
            response.playlists?.playlist.orEmpty().filter { it.owner.isNullOrBlank() || it.owner == session.username }
                .map { it.toModel() }
        }

    override suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val response = c.api.getPlaylist(playlistId).response
        if (!response.isOk) return false
        val playlist = response.playlist ?: return false
        val indices = playlist.entry.mapIndexedNotNull { index, song -> index.takeIf { song.id in trackIds } }
        return indices.isEmpty() || c.api.updatePlaylist(playlistId, songIndexToRemove = indices).response.isOk
    }

    override suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean =
        runCatching { c.api.updatePlaylist(id, name, comment).response.isOk }.getOrDefault(false)

    override suspend fun deletePlaylist(id: String): Boolean =
        runCatching { c.api.deletePlaylist(id).response.isOk }.getOrDefault(false)

    override suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean = runCatching {
        val resp = when (kind) {
            "album" -> if (starred) c.api.star(albumId = id) else c.api.unstar(albumId = id)
            "artist" -> if (starred) c.api.star(artistId = id) else c.api.unstar(artistId = id)
            else -> if (starred) c.api.star(id = id) else c.api.unstar(id = id)
        }
        synchronized(this) { starredCall = null }
        resp.response.isOk
    }.getOrDefault(false)

    override suspend fun detail(kind: String, id: String): DetailData? = runCatching {
        when (kind) {
            "album" -> {
                val a = c.api.getAlbum(id).response.album ?: return null
                val songs = distinctAlbumTracks(a.song)
                DetailData(
                    DetailInfo(a.name, albumLine(a.displayArtist ?: a.artist, a.year), a.toModel().artworkUrl, accentArgbFor(a.id), false, songs.size, a.toModel().typeLabel),
                    songs.map { it.toModel() },
                )
            }
            "artist" -> {
                val ar = c.api.getArtist(id).response.artist ?: return null
                val albumModels = ar.album.map { it.toModel() }
                val tracks = coroutineScope {
                    ar.album.take(6).map { alb ->
                        async { runCatching { distinctAlbumTracks(c.api.getAlbum(alb.id).response.album?.song.orEmpty()) }.getOrDefault(emptyList()) }
                    }.awaitAll()
                }.flatten().map { it.toModel() }
                DetailData(
                    DetailInfo(ar.name, "${ar.albumCount} albums · ${ar.album.sumOf { it.songCount }} tracks", ar.coverArt?.takeIf { it.isNotBlank() }?.let { c.coverArtUrl(it) }.orEmpty(), accentArgbFor(ar.id), true, tracks.size, "Artist"),
                    tracks,
                    albumModels,
                )
            }
            "playlist" -> {
                val p = c.api.getPlaylist(id).response.playlist ?: return null
                // the answer holds every song there is; the server's own count can include files it no longer has
                val tracks = p.entry.map { it.toModel() }
                DetailData(
                    DetailInfo(p.name, "${tracks.size} songs", p.toModel().coverUrl, accentArgbFor(p.id), false, tracks.size, "Playlist",
                        editableDescription = p.comment.orEmpty(), description = p.comment.orEmpty()),
                    tracks,
                )
            }
            "liked" -> {
                val songs = starred2().response.starred2?.song?.map { it.toModel() }.orEmpty()
                DetailData(
                    DetailInfo("Liked Songs", "${songs.size} songs you love", "", accentArgbFor("liked"), false, songs.size, "Liked"),
                    songs,
                )
            }
            else -> null
        }
    }.onFailure { AppLog.e("AuroraDetail", "subsonic detail($kind,$id) failed", it) }.getOrNull()

    override val supportsFolders: Boolean get() = true

    override suspend fun browseFolder(folderId: String): FolderContent? = runCatching {
        when {
            folderId.isBlank() -> {
                val mfs = c.api.getMusicFolders().response.musicFolders?.musicFolder.orEmpty()
                when {
                    mfs.size <= 1 -> indexLevel(mfs.firstOrNull()?.id, "Folders")
                    else -> FolderContent("", "Folders", mfs.map { FolderNode("mf:${it.id}", it.name ?: "Folder") })
                }
            }
            folderId.startsWith("mf:") -> indexLevel(folderId.removePrefix("mf:"), "Folders")
            else -> {
                val d = c.api.getMusicDirectory(folderId).response.directory ?: return@runCatching null
                FolderContent(
                    id = folderId,
                    title = d.name,
                    folders = d.child.filter { it.isDir }.map { FolderNode(it.id, it.title) },
                    songs = d.child.filter { !it.isDir }.map { it.toModel() },
                )
            }
        }
    }.onFailure { AppLog.e("AuroraFolders", "subsonic browseFolder($folderId) failed", it) }.getOrNull()

    private suspend fun indexLevel(musicFolderId: String?, title: String): FolderContent {
        val idx = c.api.getIndexes(musicFolderId).response.indexes
        return FolderContent(
            id = musicFolderId?.let { "mf:$it" } ?: "",
            title = title,
            folders = idx?.index.orEmpty().flatMap { it.artist }.map { FolderNode(it.id, it.name) },
            songs = idx?.child.orEmpty().filter { !it.isDir }.map { it.toModel() },
        )
    }

    override suspend fun serverLyrics(song: Song): Lyrics? {
        val list = runCatching {
            c.api.getLyricsBySongId(song.id).response.lyricsList?.structuredLyrics
        }.getOrNull().orEmpty().filter { it.line.isNotEmpty() }
        val best = list.firstOrNull { it.synced } ?: list.firstOrNull() ?: return null
        // the server leaves the shift to the player, and a positive one means sooner
        val offset = best.offset?.takeIf { best.synced } ?: 0L
        val lines = best.line.map { LyricsRepository.timedLine(it.start ?: 0L, it.value.orEmpty()).sooner(offset) }
        return Lyrics(lines, best.synced, "Server")
    }

    // the server sends the file's offset next to the untouched times; a positive one means the lines come sooner
    private fun LyricLine.sooner(ms: Long): LyricLine {
        fun at(time: Long) = if (time < 0) time else (time - ms).coerceAtLeast(0L)
        return if (ms == 0L) this else copy(timeSec = (at(startMs) / 1000).toInt(), startMs = at(startMs),
            words = words.map { it.copy(startMs = at(it.startMs), endMs = at(it.endMs)) })
    }

    override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean): String =
        c.streamUrl(songId, maxBitrate, if (lossless) "raw" else null)

    override fun refreshed(song: Song): Song = streamedAt(song, maxBitrateProvider())

    override fun coverArtUrl(id: String, size: Int): String = c.coverArtUrl(id, size)
}

// navidrome files two copies of one release under one album; only the liked or best-quality copy of each track stays
internal fun distinctAlbumTracks(songs: List<SongDto>): List<SongDto> {
    val kept = ArrayList<SongDto>(songs.size)
    for (song in songs) {
        val at = kept.indexOfFirst {
            it.discNumber == song.discNumber && it.track == song.track && abs(it.duration - song.duration) <= 2 &&
                TrackMatch.key(it.artist.orEmpty(), it.title) == TrackMatch.key(song.artist.orEmpty(), song.title)
        }
        if (at < 0) kept += song else if (rank(song) > rank(kept[at])) kept[at] = song
    }
    return kept
}

private fun rank(song: SongDto): Long =
    (if (song.starred != null) 1L shl 60 else 0L) + song.bitDepth.toLong().shl(40) + song.samplingRate.toLong().shl(16) + song.bitRate

private const val STARRED_REUSE_NS = 10_000_000_000L
