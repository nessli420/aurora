package com.aurora.music.data

import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

// a song as one source has it, labelled for menus; playing marks the source its audio comes from
data class SourceCopy(val label: String, val song: Song, val playing: Boolean = false)

data class SongLink(val label: String, val type: ServerType, val url: String)

// returns app domain models so callers are server-agnostic backend owns dto mapping auth and urls
interface MediaBackend {
    val session: Session
    val supportsOfflineBrowsing: Boolean get() = false

    // a guest source browses and plays, but likes, comments, playlists and its personal library need an account
    val signedIn: Boolean get() = true
    fun signedIn(id: String): Boolean = signedIn
    // a signed-out catalogue still likes songs, on this device until its account is added
    fun likesLocally(id: String): Boolean = false
    val likesOnDevice: Boolean get() = false
    // a song read from a page of this service by somebody else
    fun meet(song: Song) = Unit
    // how often everyone together played a song, when the source said so while listing it
    fun plays(id: String): Long? = null
    // the plays everywhere, guessed from those here where this service is a small part of them
    fun reach(id: String): Long? = plays(id)
    // whether the account can take the likes a guest left on this device
    suspend fun acceptsLikes(): Boolean = signedIn
    val homeFeeds: List<HomeFeedChoice> get() = emptyList()
    // the narrower home a merged library can show instead of its combined one
    val localHome: HomeFeedChoice? get() = null
    val searchSources: List<SearchSourceChoice> get() = emptyList()
    suspend fun search(query: String, source: String): SearchResults =
        if (source == SOUNDCLOUD_LONG_FORM) SearchResults() else search(query)
    // the streaming catalogue that answers a search on [source]; null when it is the library itself
    fun catalogueSearched(source: String): ServerType? = session.type.takeIf { it.isCatalogue }
    // one entry per song, album and artist that several merged sources share
    fun distinct(results: SearchResults): SearchResults = results
    suspend fun home(feed: String): HomeData = home()
    suspend fun homePage(feed: String, continuation: String): HomeData = homePage(continuation)
    suspend fun playbackCandidates(song: Song): List<Song> = emptyList()
    suspend fun matchingSongs(song: Song): List<Song> = search(recordingTitle(song.title)).songs
    // the song on every source that has it; one source has only its own copy
    // [playing] is the copy heard now, which may be another source's twin of [song] after a swap
    suspend fun sourceCopies(song: Song, playing: Song = song): List<SourceCopy> = listOf(SourceCopy(session.typeLabel, playing, playing = true))
    // a public web page for the song; only catalogues have one, a merged library has one per source with the song
    val linksSongs: Boolean get() = false
    suspend fun songLink(song: Song): String? = null
    suspend fun songLinks(song: Song): List<SongLink> = listOfNotNull(songLink(song)?.let { SongLink(session.typeLabel, session.type, it) })
    // whether an album or playlist can have a public page at all; whether it does right now is up to [collectionLink]
    fun linksCollection(kind: String, id: String): Boolean = false
    // null when nobody else could open it, such as a private playlist
    suspend fun collectionLink(kind: String, id: String): String? = null
    suspend fun collectionLinks(kind: String, id: String): List<SongLink> =
        listOfNotNull(collectionLink(kind, id)?.let { SongLink(session.typeLabel, session.type, it) })
    // songs on the source this one came from, to trade a wrong match for the right one
    suspend fun searchOwnSource(song: Song, query: String): List<Song> = search(query).songs

    fun playbackSourceIdentity(song: Song): PlaybackSourceIdentity? = song.playbackSource ?: when {
        song.isRadio() -> PlaybackSourceIdentity(source = com.aurora.music.data.rules.RuleSource.RADIO)
        song.isPodcast() -> PlaybackSourceIdentity(source = com.aurora.music.data.rules.RuleSource.PODCAST)
        session.type != ServerType.LOCAL && (song.streamUrl.startsWith("file:") || song.streamUrl.startsWith("content:")) ->
            PlaybackSourceIdentity(source = com.aurora.music.data.rules.RuleSource.LOCAL_FILE)
        else -> PlaybackSourceIdentity.fromSession(session, song.albumId)
    }

    fun playbackCollectionIdentity(kind: String, id: String, name: String? = null): PlaybackCollectionIdentity? {
        if (kind != "playlist") return null
        val provider = PlaybackSourceIdentity.fromSession(session, "").providerId ?: return null
        return PlaybackCollectionIdentity(PlaybackSourceIdentity.scoped(provider, "playlist", id), name)
    }

    suspend fun ping(): Boolean

    suspend fun home(): HomeData
    suspend fun homePage(continuation: String): HomeData = HomeData()
    suspend fun allAlbums(): List<Album>
    suspend fun allArtists(): List<Artist>
    suspend fun allPlaylists(): List<Playlist>
    suspend fun allSongs(): List<Song>

    suspend fun librarySongs(limit: Int = 2000): List<Song> = allSongs()

    // paged library songs in server sort order; backends without paging only serve page zero
    suspend fun songsPage(offset: Int, count: Int): List<Song> =
        if (offset == 0) librarySongs(count) else emptyList()

    suspend fun starredSongs(): List<Song>
    suspend fun starredCount(): Int
    suspend fun starredIds(): Set<String>
    suspend fun songFor(id: String): Song?
    // the song with the musicbrainz ids that its lists leave out; null where they never do
    suspend fun songWithIds(id: String): Song? = null
    suspend fun search(query: String): SearchResults
    suspend fun scrobble(id: String)
    suspend fun reportPlayback(report: PlaybackReport) {
        if (report.event == PlaybackReportEvent.SCROBBLE) scrobble(report.song.id)
    }

    // marks a whole book or episode listened to, or not, where the server keeps that; false where it can't
    suspend fun setSpokenFinished(songId: String, finished: Boolean): Boolean = false

    // a book or episode with the place its server has for it now, null when it has none
    suspend fun spokenPlace(songId: String, part: com.aurora.music.model.SpokenPart): com.aurora.music.model.SpokenPart? = null

    fun playbackReportTarget(song: Song): PlaybackReportTarget? {
        val provider = PlaybackSourceIdentity.fromSession(session, "").providerId
        val identity = song.playbackSource ?: return null
        if (identity.providerId != provider) return null
        val id = identity.songId ?: song.id
        if (MERGE_NAMESPACE_SEP in id && id.substringBefore(MERGE_NAMESPACE_SEP) != "s${provider?.removePrefix("provider:")}") return null
        val original = song.copy(id = id.substringAfter(MERGE_NAMESPACE_SEP))
        return PlaybackReportTarget(original) { report -> reportPlayback(report.copy(song = original)) }
    }
    // whether this account can also play its songs in the service's own player so the service records them
    suspend fun canMirrorPlays(): Boolean = false
    suspend fun radio(seedId: String): List<Song>
    suspend fun internetRadioStations(): List<RadioStation> = emptyList()
    suspend fun autoplayAlternatives(seedIds: List<String>, accepts: (Song) -> Boolean): List<Song> = emptyList()
    fun prefersServerRadio(seedId: String): Boolean = false

    // streaming discovery: new releases, charts, moods and a song's related picks; only catalogues that offer it answer
    val supportsExplore: Boolean get() = false
    suspend fun explore(): ExploreData = ExploreData()
    suspend fun exploreCategory(params: String): HomeData = HomeData()
    suspend fun related(song: Song): HomeData = HomeData()
    suspend fun createPlaylist(name: String): Boolean
    suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean
    suspend fun deletePlaylist(id: String): Boolean
    // a cover of the listener's own; without a service that takes it, it stays with aurora on this device
    suspend fun playlistCoverHome(id: String, shown: String): CoverHome = CoverHome()
    suspend fun setPlaylistCover(id: String, image: CoverImage?): Boolean = false

    suspend fun createPlaylistWithId(name: String): String? = null

    suspend fun createPlaylistWithId(name: String, trackIds: List<String>): String? {
        if (name.isBlank()) return null
        val id = createPlaylistWithId(name.trim()) ?: return null
        val added = writeInBatches(trackIds) { addToPlaylist(id, it) }
        if (added == trackIds.size) return id
        // the listener hears that nothing was saved, and trying again must not leave another half behind. some servers
        // answer with the playlist that already has this name, though, and one that holds more than was just added stays
        val held = attempt(null) { detail("playlist", id) }?.info?.songCount
        if (held != null && held <= added) attempt(false) { deletePlaylist(id) }
        return null
    }

    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Boolean = false
    suspend fun addSongsToPlaylist(playlistId: String, songs: List<Song>): Boolean = addToPlaylist(playlistId, songs.map { it.id })
    // false for a song this playlist could never hold, such as one from another account
    fun playlistAccepts(playlistId: String, songId: String): Boolean = true

    // a merged library over several self-hosted ones lets the new playlist pick its home
    val playlistTargets: List<PlaylistTarget> get() = emptyList()
    suspend fun createPlaylistIn(target: String, name: String): String? = createPlaylistWithId(name)

    // local playlists also keep songs from other merged sources, whose ids stay namespaced
    val acceptsForeignTracks: Boolean get() = false

    // where an imported track is looked for, in order
    fun importStages(): List<ImportStage> = listOf(ImportStage(ImportSource.of(session.type)) { search(it).songs })
    // the file an exported list names, when this source holds it; such tracks skip the search
    suspend fun fileCopy(track: ImportTrack): Song? = null
    // a playlist that may hold songs from any source; null where only the source's own songs fit
    suspend fun createMixedPlaylist(name: String, songs: List<Song>): String? = null
    suspend fun playlistEntries(id: String): List<Song>? = null
    suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>): Boolean = false
    suspend fun playlistsForSong(songId: String): List<Playlist> = allPlaylists()
    suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean
    // following artists; where this is false aurora keeps the follow for the account itself
    suspend fun followsOnServer(artistId: String): Boolean = false
    suspend fun followedArtists(): List<Artist> = emptyList()
    suspend fun setFollowed(artistId: String, followed: Boolean): Boolean = setStarred(artistId, followed, "artist")
    suspend fun detail(kind: String, id: String): DetailData?

    suspend fun detailPage(kind: String, id: String, offset: Int): List<Song> = emptyList()

    /** Complete, ordered collection. Playlist occurrences are intentionally preserved. */
    suspend fun collectionTracks(kind: String, id: String): List<Song> {
        val data = detail(kind, id) ?: error("Could not load this collection. Reconnect and retry.")
        if (kind == "artist") {
            val tracks = data.albums.flatMap { collectionTracks("album", it.id) }
            return (tracks + data.tracks).distinctBy { it.id }
        }
        val tracks = data.tracks.toMutableList()
        while (tracks.size < data.info.songCount) {
            val page = detailPage(kind, id, tracks.size)
            check(page.isNotEmpty()) { "The server returned an incomplete tracklist. Please retry." }
            tracks.addAll(page)
        }
        return tracks
    }

    suspend fun likedSongIds(ids: List<String>): Set<String> = emptySet()

    suspend fun profileImageUrl(): String = ""

    // folders of playlists (spotify); the root has id "" and folder id "" below means the top level
    val supportsPlaylistFolders: Boolean get() = false
    suspend fun playlistFolders(): PlaylistFolder? = null
    suspend fun createPlaylistFolder(name: String, parentId: String): Boolean = false
    suspend fun renamePlaylistFolder(id: String, name: String): Boolean = false
    // the folder goes, its playlists and folders move up a level
    suspend fun deletePlaylistFolder(id: String): Boolean = false
    suspend fun movePlaylistToFolder(playlistId: String, folderId: String): Boolean = false

    val supportsFolders: Boolean get() = false

    // folderId "" = root
    suspend fun browseFolder(folderId: String): FolderContent? = null

    val supportsServerTagEdit: Boolean get() = false

    suspend fun readMetadata(songId: String): AudioTags? = null

    suspend fun updateMetadata(songId: String, tags: AudioTags): Boolean = false

    suspend fun serverLyrics(song: Song): Lyrics?

    // a short looping video the service pairs with the track (spotify canvas), shown instead of a music video
    fun supportsCanvas(song: Song): Boolean = false
    suspend fun canvasUrl(song: Song): String? = null

    // lyrics a merged catalogue holds for a song that comes from somewhere else
    suspend fun catalogueLyrics(song: Song, from: ServerType = ServerType.SPOTIFY): Lyrics? = null

    // the kind of account a song comes from; a merged library answers for the source behind it
    fun sourceType(song: Song): ServerType = session.type

    // comments on the song's track, a page at a time from each service that has it; null when it has none to comment on
    fun supportsComments(song: Song): Boolean = false
    fun commentSources(song: Song): List<ServerType> = if (supportsComments(song)) listOf(session.type) else emptyList()
    fun canPostComments(song: Song, source: ServerType): Boolean = signedIn && source == session.type && supportsComments(song)
    fun canLikeComments(song: Song, source: ServerType): Boolean = source.likesComments && canPostComments(song, source)
    suspend fun comments(song: Song, source: ServerType, page: Any? = null): com.aurora.music.data.CommentPage? = null
    suspend fun postComment(song: Song, source: ServerType, body: String, timestampMs: Long): com.aurora.music.model.TrackComment? = null
    suspend fun likeComment(song: Song, source: ServerType, commentId: String, liked: Boolean): Boolean = false

    fun supportsReposts(id: String): Boolean = false
    suspend fun isReposted(id: String): Boolean = false
    suspend fun setReposted(id: String, reposted: Boolean): Boolean = false

    // A composite library can be browsed as a whole or by source.
    val libraryViews: List<LibraryViewChoice> get() = emptyList()
    fun libraryView(view: String): MediaBackend = this

    // lossless serves the original untouched file
    fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean): String

    suspend fun downloadUrl(songId: String, maxBitrate: Int, lossless: Boolean): String {
        streamUrl(songId, maxBitrate, lossless).takeIf { it.isNotBlank() }?.let { return it }
        songFor(songId)
        return streamUrl(songId, maxBitrate, lossless)
    }

    fun coverArtUrl(id: String, size: Int = 600): String

    /** A song saved long ago, at the address this source gives it today: its quality follows the setting. */
    fun refreshed(song: Song): Song = song
}

// a station, a file and a song of another server keep their own address, and plex knows the one of an original only once it has listed the song
internal fun MediaBackend.streamedAt(song: Song, bitrate: Int): Song {
    val here = song.streamUrl.startsWith(ServerLinks.base(session.server) + "/", ignoreCase = true)
    if (!here || song.isRadio() || !ServerLinks.needsLogin(song.streamUrl)) return song
    val link = runCatching { streamUrl(song.id, bitrate, bitrate <= 0 || song.bitrateKbps in 1..bitrate) }.getOrDefault("")
    return if (link.isBlank()) song else song.copy(streamUrl = link)
}

// one home shelf; a failure leaves it empty and its siblings running
internal fun <T> CoroutineScope.shelf(load: suspend () -> List<T>): Deferred<List<T>> =
    async { runCatching { load() }.getOrDefault(emptyList()) }

// the line under an album's title; servers send no artist or a year of 0 for one without those tags
internal fun albumLine(artist: String?, year: Int): String =
    listOfNotNull(artist?.takeIf { it.isNotBlank() }, year.takeIf { it > 0 }?.toString()).joinToString(" • ")

private const val ALBUM_PAGE = 500
private const val ALBUM_CAP = 10_000
// under the ai dj's 15 s and the merged fan-out's 20 s, either of which would lose every album
private const val ALBUM_BUDGET_MS = 12_000L

// the whole album list a page at a time; a server that ignores offsets adds nothing new, which ends the walk
internal suspend fun pagedAlbums(budgetMs: Long = ALBUM_BUDGET_MS, page: suspend (offset: Int, size: Int) -> List<Album>): List<Album> {
    val out = LinkedHashMap<String, Album>()
    val started = System.currentTimeMillis()
    var offset = 0
    while (out.size < ALBUM_CAP) {
        val left = budgetMs - (System.currentTimeMillis() - started)
        val albums = if (offset == 0) page(0, ALBUM_PAGE) else withTimeoutOrNull(left) { page(offset, ALBUM_PAGE) } ?: break
        val before = out.size
        for (album in albums) out.putIfAbsent(album.id, album)
        if (albums.size < ALBUM_PAGE || out.size == before) break
        offset += ALBUM_PAGE
    }
    return out.values.toList()
}

// set by a merged library, which stops waiting for a list after a while; a library on its own takes the time it needs
internal class ListDeadline(waitMs: Long) : AbstractCoroutineContextElement(ListDeadline) {
    private val at = System.nanoTime() + waitMs * 1_000_000
    val leftMs: Long get() = (at - System.nanoTime()) / 1_000_000
    companion object Key : CoroutineContext.Key<ListDeadline>
}

// a long list that [read] fills page by page; when the deadline comes first, the pages that made it are the answer
internal suspend fun <T> readPages(read: suspend (MutableList<T>) -> Unit): List<T> {
    val items = mutableListOf<T>()
    val deadline = coroutineContext[ListDeadline]
    if (deadline == null) read(items)
    // without a single page this is a dead source, not an empty library, and whoever waits for it finds that out next
    else if (withTimeoutOrNull(deadline.leftMs) { read(items); true } == null && items.isEmpty()) awaitCancellation()
    return items
}

data class HomeFeedChoice(val id: String, val label: String)
data class SearchSourceChoice(val id: String, val label: String)
data class LibraryViewChoice(val id: String, val label: String)

const val SOUNDCLOUD_LONG_FORM = "soundcloud-long-form"
const val ALL_LIBRARY_VIEW = "all"
val allLibraryView = LibraryViewChoice(ALL_LIBRARY_VIEW, "All")

fun libraryViewIdForFeed(feed: String): String = when (feed) {
    "discovery" -> "youtube"
    LOCAL_HOME_FEED -> "library"
    else -> feed
}

data class PlaylistTarget(val id: String, val label: String, val type: ServerType)
