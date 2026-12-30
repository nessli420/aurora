package com.aurora.music.data

import com.aurora.music.data.remote.AddTracksBody
import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.data.remote.ChangeDetailsBody
import com.aurora.music.data.remote.CreatePlaylistBody
import com.aurora.music.data.remote.RemoveTracksBody
import com.aurora.music.data.remote.SpAlbum
import com.aurora.music.data.remote.SpAlbumRef
import com.aurora.music.data.remote.SpArtist
import com.aurora.music.data.remote.SpFullPlaylist
import com.aurora.music.data.remote.SpPlaylist
import com.aurora.music.data.remote.SpTrack
import com.aurora.music.data.remote.SpotifyApi
import com.aurora.music.data.remote.SpotifyClient
import com.aurora.music.data.remote.TrackUri
import com.aurora.music.data.remote.array
import com.aurora.music.data.remote.obj
import com.aurora.music.data.remote.string
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.aurora.music.util.accentArgbFor
import com.aurora.music.data.remote.SpPlaylistItem
import com.aurora.music.data.remote.SpSavedAlbum
import com.aurora.music.data.remote.SpSavedTrack
import com.aurora.music.data.remote.SpPaging
import com.google.gson.JsonParser
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import okhttp3.Request
import retrofit2.HttpException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

// stream urls are sentinel aurora-yt:// uris resolved to a youtube stream at play time
class SpotifyBackend internal constructor(
    override val session: Session,
    private val api: SpotifyApi,
    private val maxBitrateProvider: () -> Int,
    private val localize: (Song) -> Song,
) : MediaBackend {

    constructor(c: SpotifyClient, maxBitrateProvider: () -> Int, localize: (Song) -> Song) :
        this(c.session, c.api, maxBitrateProvider, localize)

    // invalidated on like/unlike
    @Volatile private var likedCache: List<Song>? = null

    // no-auth client for scraping the public embed page when the web api forbids non-owned playlists
    private val embedHttp get() = AuroraHttp.base

    // iso country required by several endpoints; none or wrong yields empty results
    @Volatile private var marketCache: String? = null
    private suspend fun market(): String {
        marketCache?.let { return it }
        val m = runCatching { api.me().country }.getOrNull()?.takeIf { it.isNotBlank() } ?: "US"
        marketCache = m
        return m
    }

    // paginated album tracks carry no album object so cache header art/name for the cover
    private val albumMeta = ConcurrentHashMap<String, Pair<String, String>>() // albumId -> (artUrl, name)
    private val playlistOffsets = ConcurrentHashMap<Pair<String, Int>, Int>()

    private data class PlaylistPage(val songs: List<Song>, val rows: Int, val total: Int) {
        init { check(total >= rows) { "Inconsistent playlist count." } }
    }

    // fallback for non-owned playlists whose tracks the api 403s for new apps; embed has no per-track art
    private suspend fun fetchEmbedTracks(id: String, total: Int): PlaylistPage = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/$id")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .build()
        val html = embedHttp.newCall(req).execute().use { check(it.isSuccessful); requireNotNull(it.body).string() }
        val script = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: error("Missing embedded playlist.")
        val entity = JsonParser.parseString(script).asJsonObject.getAsJsonObject("props").getAsJsonObject("pageProps")
            .getAsJsonObject("state").getAsJsonObject("data").getAsJsonObject("entity")
        val cover = entity.obj("coverArt").array("sources").firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject?.string("url").orEmpty()
        val plName = entity.string("name").ifBlank { entity.string("title") }
        val list = requireNotNull(entity.getAsJsonArray("trackList")) { "Missing embedded playlist entries." }
        val songs = list.mapNotNull { item ->
            val t = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val uri = t.string("uri")
            if (!uri.startsWith("spotify:track:")) return@mapNotNull null
            val tid = uri.substringAfterLast(":")
            val title = t.string("title")
            val artist = t.string("subtitle").ifBlank { "Unknown Artist" }
            val durSec = ((t.get("duration")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asNumber.toLong() }.getOrNull() } ?: 0L) / 1000).toInt()
            if (title.isBlank()) return@mapNotNull null
            localize(Song(
                id = tid, title = title, artist = artist, album = plName, artworkUrl = cover,
                durationSec = durSec, accentArgb = accentArgbFor(tid), streamUrl = sentinel(tid, title, artist, durSec),
            ))
        }
        PlaylistPage(songs, list.size(), total)
    }

    private suspend fun playlistPage(id: String, offset: Int, header: SpFullPlaylist? = null): PlaylistPage {
        val page = try {
            api.playlistItems(id, offset, PAGE)
        } catch (e: HttpException) {
            if (e.code() != 403 || offset != 0) throw e
            val playlist = header ?: api.playlist(id)
            val total = requireNotNull((playlist.items ?: playlist.tracks)?.total) { "Missing playlist count." }
            return fetchEmbedTracks(id, total)
        }
        val items = requireNotNull(page.items) { "Missing playlist entries." }
        val songs = items.mapNotNull { entry ->
            (entry?.item ?: entry?.track)?.takeIf {
                !it.id.isNullOrBlank() && it.isPlayable != false && (it.type == null || it.type == "track")
            }?.toSong()
        }
        return PlaylistPage(songs, items.size, requireNotNull(page.total) { "Missing playlist count." })
    }

    private fun rememberPlaylistOffset(id: String, displayed: Int, consumed: Int) {
        if (playlistOffsets.size > 1024) playlistOffsets.clear()
        playlistOffsets[id to displayed] = consumed
    }

    private suspend fun nextPlaylistSongs(id: String, displayed: Int): List<Song> {
        var offset = playlistOffsets[id to displayed] ?: displayed
        do {
            val page = playlistPage(id, offset)
            offset += page.rows
            if (page.songs.isNotEmpty() || page.rows == 0 || offset >= page.total) {
                rememberPlaylistOffset(id, displayed + page.songs.size, offset)
                return page.songs
            }
        } while (true)
    }

    // sequential with delay + cap; bursting thousands of saved tracks trips spotify 429 and breaks the session
    private suspend fun loadAllLiked(into: MutableList<Song>): Boolean {
        var offset = 0
        var failures = 0
        while (offset < LIKED_CAP) {
            val page = attempt(null) { api.savedTracks(limit = PAGE, offset = offset) }
            if (page == null) {
                if (++failures > 3) return false
                delay(pageRetryPause(failures))
                continue
            }
            failures = 0
            val items = page.items.orEmpty()
            into += items.mapNotNull { it.track?.toSong() }
            if (page.next == null || items.isEmpty()) break
            offset += PAGE
            delay(150)
        }
        return true
    }

    private companion object {
        const val LIKED_CAP = 10000
        const val LIKED_BUDGET_MS = 80_000L
        const val LIBRARY_CAP = 5000
        const val PAGE = 50
        const val CHANGE_LIMIT = 100
    }


    private fun img(list: List<com.aurora.music.data.remote.SpImage>?): String = list?.firstOrNull()?.url ?: ""

    private fun formatCount(n: Long): String = when {
        n >= 1_000_000 -> "%.1f".format(n / 1_000_000.0).removeSuffix(".0") + "M"
        n >= 1_000 -> "%.1f".format(n / 1_000.0).removeSuffix(".0") + "K"
        else -> n.toString()
    }

    private fun sentinel(id: String, title: String, artist: String, durSec: Int): String {
        if (id.isBlank()) return ""
        val q = URLEncoder.encode("$title $artist".trim(), "UTF-8")
        return "aurora-yt://$id?q=$q&dur=$durSec"
    }

    private fun SpTrack.toSong(fallbackArt: String = "", fallbackAlbum: String = "", fallbackAlbumId: String = ""): Song {
        val artistName = artists?.mapNotNull { it.name }?.joinToString(", ")?.ifBlank { null } ?: "Unknown Artist"
        val art = img(album?.images).ifBlank { fallbackArt }
        val durSec = (durationMs / 1000).toInt()
        val sid = id ?: ""
        val song = Song(
            id = sid,
            title = name ?: "",
            artist = artistName,
            album = album?.name ?: fallbackAlbum,
            artworkUrl = art,
            durationSec = durSec,
            explicit = explicit,
            accentArgb = accentArgbFor(sid),
            streamUrl = sentinel(sid, name ?: "", artistName, durSec),
            albumId = album?.id ?: fallbackAlbumId,
            artistId = artists?.firstOrNull()?.id ?: "",
            // spotify tracks carry no personal added-at timestamp; release date is the best proxy available
            dateAddedSec = com.aurora.music.util.parseReleaseDateEpochSec(album?.releaseDate),
            year = album?.releaseDate?.take(4)?.toIntOrNull() ?: 0,
        )
        return localize(song)
    }

    // spotify tags eps as "single" so track count disambiguates
    private fun spReleaseType(albumType: String?, totalTracks: Int): String = when {
        albumType == null -> ""
        albumType.equals("single", true) -> if (totalTracks >= 4) "ep" else "single"
        else -> albumType.lowercase()
    }

    private fun SpAlbumRef.toAlbum() = Album(
        id = id ?: "",
        title = name ?: "",
        artist = artists?.mapNotNull { it.name }?.joinToString(", ") ?: "",
        artworkUrl = img(images),
        year = releaseDate?.take(4)?.toIntOrNull() ?: 0,
        songCount = totalTracks,
        releaseType = spReleaseType(albumType, totalTracks),
    )

    private fun SpAlbum.toAlbum() = Album(
        id = id ?: "",
        title = name ?: "",
        artist = artists?.mapNotNull { it.name }?.joinToString(", ") ?: "",
        artworkUrl = img(images),
        year = releaseDate?.take(4)?.toIntOrNull() ?: 0,
        songCount = totalTracks,
        releaseType = spReleaseType(albumType, totalTracks),
    )

    private fun SpArtist.toArtist() = Artist(
        id = id ?: "",
        name = name ?: "",
        imageUrl = img(images),
        monthlyListeners = followers?.total ?: 0,
    )

    private fun SpPlaylist.toPlaylist() = Playlist(
        id = id ?: "",
        title = name ?: "",
        subtitle = owner?.displayName?.let { "by $it" } ?: (description ?: ""),
        coverUrl = img(images),
        songCount = items?.total ?: tracks?.total ?: 0,
        accentArgb = accentArgbFor(id ?: ""),
    )

    override suspend fun ping(): Boolean = runCatching { api.me(); true }.getOrDefault(false)

    override suspend fun home(): HomeData = coroutineScope {
        val newRel = async { runCatching { api.newReleases().albums?.items?.map { it.toAlbum() } }.getOrNull().orEmpty() }
        val recent = async {
            runCatching {
                api.recentlyPlayed().items?.mapNotNull { it.track?.album }?.distinctBy { it.id }?.map { it.toAlbum() }
            }.getOrNull().orEmpty()
        }
        val top = async {
            runCatching { api.topTracks(limit = 30).items?.mapNotNull { it.album }?.distinctBy { it.id }?.map { it.toAlbum() } }.getOrNull().orEmpty()
        }
        val playlists = async { runCatching { api.myPlaylists().items?.map { it.toPlaylist() } }.getOrNull().orEmpty() }
        val artists = async {
            runCatching { api.followedArtists().artists?.items?.map { it.toArtist() } }.getOrNull()?.ifEmpty { null }
                ?: runCatching { api.topArtists().items?.map { it.toArtist() } }.getOrNull().orEmpty()
        }
        val starred = async { runCatching { api.savedTracks(limit = 30).items?.mapNotNull { it.track?.toSong() } }.getOrNull().orEmpty() }
        HomeData(
            newReleases = newRel.await(),
            recentlyPlayed = recent.await(),
            mostPlayed = top.await(),
            playlists = playlists.await(),
            artists = artists.await(),
            starred = starred.await(),
        )
    }

    // the api hands out fifty at a time; a page that fails ends the list there instead of emptying it
    private suspend fun <T> allPages(load: suspend (loaded: List<T>) -> SpPaging<T>?): List<T> {
        val out = ArrayList<T>()
        while (out.size < LIBRARY_CAP) {
            val page = attempt(null) { load(out) } ?: break
            val items = page.items.orEmpty()
            out += items
            if (page.next == null || items.isEmpty()) break
            delay(120)
        }
        return out
    }

    override suspend fun allAlbums(): List<Album> =
        allPages<SpSavedAlbum> { api.savedAlbums(offset = it.size) }.mapNotNull { it.album?.toAlbum() }

    override suspend fun allArtists(): List<Artist> =
        allPages<SpArtist> { api.followedArtists(after = it.lastOrNull()?.id).artists }.map { it.toArtist() }

    override suspend fun allPlaylists(): List<Playlist> =
        allPages<SpPlaylist> { api.myPlaylists(offset = it.size) }.map { it.toPlaylist() }

    // fast preview of liked tracks; full list lives in liked songs
    override suspend fun allSongs(): List<Song> = runCatching {
        val a = api.savedTracks(limit = 50, offset = 0).items.orEmpty()
        val b = runCatching { api.savedTracks(limit = 50, offset = 50).items }.getOrNull().orEmpty()
        (a + b).mapNotNull { it.track?.toSong() }
    }.getOrDefault(emptyList())

    // saved tracks are spotify's closest thing to a song library; api pages max 50 at a time
    override suspend fun songsPage(offset: Int, count: Int): List<Song> = runCatching {
        val out = ArrayList<Song>()
        var off = offset
        while (out.size < count) {
            val limit = minOf(PAGE, count - out.size)
            val items = api.savedTracks(limit = limit, offset = off).items.orEmpty()
            if (items.isEmpty()) break
            out += items.mapNotNull { it.track?.toSong() }
            if (items.size < limit) break
            off += items.size
            delay(120)
        }
        out
    }.getOrDefault(emptyList())

    override suspend fun starredSongs(): List<Song> {
        likedCache?.let { return it }
        val all = ArrayList<Song>()
        // most callers give up after 90 s, and what came in by then is worth more than nothing
        val whole = withTimeoutOrNull(LIKED_BUDGET_MS) { loadAllLiked(all) } == true
        if (whole && all.isNotEmpty()) likedCache = all
        return all
    }

    override suspend fun starredCount(): Int = runCatching { api.savedTracks(limit = 1).total }.getOrDefault(0)

    override suspend fun starredIds(): Set<String> = coroutineScope {
        val tracks = async { runCatching { api.savedTracks(limit = 50).items?.mapNotNull { it.track?.id } }.getOrNull().orEmpty() }
        val albums = async { allAlbums().map { it.id } }
        val artists = async { allArtists().map { it.id } }
        (tracks.await() + albums.await() + artists.await()).toSet()
    }

    override suspend fun songFor(id: String): Song? = runCatching { api.track(id).toSong() }.getOrNull()

    override suspend fun likedSongIds(ids: List<String>): Set<String> {
        val clean = ids.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (chunk in clean.chunked(50)) {
            val res = runCatching { api.tracksContains(chunk.joinToString(",")) }.getOrNull() ?: continue
            chunk.forEachIndexed { i, id -> if (res.getOrNull(i) == true) out += id }
        }
        return out
    }

    override suspend fun profileImageUrl(): String =
        runCatching { api.me().images?.firstOrNull()?.url }.getOrNull().orEmpty()

    override suspend fun search(query: String): SearchResults {
        val q = query.trim()
        if (q.isBlank()) return SearchResults()
        return runCatching {
            val r = api.search(q, market = market())
            val res = SearchResults(
                songs = r.tracks?.items?.mapNotNull { it?.takeIf { t -> t.id != null }?.toSong() }.orEmpty(),
                albums = r.albums?.items?.mapNotNull { it?.takeIf { a -> a.id != null }?.toAlbum() }.orEmpty(),
                artists = r.artists?.items?.mapNotNull { it?.takeIf { a -> a.id != null }?.toArtist() }.orEmpty(),
                playlists = r.playlists?.items?.mapNotNull { it?.takeIf { p -> p.id != null }?.toPlaylist() }.orEmpty(),
            )
            AppLog.d("SpotifyBE", "search ${AppLog.name(q)} → songs=${res.songs.size} albums=${res.albums.size} artists=${res.artists.size} playlists=${res.playlists.size}")
            res
        }.getOrElse {
            AppLog.d("SpotifyBE", "search ${AppLog.name(q)} failed: ${it.message}")
            SearchResults()
        }
    }

    override suspend fun scrobble(id: String) { /* last.fm handles scrobbles */ }

    override suspend fun radio(seedId: String): List<Song> =
        runCatching { api.recommendations(seedTracks = seedId).tracks?.map { it.toSong() } }.getOrNull().orEmpty()

    override suspend fun detail(kind: String, id: String): DetailData? = runCatching {
        when (kind) {
            "album" -> {
                val a = api.album(id)
                val art = img(a.images)
                albumMeta[id] = art to (a.name ?: "")
                val tracks = a.tracks?.items?.map { it.toSong(art, a.name ?: "", a.id ?: "") }.orEmpty()
                val total = a.tracks?.total?.takeIf { it > 0 } ?: a.totalTracks.takeIf { it > 0 } ?: tracks.size
                DetailData(
                    info = DetailInfo(a.name ?: "", a.artists?.mapNotNull { it.name }?.joinToString(", ") ?: "", art, accentArgbFor(id), false, total, a.toAlbum().typeLabel),
                    tracks = tracks,
                )
            }
            "artist" -> {
                val ar = api.artist(id)
                val mkt = market()
                val top = runCatching { api.artistTopTracks(id, mkt).tracks?.map { it.toSong() } }.getOrNull().orEmpty()
                val albums = runCatching { api.artistAlbums(id).items?.map { it.toAlbum() } }.getOrNull().orEmpty()
                AppLog.d("SpotifyBE", "artist ${AppLog.name("$id, ${ar.name}")} market=$mkt → top=${top.size} albums=${albums.size}")
                val followers = ar.followers?.total ?: 0
                val sub = if (followers > 0) "${formatCount(followers)} followers" else "Artist"
                DetailData(
                    info = DetailInfo(ar.name ?: "", sub, img(ar.images), accentArgbFor(id), true, top.size, "Artist"),
                    tracks = top,
                    albums = albums,
                )
            }
            "playlist" -> {
                val header = api.playlist(id)
                val sub = header.owner?.displayName?.let { "by $it" } ?: ""
                val owned = header.owner?.id?.let { it == session.userId } ?: true
                val page = playlistPage(id, 0, header)
                rememberPlaylistOffset(id, page.songs.size, page.rows)
                val count = if (page.rows == page.total) page.songs.size else page.total
                DetailData(
                    info = DetailInfo(header.name ?: "Playlist", sub, img(header.images), accentArgbFor(id), false, count, "Playlist",
                        editableDescription = header.description.orEmpty(), description = header.description.orEmpty(), editable = owned),
                    tracks = page.songs,
                )
            }
            "liked" -> {
                val page = api.savedTracks(limit = PAGE, offset = 0)
                val tracks = page.items?.mapNotNull { it.track?.toSong() }.orEmpty()
                DetailData(
                    info = DetailInfo("Liked Songs", "${page.total} songs", "", accentArgbFor("liked"), false, page.total, "Liked"),
                    tracks = tracks,
                )
            }
            else -> null
        }
    }.getOrNull()

    override suspend fun collectionTracks(kind: String, id: String): List<Song> {
        if (kind == "playlist") {
            val songs = ArrayList<Song>()
            var offset = 0
            var total: Int? = null
            do {
                val page = playlistPage(id, offset)
                check(total == null || total == page.total) { "The playlist changed while loading." }
                total = page.total
                songs += page.songs
                offset += page.rows
                check(page.rows > 0 || offset >= page.total) { "Incomplete playlist." }
            } while (offset < page.total)
            return songs
        }
        if (kind != "artist") return super.collectionTracks(kind, id)
        val albums = linkedSetOf<String>()
        var offset = 0
        while (true) {
            val page = api.artistAlbums(id, limit = 50, offset = offset)
            val items = page.items.orEmpty()
            val before = albums.size
            items.mapNotNull { it.id }.forEach { albums.add(it) }
            offset += items.size
            if (items.isEmpty() || offset >= page.total || albums.size == before) break
        }
        return (albums.flatMap { super.collectionTracks("album", it) } + detail("artist", id)?.tracks.orEmpty()).distinctBy { it.id }
    }

    // throws when a page fails; an empty answer would read as the end of the list
    override suspend fun detailPage(kind: String, id: String, offset: Int): List<Song> = when (kind) {
        "liked" -> api.savedTracks(limit = PAGE, offset = offset).items?.mapNotNull { it.track?.toSong() }.orEmpty()
        // a playlist the api keeps closed really does end where its public page did
        "playlist" -> try { nextPlaylistSongs(id, offset) } catch (e: HttpException) { if (e.code() == 403) emptyList() else throw e }
        "album" -> {
            val meta = albumMeta[id]
            api.albumTracks(id, offset, PAGE).items?.map { it.toSong(meta?.first ?: "", meta?.second ?: "", id) }.orEmpty()
        }
        else -> emptyList()
    }

    override suspend fun followsOnServer(artistId: String) = true
    override suspend fun followedArtists(): List<Artist> = allArtists()

    override suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean = runCatching {
        when (kind) {
            "album" -> if (starred) api.saveAlbums(id) else api.removeAlbums(id)
            "artist" -> if (starred) api.followArtists("artist", id) else api.unfollowArtists("artist", id)
            "playlist" -> if (starred) api.followPlaylist(id) else api.unfollowPlaylist(id)
            else -> {
                likedCache = null // liked set changed
                if (starred) api.saveTracks(id) else api.removeTracks(id)
            }
        }.isSuccessful
    }.getOrDefault(false)

    override suspend fun createPlaylist(name: String): Boolean =
        runCatching { api.createPlaylist(session.userId, CreatePlaylistBody(name)).id != null }.getOrDefault(false)

    override suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean =
        runCatching { api.changePlaylistDetails(id, ChangeDetailsBody(name, comment)).isSuccessful }.getOrDefault(false)

    // this api has no way to take a cover off again
    override suspend fun playlistCoverHome(id: String, shown: String) = CoverHome(session.type)

    override suspend fun setPlaylistCover(id: String, image: CoverImage?): Boolean = runCatching {
        val text = java.util.Base64.getEncoder().encodeToString(requireNotNull(image).jpeg)
        api.setPlaylistCover(id, text.toByteArray().toRequestBody("image/jpeg".toMediaType())).isSuccessful
    }.getOrDefault(false)

    override suspend fun deletePlaylist(id: String): Boolean =
        runCatching { api.unfollowPlaylist(id).isSuccessful }.getOrDefault(false)

    override suspend fun createPlaylistWithId(name: String): String? =
        runCatching { api.createPlaylist(session.userId, CreatePlaylistBody(name)).id }.getOrNull()

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Boolean = runCatching {
        trackIds.chunked(CHANGE_LIMIT).all { chunk -> api.addToPlaylist(playlistId, AddTracksBody(chunk.map { "spotify:track:$it" })).isSuccessful }
    }.getOrDefault(false)

    override suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>): Boolean = runCatching {
        trackIds.chunked(CHANGE_LIMIT).all { chunk -> api.removeFromPlaylist(playlistId, RemoveTracksBody(chunk.map { TrackUri("spotify:track:$it") })).isSuccessful }
    }.getOrDefault(false)

    override suspend fun serverLyrics(song: Song): Lyrics? = null

    override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean): String = "aurora-yt://$songId"

    override val linksSongs: Boolean get() = true
    override suspend fun songLink(song: Song): String? = song.id.takeIf { it.matches(Regex("[A-Za-z0-9]{22}")) }?.let { "https://open.spotify.com/track/$it" }
    override fun linksCollection(kind: String, id: String): Boolean = SpotifyWebBackend.collectionPage(kind, id) != null
    override suspend fun collectionLink(kind: String, id: String): String? =
        SpotifyWebBackend.collectionPage(kind, id)?.takeUnless { kind == "playlist" && api.playlist(id).public == false }

    override fun coverArtUrl(id: String, size: Int): String = ""
}
