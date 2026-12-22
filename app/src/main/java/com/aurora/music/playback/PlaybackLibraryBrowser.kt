package com.aurora.music.playback

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import com.aurora.music.R
import com.aurora.music.data.AppContainer
import com.aurora.music.data.Podcast
import com.aurora.music.data.RadioStation
import com.aurora.music.data.SearchResults
import com.aurora.music.data.Session
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.data.SpokenShelves
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.isPodcast
import com.aurora.music.data.isRadio
import com.aurora.music.data.isRadioBrowserStationId
import com.aurora.music.data.toSong
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

private const val MAX_PAGE = 500

// pages are capped at MAX_PAGE so a bigger page size can't skip the rest of a page
internal fun <T> List<T>.browsePage(page: Int, pageSize: Int): List<T> {
    val size = pageSize.coerceIn(0, MAX_PAGE)
    return drop((page.toLong() * size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(size)
}

/** A list the car opened a moment ago. One made without a connection only has what is on the phone, so it doesn't count once that changes. */
internal class Kept<T>(val value: T, private val offline: Boolean, private val at: Long = System.nanoTime()) {
    fun fresh(offlineNow: Boolean, now: Long = System.nanoTime()): Boolean = offline == offlineNow && now - at < KEPT_NANOS

    companion object { const val KEPT_NANOS = 60_000_000_000L }
}

/** The library as a car or watch browses it. Songs, episodes and stations keep their own ids, so the phone knows what the car queued. */
@UnstableApi
internal class PlaybackLibraryBrowser(private val context: Context, private val container: AppContainer, private val scope: CoroutineScope) {
    private val repository = container.repository
    private val settings = container.settingsStore
    private val browseCache = ConcurrentHashMap<String, MediaItem>()
    private val searchCache = ConcurrentHashMap<String, List<MediaItem>>()
    // newest last, so a tapped song can queue the list it was picked from
    private val listings = ArrayList<Pair<String, List<Song>>>()
    @Volatile private var lastSession: Session? = null

    private val shelvesLock = Mutex()
    @Volatile private var shelves: Kept<SpokenShelves>? = null
    @Volatile private var popular: Kept<List<RadioStation>>? = null

    /** [limit] is how many sections the client shows as tabs, 0 when it shows them all. */
    fun root(limit: Int): MediaItem = browseItem(CarSections.rootId(limit), "Aurora", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, styleExtras(STYLE_LIST, STYLE_LIST))

    suspend fun children(parentId: String, page: Int, pageSize: Int): ImmutableList<MediaItem> = withContext(Dispatchers.Default) {
        val rootLimit = CarSections.rootLimit(parentId)
        // the tabs show at once, whatever the library is doing
        if (rootLimit == null) awaitLibrary() else withTimeoutOrNull(ROOT_WAIT_MS) { awaitLibrary() }
        ImmutableList.copyOf(orNull {
            if (rootLimit != null) {
                val spokenOnly = repository.spokenOnly
                CarSections.tabs(sections(spokenOnly, wait = false), rootLimit).map { sectionItem(it, rootLimit, spokenOnly) }.browsePage(page, pageSize)
            } else rows(parentId, page, pageSize)
        }.orEmpty())
    }

    private suspend fun rows(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        CarSections.moreLimit(parentId)?.let { limit ->
            val spokenOnly = repository.spokenOnly
            val sections = sections(spokenOnly, wait = true)
            return CarSections.more(sections, limit, CarSections.moreTabsFrom(parentId) ?: sections).map { sectionItem(it, limit, spokenOnly) }.browsePage(page, pageSize)
        }
        fun songs(all: List<Song>) = listed("$parentId#$page", repository.visible(all).browsePage(page, pageSize))
        return when (CarSection.of(parentId)) {
            CarSection.LIKED -> songs(repository.starredSongs())
            CarSection.DOWNLOADS -> songs(repository.downloadedSongs())
            CarSection.PLAYLISTS -> repository.allPlaylists().browsePage(page, pageSize).map {
                collectionItem("pl_${it.id}", it.title, it.subtitle, it.coverUrl, MediaMetadata.MEDIA_TYPE_PLAYLIST)
            }
            CarSection.ALBUMS -> shelves().albums.browsePage(page, pageSize).map { albumItem(it) }
            CarSection.ARTISTS -> repository.allArtists().browsePage(page, pageSize).map { artistItem(it.id, it.name, it.imageUrl) }
            CarSection.AUDIOBOOKS -> shelves().audiobooks.browsePage(page, pageSize).map { albumItem(it) }
            CarSection.PODCASTS -> podcasts().browsePage(page, pageSize)
            CarSection.RADIO -> radio(parentId, page, pageSize)
            else -> when {
                parentId.startsWith(ALBUM) -> songs(tracks("album", parentId.removePrefix(ALBUM)))
                parentId.startsWith(PLAYLIST) -> songs(tracks("playlist", parentId.removePrefix(PLAYLIST)))
                parentId.startsWith(ARTIST) -> songs(tracks("artist", parentId.removePrefix(ARTIST)))
                parentId.startsWith(FEED) -> songs(episodes(parentId.removePrefix(FEED)))
                else -> emptyList()
            }
        }
    }

    private suspend fun tracks(kind: String, id: String) = repository.detail(kind, id)?.tracks.orEmpty()

    // The tabs can't wait for a server to say whether it has audiobooks, the More folder can.
    private suspend fun sections(spokenOnly: Boolean, wait: Boolean): List<CarSection> {
        val books = repository.hasSpokenSource ||
            (if (wait) within(BOOKS_WAIT_MS) { shelves() } else shelves?.value)?.audiobooks.orEmpty().isNotEmpty()
        return CarSections.all(spokenOnly, books)
    }

    // an empty library is more likely a server that didn't answer, so it is asked again at the next opening
    private suspend fun shelves(): SpokenShelves = shelvesLock.withLock {
        val offline = repository.isOffline
        shelves?.takeIf { it.fresh(offline) }?.value ?: repository.allAlbums().let { albums ->
            SpokenShelves.split(albums).also { if (albums.isNotEmpty()) shelves = Kept(it, offline) }
        }
    }

    private suspend fun podcasts(): List<MediaItem> {
        val subscribed = settings.podcastSubs.first()
        // the followed shows are on the phone, so a server out of reach doesn't hold them up for long
        val shows = within(BOOKS_WAIT_MS) { shelves() }?.shows.orEmpty()
        fun group(title: Int) = if (shows.isEmpty() || subscribed.isEmpty()) null else appString(title)
        return shows.map { albumItem(it, group(R.string.spoken_on_your_server)) } + subscribed.map { feedItem(it, group(R.string.text_subscribed_dd1242)) }
    }

    // only shows the listener follows, so another app can't have a feed of its choosing fetched
    private suspend fun episodes(feedUrl: String): List<Song> {
        val show = settings.podcastSubs.first().firstOrNull { it.feedUrl == feedUrl } ?: return emptyList()
        val feed = container.podcastClient.episodes(feedUrl)
        val cover = feed.imageUrl.ifBlank { show.imageUrl.orEmpty() }
        return feed.episodes.map { it.toSong(cover, feedUrl).copy(dateAddedSec = it.pubDateMs / 1000) }
    }

    private suspend fun radio(parentId: String, page: Int, pageSize: Int): List<MediaItem> = coroutineScope {
        val server = async { within(STATIONS_WAIT_MS) { repository.internetRadioStations() }.orEmpty() }
        val top = async { within(STATIONS_WAIT_MS) { popularStations() }.orEmpty() }
        val groups = listOf(R.string.server_radio_stations to server.await(), R.string.text_your_stations_d1f54b to settings.radioFavorites.first(),
            R.string.text_popular_worldwide_b0f24f to top.await())
        val stations = groups.flatMap { (title, list) -> list.map { it.toSong() to title } }
            .filter { it.first.streamUrl.isNotBlank() }.distinctBy { it.first.id }.browsePage(page, pageSize)
        remember("$parentId#$page", stations.map { it.first })
        stations.map { (station, title) -> listItem(station, appString(title)) }
    }

    private suspend fun popularStations(): List<RadioStation> = popular?.takeIf { it.fresh(offlineNow = false) }?.value
        ?: container.radioBrowser.topStations().orEmpty().also { if (it.isNotEmpty()) popular = Kept(it, offline = false) }

    suspend fun resolvePlayable(mediaId: String): MediaItem? {
        awaitLibrary()
        browseCache[mediaId]?.let { return it }
        return withContext(Dispatchers.Default) { songOf(mediaId)?.let { songItem(container.withDownload(it)) } }
    }

    private suspend fun songOf(id: String): Song? = listingWith(id)?.firstOrNull { it.id == id } ?: orNull {
        when {
            id.isBlank() -> null
            // a car may still show a list the phone has let go of, and no library knows stations or followed episodes
            id.startsWith(STATION) -> station(id.removePrefix(STATION))?.toSong()
            id.startsWith(EPISODE) -> repository.downloadedSongs().firstOrNull { it.id == id } ?: followedEpisode(id)
            else -> repository.songFor(id)
        }
    }

    private suspend fun station(uuid: String): RadioStation? =
        (settings.radioFavorites.first() + popular?.value.orEmpty()).firstOrNull { it.uuid == uuid }
            ?: if (uuid.isRadioBrowserStationId()) container.radioBrowser.byUuids(listOf(uuid))?.firstOrNull()
            else repository.internetRadioStations().firstOrNull { it.uuid == uuid }

    private suspend fun followedEpisode(id: String): Song? = settings.podcastSubs.first().chunked(FEEDS_AT_ONCE).firstNotNullOfOrNull { shows ->
        coroutineScope { shows.map { show -> async { orNull { episodes(show.feedUrl) }.orEmpty() } }.awaitAll() }.flatten().firstOrNull { it.id == id }
    }

    private fun listingWith(id: String): List<Song>? =
        synchronized(listings) { listings.lastOrNull { (_, songs) -> songs.any { it.id == id } }?.second }

    /** What a tapped row plays: a book from where it was left, or the list the row came from starting at it. */
    suspend fun queue(mediaId: String): MediaSession.MediaItemsWithStartPosition? = withContext(Dispatchers.Default) {
        awaitLibrary()
        if (mediaId.startsWith(BOOK)) return@withContext queueOf(repository.collectionTracks("album", mediaId.removePrefix(BOOK)))
        val songs = listingWith(mediaId) ?: listOfNotNull(songOf(mediaId))
        if (mediaId.startsWith(STATION)) scope.launch(Dispatchers.IO) { orNull { container.radioBrowser.registerClick(mediaId.removePrefix(STATION)) } }
        queueOf(songs, songs.indexOfFirst { it.id == mediaId })
    }

    /** What a voice request plays. */
    suspend fun searchQueue(request: MediaSearchRequest): MediaSession.MediaItemsWithStartPosition? = withContext(Dispatchers.Default) {
        awaitLibrary()
        val byName = request.kind == MediaSearchRequest.Kind.TEXT
        val songs = (if (byName) stationOrShow { it.equals(request.query.trim(), ignoreCase = true) } else emptyList())
            .ifEmpty { orNull { request.resolve(repository::search, repository::collectionTracks, repository::allPlaylists) }.orEmpty() }
            .ifEmpty { if (byName) stationOrShow { it.contains(request.query.trim(), ignoreCase = true) } else emptyList() }
        queueOf(songs.take(MAX_PAGE))
    }

    private suspend fun stationOrShow(named: (String) -> Boolean): List<Song> {
        settings.radioFavorites.first().firstOrNull { named(it.displayName) }?.let { return listOf(it.toSong()) }
        val show = settings.podcastSubs.first().firstOrNull { named(it.displayTitle) } ?: return emptyList()
        return orNull { episodes(show.feedUrl) }.orEmpty()
    }

    // [picked] is the row that was tapped; without one, a book goes on in the file it was left in
    private suspend fun queueOf(songs: List<Song>, picked: Int? = null): MediaSession.MediaItemsWithStartPosition? {
        if (songs.isEmpty()) return null
        val start = SpokenPlayback.queueStart(songs, (picked ?: 0).coerceAtLeast(0), picked == null, container.resumePoints, settings.playbackPrefs.first())
        return MediaSession.MediaItemsWithStartPosition(songs.map { songItem(container.withDownload(it)) }, start.index, if (start.positionMs > 0) start.positionMs else C.TIME_UNSET)
    }

    suspend fun search(query: String): List<MediaItem> = withContext(Dispatchers.Default) {
        awaitLibrary()
        orNull { searchItems(query) }.orEmpty().also { searchCache[query] = it }
    }

    suspend fun searchResult(query: String, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        awaitLibrary()
        return ImmutableList.copyOf((searchCache[query] ?: search(query)).browsePage(page, pageSize))
    }

    suspend fun grantArtwork(readers: List<String>, items: List<MediaItem>) = withContext(Dispatchers.IO) {
        items.mapNotNull { it.mediaMetadata.artworkUri }.distinct().filter { ArtworkUrls.isArtwork(it.toString()) }.forEach { uri ->
            readers.forEach { runCatching { context.grantUriPermission(it, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        }
    }

    fun songItem(song: Song): MediaItem = MediaItem.Builder().setMediaId(song.id).setUri(repository.refreshed(song).streamUrl)
        .setMediaMetadata(songMetadata(song).setExtras(PresetContextPublisher.extras(song, repository.playbackSourceIdentity(song))).build())
        .build()

    // rows carry no uri or rule extras; queue and resolvePlayable build the full item
    private fun listItem(song: Song, group: String? = null): MediaItem {
        val extras = Bundle().apply {
            heard(song)?.let { putHeard(it) }
            if (group != null) putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }
        val metadata = songMetadata(song).setExtras(extras)
        // the show's name is on the page already, when it came out and how long it runs are not
        if (song.isEpisode()) metadata.setDisplayTitle(song.title).setSubtitle(released(song))
        return MediaItem.Builder().setMediaId(song.id).setMediaMetadata(metadata.build()).build()
    }

    private fun songMetadata(song: Song) = MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
        .setIsBrowsable(false).setIsPlayable(true).setMediaType(when {
            song.isRadio() -> MediaMetadata.MEDIA_TYPE_RADIO_STATION
            song.isEpisode() -> MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
            song.spokenPart != null -> MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER
            else -> MediaMetadata.MEDIA_TYPE_MUSIC
        })
        .cover(song.artworkUrl)

    private fun Song.isEpisode() = isPodcast() || spokenPart?.isPodcast == true

    private fun released(song: Song): String = listOfNotNull(
        song.dateAddedSec.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM, AppStrings.context.resources.configuration.locales[0]).format(Date(it * 1000)) },
        song.durationSec.takeIf { it > 0 }?.let { appString(R.string.detail_duration_minutes, (it + 59) / 60) },
    ).joinToString(" • ").ifEmpty { song.artist }

    // how far a book part or an episode was listened to; null for music, which has no such mark
    private fun heard(song: Song): Double? {
        song.spokenPart?.let { return SpokenPlayback.heard(it, container.resumePoints) }
        if (!song.isPodcast() || song.durationSec <= 0) return null
        return ((container.resumePoints.positionSec(song.id) ?: 0).toDouble() / song.durationSec).coerceIn(0.0, 1.0)
    }

    private fun Bundle.putHeard(part: Double) {
        putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, when {
            part <= 0.0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
            part < 1.0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
        })
        if (part > 0.0 && part < 1.0) putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, part)
    }

    private fun listed(key: String, songs: List<Song>): List<MediaItem> {
        remember(key, songs)
        return songs.map { listItem(it) }
    }

    private fun remember(key: String, songs: List<Song>) = synchronized(listings) {
        listings.removeAll { it.first == key }
        listings += key to songs
        if (listings.size > MAX_LISTINGS) listings.removeAt(0)
    }

    // A car can bind before the settings collector has installed the backend.
    private suspend fun awaitLibrary() {
        container.sessionReady.first { it != null }
        forgetIfSwitched()
    }

    // a stale entry would play the previous account's url
    private fun forgetIfSwitched() {
        val session = repository.activeSession
        if (session === lastSession) return
        lastSession = session
        browseCache.clear()
        searchCache.clear()
        shelves = null
        synchronized(listings) { listings.clear() }
    }

    private suspend fun searchItems(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val name = query.trim()
        val stations = settings.radioFavorites.first().filter { it.displayName.contains(name, ignoreCase = true) }.map { it.toSong() }
        val shows = settings.podcastSubs.first().filter { it.displayTitle.contains(name, ignoreCase = true) }.map { feedItem(it) }
        val results = orNull { repository.search(query) } ?: SearchResults()
        return listed("search:$query", results.songs) + results.albums.map { albumItem(it) } +
            results.artists.map { artistItem(it.id, it.name, it.imageUrl) } + shows + listed("stations:$query", stations)
    }

    private fun sectionItem(section: CarSection, limit: Int, spokenOnly: Boolean): MediaItem {
        val (title, icon, type) = when (section) {
            CarSection.LIKED -> Triple(R.string.car_liked, R.drawable.ic_car_liked, MediaMetadata.MEDIA_TYPE_PLAYLIST)
            CarSection.PLAYLISTS -> Triple(R.string.text_playlists_77b69f, R.drawable.ic_car_playlists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
            CarSection.ALBUMS -> Triple(R.string.text_albums_4c45e7, R.drawable.ic_car_albums, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
            CarSection.ARTISTS -> Triple(R.string.text_artists_1528d8, R.drawable.ic_car_artists, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS)
            CarSection.DOWNLOADS -> Triple(R.string.text_downloads_a862c2, R.drawable.ic_car_downloads, MediaMetadata.MEDIA_TYPE_PLAYLIST)
            CarSection.AUDIOBOOKS -> Triple(R.string.spoken_audiobooks, R.drawable.ic_car_audiobooks, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
            CarSection.PODCASTS -> Triple(R.string.text_podcasts_fd52b4, R.drawable.ic_car_podcasts, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
            CarSection.RADIO -> Triple(R.string.text_radio_b11bf1, R.drawable.ic_car_radio, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
            CarSection.MORE -> Triple(R.string.text_more_4bab2d, R.drawable.ic_car_more, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
        }
        val style = when (section) {
            CarSection.LIKED, CarSection.DOWNLOADS, CarSection.RADIO -> styleExtras(STYLE_LIST, STYLE_LIST)
            CarSection.MORE -> styleExtras(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM, STYLE_LIST)
            CarSection.AUDIOBOOKS -> styleExtras(STYLE_GRID, STYLE_GRID)
            else -> styleExtras(STYLE_GRID, STYLE_LIST)
        }
        return browseItem(if (section == CarSection.MORE) CarSections.moreId(limit, spokenOnly) else section.id, appString(title), type, style, icon)
    }

    private fun browseItem(id: String, title: String, mediaType: Int, childExtras: Bundle, @DrawableRes icon: Int? = null): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(mediaType).setExtras(childExtras)
                .apply { if (icon != null) setArtworkUri(iconUri(icon)) }.build()
        ).build()

    private fun iconUri(@DrawableRes icon: Int): Uri = Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.packageName).appendPath("drawable").appendPath(context.resources.getResourceEntryName(icon)).build()

    // A book plays straight away from where it was left; its files mean nothing on a car's screen. A show opens to its episodes.
    private fun albumItem(album: Album, group: String? = null): MediaItem = when {
        album.releaseType.equals("audiobook", ignoreCase = true) ->
            collectionItem(BOOK + album.id, album.title, album.artist, album.artworkUrl, MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, plays = true, group = group)
        album.releaseType.equals("podcast", ignoreCase = true) ->
            collectionItem(ALBUM + album.id, album.title, album.artist, album.artworkUrl, MediaMetadata.MEDIA_TYPE_PODCAST, group = group)
        else -> collectionItem(ALBUM + album.id, album.title, album.artist, album.artworkUrl, MediaMetadata.MEDIA_TYPE_ALBUM, group = group)
    }

    private fun artistItem(id: String, name: String, art: String) =
        collectionItem(ARTIST + id, name, appString(R.string.text_artist_6c3f3d), art, MediaMetadata.MEDIA_TYPE_ARTIST)

    private fun feedItem(show: Podcast, group: String? = null) =
        collectionItem(FEED + show.feedUrl, show.displayTitle, show.author.orEmpty(), show.imageUrl.orEmpty(), MediaMetadata.MEDIA_TYPE_PODCAST, group = group)

    private fun collectionItem(id: String, title: String, subtitle: String, art: String, mediaType: Int, plays: Boolean = false, group: String? = null): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtist(subtitle)
                .setIsBrowsable(!plays).setIsPlayable(plays).setMediaType(mediaType)
                .setExtras(styleExtras(STYLE_LIST, STYLE_LIST).apply {
                    if (group != null) putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
                })
                .cover(art).build()
        ).build().also {
            if (browseCache.size >= MAX_CACHED) browseCache.clear()
            browseCache[id] = it
        }

    private fun styleExtras(browsable: Int, playable: Int) = Bundle().apply {
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, browsable)
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, playable)
    }

    // stops waiting but not loading, so what was too slow this time is there the next
    private suspend fun <T> within(ms: Long, block: suspend () -> T): T? {
        val loading = scope.async(Dispatchers.Default) { orNull { block() } }
        return withTimeoutOrNull(ms) { loading.await() }
    }

    // an unreachable server leaves its list empty
    private suspend fun <T> orNull(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object {
        private const val ALBUM = "alb_"
        private const val PLAYLIST = "pl_"
        private const val ARTIST = "art_"
        private const val BOOK = "book_"
        private const val FEED = "feed_"
        private const val STATION = "radio:"
        private const val EPISODE = "podcast:"
        private const val MAX_LISTINGS = 8
        private const val MAX_CACHED = 2_000
        private const val ROOT_WAIT_MS = 1_500L
        private const val BOOKS_WAIT_MS = 5_000L
        private const val STATIONS_WAIT_MS = 6_000L
        private const val FEEDS_AT_ONCE = 5
        private const val STYLE_GRID = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        private const val STYLE_LIST = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM

        /** How a voice request arrives: the words, and what the assistant took them to mean. */
        fun voiceRequest(query: String, extras: Bundle?): MediaSearchRequest? = runCatching {
            MediaSearchRequest.parse(
                query = query,
                focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS),
                title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
                artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
                album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
                genre = extras?.getString("android.intent.extra.genre"),
                playlist = extras?.getString("android.intent.extra.playlist"),
            )
        }.getOrNull()
    }
}
