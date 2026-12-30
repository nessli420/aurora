package com.aurora.music.data

import com.aurora.music.data.remote.*
import com.aurora.music.model.*
import com.aurora.music.util.accentArgbFor
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

class SoundCloudBackend(
    override val session: Session,
    private val api: SoundCloudTransport,
    private val localize: (Song) -> Song = { it },
    private val pending: SoundCloudPendingLikes = SoundCloudPendingLikes(),
    private val guestLikes: GuestLikes? = null,
    private val listingMs: Long = 60_000,
    private val report: (String) -> Unit = {},
) : MediaBackend {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val items = ConcurrentHashMap<String, JsonObject>()
    private val songs = ConcurrentHashMap<String, Song>()
    private val listings = ListingCache(listingMs)
    // the songs soundcloud lists as liked: its list when last read, with the changes it has taken since
    private val listedLikes = AtomicReference<Set<String>>()
    private val lookups = Mutex()
    // no song is looked up before then, after soundcloud let a lookup hang, turned every one away or didn't answer several in a row
    @Volatile private var lookUpFrom = System.nanoTime()
    private var unanswered = 0
    private val covers = ConcurrentHashMap<String, String>()
    private val user get() = session.userId

    init { if (!session.isGuest) pending.useLogin(user, session.token) }

    private fun remember(list: List<Song>) = list.map(localize).onEach { songs[it.id] = it }

    // each page links to the next one. a listing begun before soundcloud took a like is out of date
    private fun <T : Any> listing(path: String, key: (T) -> Any, read: (List<JsonObject>) -> List<T>): PagedListing<T> =
        listings.get(path, { started -> pending.isCurrentPage(user, started) }) {
            var link = path
            val seen = hashSetOf(path)
            PagedListing(key) {
                val answer = api.get(link).asJsonObject
                val following = answer.string("next_href").takeIf { it.isNotBlank() }
                if (following in seen || seen.size > MAX_PAGES) throw IOException("SoundCloud returned an incomplete list. Please retry.")
                val page = PagedListing.Page(read(answer.items("collection")), last = following == null)
                following?.let { seen += it; link = it }
                page
            }
        }
    private suspend fun list(path: String) = api.get(path).asJsonObject.items("collection").onEach { track ->
        if (track.has("playback_count")) runCatching { track.get("playback_count").asLong.let { plays[track.string("id")] = it; reach[track.string("id")] = it * playsElsewhere(track) } }
    }

    override val signedIn: Boolean get() = !session.isGuest
    override val likesOnDevice: Boolean get() = !signedIn && guestLikes != null
    override fun likesLocally(id: String): Boolean = likesOnDevice && id.matches(TRACK_ID)
    private val plays = ConcurrentHashMap<String, Long>()
    override fun plays(id: String): Long? = plays[id]
    private val reach = ConcurrentHashMap<String, Long>()
    override fun reach(id: String): Long? = reach[id]
    // measured against youtube music: what a label only previews here, or has delivered here, is mostly played elsewhere
    private fun playsElsewhere(track: JsonObject) = when {
        track.string("monetization_model") == "SUB_HIGH_TIER" -> 400
        track.obj("publisher_metadata").string("upc_or_ean").isNotBlank() -> 30
        else -> 4
    }
    private val guest: GuestLikes? get() = guestLikes?.takeIf { !signedIn }

    override suspend fun ping(): Boolean = if (signedIn) api.get("/me").asJsonObject.string("id").isNotBlank() else list("/mixed-selections?limit=1").isNotEmpty()
    override suspend fun profileImageUrl(): String = session.imageUrl

    override suspend fun home(): HomeData = coroutineScope {
        val history = async { if (signedIn) runCatching { remember(list("/me/play-history/tracks?limit=30").mapNotNull { song(it.obj("track")) }) }.getOrNull() else null }
        val stream = async { if (signedIn) runCatching { remember(list("/stream?limit=40").mapNotNull { song(it.obj("track")) }) }.getOrNull() else null }
        val discover = async { runCatching { list("/mixed-selections?limit=10") }.getOrNull() }
        val sections = buildList {
            history.await()?.distinctBy { it.id }?.takeIf { it.isNotEmpty() }?.let { add(HomeFeedSection("history", "Recently Played", items = it.map(HomeFeedItem::Track))) }
            stream.await()?.distinctBy { it.id }?.takeIf { it.isNotEmpty() }?.let { add(HomeFeedSection("stream", "From People You Follow", items = it.map(HomeFeedItem::Track))) }
            discover.await()?.forEach { selection ->
                val items = selection.obj("items").items("collection").mapNotNull { collection(it) }.distinctBy { it.key }
                if (items.isNotEmpty()) add(HomeFeedSection(selection.string("id"), selection.string("title"), selection.string("description"), items))
            }
        }
        if (sections.isEmpty() && history.await() == null && discover.await() == null) throw IOException("Could not load SoundCloud. Please retry.")
        HomeData(sections = sections)
    }

    private suspend fun library(): List<JsonObject> {
        if (!signedIn) return emptyList()
        val listing = listing<JsonObject>("/me/library/all?limit=200", { it.string("type") + collectionId(it) }) { it }
        val entries = listing.upTo(MAX_LISTED)
        val ids = entries.mapTo(HashSet(), ::collectionId)
        val waiting = waiting(PLAYLIST_LIKE, entries.filter { it.string("type").endsWith("-like") }.mapTo(HashSet(), ::collectionId), listing.started, listing.isWhole(entries))
        if (waiting.isEmpty()) return entries
        val added = waiting.filterValues { it.liked }.keys.filter { it !in ids }.reversed().mapNotNull { id ->
            if (id.startsWith(SYSTEM_PLAYLIST)) item("/system-playlists/$id")?.let { JsonObject().apply { addProperty("type", "system-playlist-like"); add("system_playlist", it) } }
            else item("/playlists/$id?representation=mini")?.let { JsonObject().apply { addProperty("type", "playlist-like"); add("playlist", it) } }
        }
        return added + entries.filter { waiting[collectionId(it)]?.liked != false }
    }
    private fun collectionId(entry: JsonObject) = entry.obj("playlist").string("id").ifBlank { entry.obj("system_playlist").string("urn") }

    private suspend fun item(path: String): JsonObject? =
        items[path] ?: runCatching { api.get(path).asJsonObject }.getOrNull()?.also { items[path] = it }
    override suspend fun allAlbums() = library().mapNotNull { it.obj("playlist").takeIf { p -> p.bool("is_album") }?.let(::album) }.distinctBy { it.id }
    override suspend fun allPlaylists() = withCovers(library().mapNotNull { entry ->
        entry.obj("playlist").takeIf { it.string("id").isNotBlank() && !it.bool("is_album") }?.let(::playlist)
            ?: entry.obj("system_playlist").takeIf { it.string("urn").isNotBlank() }?.let(::playlist)
    }.distinctBy { it.id })

    // the library lists coverless playlists without tracks, so borrow the first track's art like soundcloud does
    // shortcut: covers are kept for the session, a reordered playlist keeps its old cover until the app restarts
    private suspend fun withCovers(list: List<Playlist>): List<Playlist> {
        val missing = list.filter { it.coverUrl.isBlank() && !it.id.startsWith(SYSTEM_PLAYLIST) && !covers.containsKey(it.id) }
        val gate = Semaphore(8)
        withTimeoutOrNull(8_000) {
            coroutineScope {
                missing.forEach { playlist -> launch { gate.withPermit { runCatching {
                    covers[playlist.id] = cover(api.get("/playlists/${playlist.id}?representation=mini").asJsonObject)
                } } } }
            }
        }
        return list.map { p -> covers[p.id]?.takeIf { p.coverUrl.isBlank() && it.isNotBlank() }?.let { p.copy(coverUrl = it) } ?: p }
    }
    override suspend fun allArtists(): List<Artist> {
        if (!signedIn) return emptyList()
        val listing = listing("/users/$user/followings?limit=200", Artist::id) { it.map(::artist) }
        val followed = listing.upTo(MAX_LISTED)
        val ids = followed.mapTo(HashSet()) { it.id }
        val waiting = waiting(FOLLOW, ids, listing.started, listing.isWhole(followed))
        if (waiting.isEmpty()) return followed
        val added = waiting.filterValues { it.liked }.keys.filter { it !in ids }.reversed().mapNotNull { id -> item("/users/$id")?.let(::artist) }
        return added + followed.filter { waiting[it.id]?.liked != false }
    }
    override suspend fun allSongs(): List<Song> = likedSongs(MAX_LISTED)

    // a like as soundcloud lists it, which can be a bare id. [asked] when there is nothing more to find out about its song
    private class Like(val id: String, @Volatile var song: Song?) { @Volatile var asked = song != null }

    private fun likeListing() = listing("/users/$user/track_likes?limit=200", Like::id) { page ->
        val tracks = page.map { it.obj("track") }.filter { it.string("id").isNotBlank() }
        val known = remember(tracks.mapNotNull(::song)).associateBy { it.id }
        tracks.map { Like(it.string("id"), known[it.string("id")]) }
    }

    // the newest first: what waits to be sent, then soundcloud's own list, read no further than needed
    private suspend fun likedSongs(count: Int): List<Song> {
        if (!signedIn) return emptyList()
        val listing = likeListing()
        val enough = count + pendingOf(TRACK_LIKE).size
        var liked: List<Like>
        var bare = 0
        var answered = true
        // a like that stays without its song doesn't count, so the list is read on until there are enough that have one
        do {
            val allowed = bare
            liked = listing.upTo(enough + allowed)
            if (answered) answered = lookUp(liked, listing.read.drop(liked.size))
            bare = liked.count { it.song == null }
        } while (bare > allowed && !listing.isWhole(liked))
        val waiting = waitingLikes(listing, liked, count)
        val shown = if (waiting.isEmpty()) liked else {
            // they stay in front even when a later page has them too, or that page would begin one song too far on
            val added = waiting.filterValues { it.liked }.keys.reversed().map { Like(it, songs[it]) }
            lookUp(added)
            val ids = added.filter { it.song != null }.mapTo(HashSet()) { it.id }
            added + liked.filter { it.id !in ids && waiting[it.id]?.liked != false }
        }
        val known = shown.mapNotNull { it.song }
        // likes without a single song are a failed request, and must not pass for an account that likes nothing
        if (known.isEmpty() && shown.any { !it.asked }) throw IOException("Could not load your SoundCloud likes. Please retry.")
        return known.take(count)
    }

    // hearts go by the ids, and don't wait for songs to be looked up
    private suspend fun likedIds(): Set<String> {
        if (!signedIn) return emptySet()
        val listing = likeListing()
        val liked = listing.upTo(MAX_LISTED + pendingOf(TRACK_LIKE).size)
        val waiting = waitingLikes(listing, liked, MAX_LISTED)
        return liked.mapTo(HashSet()) { it.id }.also { ids -> waiting.forEach { (id, like) -> if (like.liked) ids += id else ids -= id } }
    }

    // what still waits, now that soundcloud's list was read this far
    private fun waitingLikes(listing: PagedListing<Like>, liked: List<Like>, count: Int): Map<String, PendingLike> {
        val whole = listing.isWhole(liked)
        val ids = liked.mapTo(HashSet()) { it.id }
        // an empty answer doesn't outdo a list that had songs, and one begun before soundcloud took a change lacks that change
        if (whole || count >= MAX_LISTED) listedLikes.updateAndGet { known ->
            if (ids.isEmpty() && known != null || !pending.isCurrentPage(user, listing.started)) known else ids
        }
        return waiting(TRACK_LIKE, ids, listing.started, whole)
    }

    // finds the songs of bare likes, once for all who need them at the same time. they take turns, so whoever needs only the
    // start doesn't wait for the whole list. false when some are still open, and the next read asks for those again.
    // a request has room for fifty, and what [likes] leave of the last one goes to those [ahead], which are needed next
    private suspend fun lookUp(likes: List<Like>, ahead: List<Like> = emptyList()): Boolean {
        while (likes.any { !it.asked }) lookups.withLock {
            (likes + ahead).filterNot { it.asked }.forEach { like ->
                like.song = songs[like.id]
                like.asked = like.song != null || !like.id.matches(TRACK_ID)
            }
            val needed = likes.filterNot { it.asked }
            if (needed.isEmpty()) return true
            if (System.nanoTime() - lookUpFrom < 0) return false
            val open = (needed + ahead.filterNot { it.asked }.take((50 - needed.size % 50) % 50)).chunked(50).take(4)
            // the songs that are known don't wait for a request that hangs
            val answers = withTimeoutOrNull(LOOKUP_MS) { coroutineScope { open.map { async { ask(it) } }.awaitAll() } }
            if (answers == null) restLookups("no answer in time")
            else if (answers.any { it }) unanswered = 0
            // one lost connection says little, but every read would ask again for as long as it stays lost
            else if (++unanswered >= MAX_UNANSWERED) restLookups("no answer $unanswered times in a row")
            if (answers == null || false in answers) return false
        }
        return true
    }

    // whether soundcloud answered. a song its answer lacks isn't asked for again as long as this list is kept
    private suspend fun ask(likes: List<Like>): Boolean {
        val found = try { remember(twice { trackBatch(likes.map { it.id }) }).associateBy { it.id } }
        // these it would refuse again
        catch (_: SoundCloudRefusedException) { emptyMap() }
        catch (e: IOException) {
            // a rate limit, a bot check or an ended login meets every request, a lost connection only this one
            if (e.javaClass != IOException::class.java) restLookups(e.message)
            return false
        }
        likes.forEach { it.song = found[it.id]; it.asked = true }
        return true
    }

    private fun restLookups(why: String?) {
        com.aurora.music.util.AppLog.w("SoundCloud", "liked songs are not looked up for a while: $why")
        lookUpFrom = System.nanoTime() + listingMs * 1_000_000
    }

    // at most 50 at a time. soundcloud leaves out the ones it no longer has
    private suspend fun trackBatch(ids: List<String>): List<Song> {
        val answer = api.get("/tracks?ids=${ids.joinToString(",")}")
        if (!answer.isJsonArray) throw IOException("SoundCloud returned an unreadable response.")
        return answer.asJsonArray.mapNotNull { e -> e.takeIf { it.isJsonObject }?.let { song(it.asJsonObject) } }
    }

    private fun pendingOf(kind: String): Map<String, PendingLike> =
        pending.of(user).filterKeys { it.substringBefore(':') == kind }.mapKeys { it.key.substringAfter(':') }

    // likes soundcloud's own list now agrees with are done; ones it took a while ago but still doesn't list are left to it.
    // what the first pages lack may be further down, so only the whole list agrees with an unlike
    private fun waiting(kind: String, present: Set<String>, started: Long, whole: Boolean): Map<String, PendingLike> {
        val now = System.currentTimeMillis()
        pendingOf(kind).forEach { (id, like) ->
            pending.observed(user, "$kind:$id", like, if (id in present) like.liked else whole && !like.liked, now, started)
        }
        val left = pendingOf(kind)
        if (left.values.any { it.sentAt == 0L } && pending.canSend(user, session.token, verify = false)) startLikeSync()
        return left
    }

    private fun startLikeSync() { background.launch { sync(check = false) } }

    private class Refusal(val like: PendingLike, val cause: SoundCloudRefusedException)

    private suspend fun sync(check: Boolean, allowRetry: Boolean = true): Boolean = pending.sendLock(user).withLock {
        if (pending.waiting(user) == 0) return@withLock true
        if (!pending.canSend(user, session.token, check)) return@withLock false
        var prompt = check && pending.syncStatuses.value[user] == SoundCloudSyncStatus.VERIFICATION_REQUIRED
        // changes soundcloud turned down, which must not hold up the others
        val refused = LinkedHashMap<String, Refusal>()
        var takesChanges = false
        pending.status(user, SoundCloudSyncStatus.SYNCING)
        try {
            while (true) {
                if (!pending.canSend(user, session.token, verify = false)) return@withLock false
                // after a refusal the newest changes show whether soundcloud takes any at all right now, which an item that is gone doesn't tell
                if (!takesChanges && (refused.values.count { !it.cause.gone } > 1 || refused.size >= MAX_REFUSED)) break
                val left = pending.of(user).entries.filter { it.value.sentAt == 0L && refused[it.key]?.like !== it.value }
                val (key, like) = (if (takesChanges || refused.isEmpty()) left.firstOrNull() else left.lastOrNull()) ?: break
                val kind = key.substringBefore(':')
                val id = key.substringAfter(':')
                val path = when (kind) {
                    FOLLOW -> "/me/followings/$id"
                    PLAYLIST_LIKE -> if (id.startsWith(SYSTEM_PLAYLIST)) "/users/$user/system_playlist_likes/$id" else "/users/$user/playlist_likes/$id"
                    else -> "/users/$user/track_likes/$id"
                }
                val method = if (!like.liked) "DELETE" else if (kind == FOLLOW) "POST" else "PUT"
                val withCheck = prompt
                prompt = false
                try { if (withCheck) api.sendWithCheck(method, path) else api.send(method, path) }
                catch (e: SoundCloudRefusedException) { refused[key] = Refusal(like, e); continue }
                takesChanges = true
                pending.settle(user, key, like, like.copy(sentAt = System.currentTimeMillis()))
                if (kind == TRACK_LIKE) listedLikes.updateAndGet { known -> known?.let { if (like.liked) it + id else it - id } }
                listings.clear()
            }
            // a refusal is for good when soundcloud took another change, or when the item is gone and nothing else was refused
            if (!takesChanges) refused.values.firstOrNull { refused.size > 1 || !it.cause.gone }?.let { throw it.cause }
            refused.forEach { (key, refusal) -> pending.settle(user, key, refusal.like) }
            // taking back a like of something that is gone is as good as done
            refused.values.firstOrNull { it.like.liked || !it.cause.gone }?.let { report(it.cause.message.orEmpty()) }
            true
        } catch (e: SoundCloudCheckException) {
            pending.status(user, SoundCloudSyncStatus.VERIFICATION_REQUIRED, session.token)
            false
        } catch (e: MediaAccountExpiredException) {
            pending.status(user, SoundCloudSyncStatus.SIGN_IN_REQUIRED, session.token)
            false
        } catch (e: IOException) {
            val wait = if (e is SoundCloudRateLimitException) e.retryAfterMs ?: SoundCloudPendingLikes.SYNC_GAP_MS else pending.retryDelayMs
            val retry = if (allowRetry) background.launch(start = CoroutineStart.LAZY) { delay(wait); sync(check = false, allowRetry = false) } else null
            pending.postpone(user, session.token, wait, retry)
            false
        } finally {
            pending.finish(user)
        }
    }

    suspend fun verify(): Boolean = !signedIn || sync(check = true)
    override suspend fun librarySongs(limit: Int) = likedSongs(limit)
    override suspend fun songsPage(offset: Int, count: Int) = likedSongs(offset + count).drop(offset)
    override suspend fun starredSongs() = guest?.of(session.type)?.map { localize(it).copy(liked = true) } ?: allSongs().map { it.copy(liked = true) }
    // the list the liked page shows, not /me's likes_count: that counter keeps likes of removed tracks and drifts from the list
    override suspend fun starredCount() = if (!signedIn) guest?.count(session.type) ?: 0 else allSongs().size
    override suspend fun starredIds(): Set<String> = guest?.ids(session.type) ?: coroutineScope {
        val tracks = async { likedIds() }
        val artists = async { allArtists().map { it.id } }
        val collections = async { library().filter { it.string("type").endsWith("-like") }.map { it.obj("playlist").string("id").ifBlank { it.obj("system_playlist").string("urn") } } }
        (tracks.await() + artists.await() + collections.await()).filter { it.isNotBlank() }.toSet()
    }
    // asked for every list on screen, so it goes by the last read of the liked songs instead of reading them all again
    override suspend fun likedSongIds(ids: List<String>): Set<String> {
        guest?.let { return it.ids(session.type).intersect(ids.toSet()) }
        val listed = listedLikes.get() ?: likedIds()
        val waiting = pendingOf(TRACK_LIKE)
        return ids.filterTo(HashSet()) { waiting[it]?.liked ?: (it in listed) }
    }

    override val searchSources = listOf(SearchSourceChoice("soundcloud", "SoundCloud"))

    override suspend fun search(query: String, source: String): SearchResults {
        if (source != SOUNDCLOUD_LONG_FORM) return search(query)
        return coroutineScope {
            val batches = listOf("DJ set", "podcast").map { category ->
                async { longFormTracks("${query.trim()} $category".trim()) }
            }.awaitAll()
            // Alternate the ranked lists so neither sets nor episodes bury the other.
            val tracks = (0 until batches.maxOf { it.size }).flatMap { rank -> batches.mapNotNull { it.getOrNull(rank) } }
            SearchResults(songs = remember(tracks.distinctBy { it.id }))
        }
    }

    private suspend fun longFormTracks(query: String): List<Song> {
        val q = URLEncoder.encode(query, "UTF-8")
        var next = "/search/tracks?q=$q&limit=30"
        val visited = mutableSetOf<String>()
        val tracks = linkedMapOf<String, Song>()
        // Search pages include short uploads and previews. Look ahead a few pages to fill each category.
        while (next.isNotBlank() && visited.size < 3 && visited.add(next)) {
            val page = api.get(next).asJsonObject
            for (item in page.items("collection")) {
                if (isSetOrPodcast(item) && transcoding(item) != null) {
                    song(item)?.let { tracks.putIfAbsent(it.id, it) }
                    if (tracks.size >= 20) return tracks.values.toList()
                }
            }
            next = page.string("next_href")
        }
        return tracks.values.toList()
    }

    override suspend fun search(query: String): SearchResults = if (query.isBlank()) SearchResults() else coroutineScope {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val tracks = async { list("/search/tracks?q=$q&limit=30").mapNotNull(::song) }
        val albums = async { list("/search/albums?q=$q&limit=10").map(::album) }
        val users = async { list("/search/users?q=$q&limit=10").map(::artist) }
        val sets = async { list("/search/playlists_without_albums?q=$q&limit=10").map(::playlist) }
        SearchResults(remember(tracks.await()), albums.await(), users.await(), sets.await())
    }

    // matching an imported track only needs tracks, not the albums, people and sets a search also fetches
    override fun importStages(): List<ImportStage> = listOf(ImportStage(ImportSource.SOUNDCLOUD) { query ->
        if (query.isBlank()) emptyList() else remember(list("/search/tracks?q=${URLEncoder.encode(query.trim(), "UTF-8")}&limit=20").mapNotNull(::song))
    })

    // uploads that play in full: previews and drm-only uploads can't stand in for a song
    suspend fun fullTracks(query: String): List<Song> = if (query.isBlank()) emptyList() else
        list("/search/tracks?q=${URLEncoder.encode(query.trim(), "UTF-8")}&limit=20").filter { transcoding(it) != null }.mapNotNull(::song)

    // the uploads a go+ account gets at 256 kbps
    suspend fun highQualityTracks(query: String): List<Song> = if (query.isBlank()) emptyList() else
        list("/search/tracks?q=${URLEncoder.encode(query.trim(), "UTF-8")}&limit=20").filter { transcoding(it)?.string("quality") == "hq" }.mapNotNull(::song)

    suspend fun resolvePlaylist(url: String): DetailData? {
        val item = api.get("/resolve?url=${URLEncoder.encode(url, "UTF-8")}").asJsonObject
        return if (item.string("kind") == "playlist") detail("playlist", item.string("id")) else null
    }

    override suspend fun songFor(id: String): Song? {
        songs[id]?.let { return it }
        if (!id.matches(Regex("[0-9]+"))) return null
        return song(api.get("/tracks/$id").asJsonObject)?.let(localize)?.also { songs[id] = it }
    }

    override suspend fun radio(seedId: String): List<Song> =
        remember(list("/tracks/$seedId/related?limit=50").mapNotNull(::song)).filter { it.id != seedId }

    // playlists list only their first few tracks in full, the rest are bare ids
    private suspend fun hydrate(entries: List<JsonObject>): List<Song> = coroutineScope {
        val ids = entries.map { it.string("id") }.filter { it.isNotBlank() }
        val known = entries.mapNotNull(::song).associateBy { it.id }
        val loaded = ids.filter { it !in known }.chunked(50).map { chunk ->
            async { trackBatch(chunk) }
        }.awaitAll().flatten().associateBy { it.id }
        remember(ids.mapNotNull { known[it] ?: loaded[it] })
    }

    override suspend fun detail(kind: String, id: String): DetailData? = when (kind) {
        "liked" -> starredSongs().let { DetailData(DetailInfo("Liked Songs", "SoundCloud", "", accentArgbFor("liked"), false, it.size, "Liked"), it) }
        "album", "playlist" -> {
            val set = api.get(if (id.startsWith(SYSTEM_PLAYLIST)) "/system-playlists/$id" else "/playlists/$id").asJsonObject
            val tracks = hydrate(set.items("tracks")).let { list ->
                if (!set.bool("is_album")) list else list.map { it.copy(album = set.string("title"), albumId = id).also { s -> songs[s.id] = s } }
            }
            val owner = set.obj("user").string("username").ifBlank { "SoundCloud" }
            DetailData(DetailInfo(set.string("title"), owner, cover(set).ifBlank { tracks.firstOrNull()?.artworkUrl.orEmpty() }, accentArgbFor(id), false,
                tracks.size, if (set.bool("is_album")) "Album" else "Playlist", description = set.string("description"),
                editableDescription = set.string("description"),
                editable = set.obj("user").string("id") == user && !id.startsWith(SYSTEM_PLAYLIST)), tracks)
        }
        "artist" -> coroutineScope {
            val profile = async { api.get("/users/$id").asJsonObject }
            val top = async { list("/users/$id/toptracks?limit=50").mapNotNull(::song) }
            val albums = async { list("/users/$id/albums?limit=50").map(::album) }
            val uploads = async { list("/users/$id/tracks?limit=50").mapNotNull(::song) }
            val person = profile.await()
            val tracks = remember((top.await() + uploads.await()).distinctBy { it.id })
            DetailData(DetailInfo(person.string("username"), person.string("full_name"), art(person.string("avatar_url")), accentArgbFor(id), true,
                tracks.size, "Artist", description = person.string("description"), followers = person.int("followers_count").toLong()), tracks, albums.await())
        }
        else -> null
    }

    private suspend fun change(method: String, path: String, body: JsonObject? = null): JsonElement {
        if (!signedIn) throw IOException("Sign in to SoundCloud to change playlists.")
        return api.send(method, path, body).also { listings.clear() }
    }

    // a like or follow counts here straight away and reaches soundcloud in the background, whenever its bot check lets it through
    // a follow is the account following the uploader
    override suspend fun followsOnServer(artistId: String) = signedIn
    override suspend fun followedArtists(): List<Artist> = allArtists()

    override suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean {
        guest?.let { return it.setStarred(session.type, id, starred, kind, ::songFor) }
        if (!signedIn) return false
        val key = "${when (kind) { "artist" -> FOLLOW; "album", "playlist" -> PLAYLIST_LIKE; else -> TRACK_LIKE }}:$id"
        withContext(Dispatchers.IO) { pending.set(user, key, PendingLike(starred)) }
        startLikeSync()
        return true
    }

    // only playlists the account owns take new tracks
    override suspend fun playlistsForSong(songId: String) =
        withCovers(library().filter { it.string("type") == "playlist" && !it.obj("playlist").bool("is_album") }.map { playlist(it.obj("playlist")) })

    override suspend fun createPlaylist(name: String) = createPlaylistWithId(name) != null
    override suspend fun createPlaylistWithId(name: String): String? = createPlaylistWithId(name, emptyList())
    override suspend fun createPlaylistWithId(name: String, trackIds: List<String>): String? {
        if (name.isBlank()) return null
        val body = JsonObject().apply { add("playlist", JsonObject().apply {
            addProperty("title", name.trim()); addProperty("sharing", "private"); add("tracks", ids(trackIds))
        }) }
        return change("POST", "/playlists", body).asJsonObject.string("id").takeIf { it.isNotBlank() }
    }

    // soundcloud replaces a playlist's whole track list on every save, so each edit sends the full list back
    private suspend fun saveTracks(id: String, edit: (List<String>) -> List<String>?, title: String? = null, description: String? = null): Boolean {
        val set = api.get("/playlists/$id").asJsonObject
        val current = set.items("tracks").map { it.string("id") }
        if (current.size != set.int("track_count")) throw IOException("SoundCloud returned an incomplete playlist. Please retry.")
        val next = edit(current) ?: return false
        val saved = change("PUT", "/playlists/$id", JsonObject().apply { add("playlist", JsonObject().apply {
            title?.let { addProperty("title", it) }; description?.let { addProperty("description", it) }; add("tracks", ids(next))
        }) }).asJsonObject
        if (saved.has("track_count") && saved.int("track_count") != next.size) throw IOException("SoundCloud did not save this playlist. Please retry.")
        covers.remove(id)
        return true
    }

    override suspend fun updatePlaylist(id: String, name: String?, comment: String?) =
        if (name == null && comment == null) true else saveTracks(id, { it }, name?.trim()?.takeIf { it.isNotBlank() }, comment)
    // soundcloud can replace a cover but has no way to take one off again
    override suspend fun playlistCoverHome(id: String, shown: String) = if (session.isGuest) CoverHome() else CoverHome(session.type)

    override suspend fun setPlaylistCover(id: String, image: CoverImage?): Boolean {
        if (image == null || session.isGuest) return false
        change("PUT", "/playlists/soundcloud:playlists:$id/artwork", JsonObject().apply { addProperty("image_data", Base64.getEncoder().encodeToString(image.jpeg)) })
        covers.remove(id)
        return true
    }

    override suspend fun addToPlaylist(playlistId: String, trackIds: List<String>) =
        trackIds.isEmpty() || saveTracks(playlistId, { it + trackIds })
    // every occurrence goes, and a removal that matched nothing is not reported as done
    override suspend fun removeFromPlaylist(playlistId: String, trackIds: List<String>) =
        saveTracks(playlistId, { current -> current.filterNot { it in trackIds }.takeIf { it.size < current.size } })
    override suspend fun deletePlaylist(id: String): Boolean { change("DELETE", "/playlists/$id"); return true }

    // the web player adds each played track to the account's history the same way
    override suspend fun scrobble(id: String) {
        if (signedIn && id.matches(Regex("[0-9]+"))) api.send("POST", "/me/play-history", JsonObject().apply { addProperty("track_urn", "soundcloud:tracks:$id") })
    }

    // history is built from the web player's play event as a play starts; sent off the report queue, whose 8 s cap a cold hidden page overruns
    override suspend fun reportPlayback(report: PlaybackReport) {
        if (report.event != PlaybackReportEvent.START || !signedIn || !report.song.id.matches(TRACK_ID)) return
        background.launch {
            try {
                api.send("POST", "/me", playEvent(api.get("/tracks/${report.song.id}").asJsonObject, user, report.positionMs))
                scrobble(report.song.id)
            } catch (e: Exception) { com.aurora.music.util.AppLog.w("SoundCloud", "play history failed: ${e.message}") }
        }
    }

    override fun supportsComments(song: Song) = song.id.matches(Regex("[0-9]+"))

    // popular tracks carry thousands; the newest thousand are plenty to scatter along the waveform
    override suspend fun comments(song: Song, source: ServerType, page: Any?): CommentPage? {
        if (source != ServerType.SOUNDCLOUD || !supportsComments(song)) return null
        val out = mutableListOf<TrackComment>()
        val seen = hashSetOf<String>()
        var next: String? = "/tracks/${song.id}/comments?threaded=0&filter_replies=0&limit=200"
        while (next != null && out.size < 1000) {
            val page = api.get(next).asJsonObject
            out += page.items("collection").mapNotNull(::comment)
            next = page.string("next_href").takeIf { it.isNotBlank() && seen.add(it) }
        }
        return CommentPage(out.sortedBy { it.timestampMs })
    }

    override suspend fun postComment(song: Song, source: ServerType, body: String, timestampMs: Long): TrackComment? {
        if (!canPostComments(song, source)) return null
        // the web player posts comments form-encoded and unwrapped, and json gets a 400
        return comment(api.send("POST", "/tracks/${song.id}/comments", form = mapOf("body" to body, "timestamp" to timestampMs.toString())).asJsonObject)
    }

    override fun supportsReposts(id: String) = signedIn && id.matches(Regex("[0-9]+"))

    // the web player keeps the account's reposts as pages of bare track ids
    override suspend fun isReposted(id: String): Boolean {
        if (!supportsReposts(id)) return false
        val seen = hashSetOf<String>()
        var next: String? = "/me/track_reposts/ids?limit=200"
        while (next != null) {
            val page = api.get(next).asJsonObject
            if (page.array("collection").any { it.isJsonPrimitive && it.asString == id }) return true
            next = page.string("next_href").takeIf { it.isNotBlank() && seen.add(it) }
        }
        return false
    }

    override suspend fun setReposted(id: String, reposted: Boolean): Boolean {
        if (!supportsReposts(id)) return false
        api.send(if (reposted) "PUT" else "DELETE", "/me/track_reposts/$id")
        return true
    }

    /** a signed hls link, or null when soundcloud only offers a preview or an encrypted stream */
    suspend fun playbackUrl(id: String): String? {
        require(id.matches(Regex("[0-9]+")))
        val track = api.get("/tracks/$id").asJsonObject
        val pick = transcoding(track) ?: return null
        val auth = URLEncoder.encode(track.string("track_authorization"), "UTF-8")
        return api.get("${pick.string("url")}?track_authorization=$auth").asJsonObject.string("url").takeIf { it.startsWith("https://") }
    }
    override suspend fun serverLyrics(song: Song): Lyrics? = null
    override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean) = sentinel(songId)

    override val linksSongs: Boolean get() = true
    // the page lives at the uploader's and the track's names, which only the track itself carries
    override suspend fun songLink(song: Song): String? = song.id.takeIf { it.matches(Regex("[0-9]+")) }
        ?.let { item("/tracks/$it")?.string("permalink_url")?.takeIf { url -> url.startsWith("https://soundcloud.com/") } }
    override fun linksCollection(kind: String, id: String): Boolean =
        kind == "album" && id.matches(TRACK_ID) || kind == "playlist" && (id.matches(TRACK_ID) || id.startsWith(SYSTEM_PLAYLIST))
    // asked for anew each time, since its owner can hide or rename it at any moment
    override suspend fun collectionLink(kind: String, id: String): String? {
        if (!linksCollection(kind, id)) return null
        val set = api.get(if (id.startsWith(SYSTEM_PLAYLIST)) "/system-playlists/$id" else "/playlists/$id?representation=mini").asJsonObject
        val hidden = set.string("sharing") == "private" || set.string("is_public") == "false" || set.obj("made_for").size() > 0
        return set.string("permalink_url").takeIf { !hidden && it.startsWith("https://soundcloud.com/") }
    }

    // the hls stream is joined into one file; previews and drm-only tracks save their youtube match instead
    override suspend fun downloadUrl(songId: String, maxBitrate: Int, lossless: Boolean): String {
        playbackUrl(songId)?.let { return it }
        val song = songFor(songId) ?: throw IOException("SoundCloud could not find this item.")
        return "aurora-yt://sc$songId?q=${URLEncoder.encode("${song.title} ${song.artist}".trim(), "UTF-8")}&dur=${song.durationSec}"
    }
    override fun coverArtUrl(id: String, size: Int) = songs[id]?.artworkUrl.orEmpty()

    companion object {
        // the only ids a guest like can be looked up by; one from another source never reaches this account
        private val TRACK_ID = Regex("[0-9]+")
        private const val SYSTEM_PLAYLIST = "soundcloud:system-playlists:"
        private const val TRACK_LIKE = "track"
        private const val FOLLOW = "artist"
        private const val PLAYLIST_LIKE = "playlist"
        // soundcloud hands out at most 200 at a time, so this many still come within the wait a merged library allows
        private const val MAX_LISTED = 20_000
        private const val MAX_PAGES = 500
        private const val MAX_REFUSED = 5
        private const val MAX_UNANSWERED = 3
        private const val LOOKUP_MS = 8_000L

        fun sentinel(id: String) = "aurora-sc://track/$id"

        private fun isSetOrPodcast(track: JsonObject): Boolean {
            val duration = track.int("full_duration").takeIf { it > 0 } ?: track.int("duration")
            if (duration / 1000 >= LongForm.MIN_SEC) return true
            return listOf("track_type", "genre", "tag_list").any { SET_OR_PODCAST.containsMatchIn(track.string(it)) }
        }
        private val SET_OR_PODCAST = Regex("""\b(?:podcasts?|dj[ -]?(?:set|mix)(?:es|s)?)\b""", RegexOption.IGNORE_CASE)

        private val PRESETS = listOf("aac_160k", "aac_96k", "abr_sq", "mp3_1_0", "mp3_0_1")
        private fun ids(values: List<String>) = JsonArray().apply { values.forEach { add(it.toLongOrNull() ?: return@forEach) } }

        // previews and drm streams are never picked; a go+ account gets the high quality one first
        fun transcoding(track: JsonObject): JsonObject? = track.obj("media").items("transcodings")
            .filter { !it.bool("snipped") && it.obj("format").string("protocol") in setOf("hls", "progressive") && it.string("url").isNotBlank() }
            .sortedWith(compareBy({ it.string("quality") != "hq" }, { PRESETS.indexOf(it.string("preset")).let { i -> if (i < 0) PRESETS.size else i } }))
            .firstOrNull()

        // one browser's ids, as the web player keeps them
        private val ANONYMOUS_ID = List(4) { (100_000..999_999).random() }.joinToString("-")
        private val PLAY_SESSION = java.util.UUID.randomUUID().toString().uppercase()

        // the web player's audio play event; the track's own authorization names the listener
        fun playEvent(track: JsonObject, user: String, positionMs: Long, now: Long = System.currentTimeMillis()): JsonObject {
            val coding = transcoding(track)
            val payload = JsonObject().apply {
                addProperty("page_name", "stream:main")
                addProperty("source", "stream")
                addProperty("track_length", track.int("full_duration").takeIf { it > 0 } ?: track.int("duration"))
                addProperty("track_authorization", track.string("track_authorization"))
                addProperty("player_type", "MaestroHLSMSE")
                addProperty("preset", coding?.string("preset")?.ifBlank { null } ?: "aac_160k")
                addProperty("quality", coding?.string("quality")?.ifBlank { null } ?: "sq")
                addProperty("audio_quality_mode", "standard")
                addProperty("app_state", "foreground")
                addProperty("action", "play")
                addProperty("trigger", "manual")
                addProperty("policy", track.string("policy"))
                addProperty("monetization_model", track.string("monetization_model"))
                addProperty("query_position", 0)
                addProperty("queue_id", java.util.UUID.randomUUID().toString())
                addProperty("queue_source_id", java.util.UUID.randomUUID().toString())
                addProperty("track", "soundcloud:tracks:${track.string("id")}")
                addProperty("track_owner", "soundcloud:users:${track.obj("user").string("id").ifBlank { track.string("user_id") }}")
                addProperty("playhead_position", positionMs)
                addProperty("anonymous_id", ANONYMOUS_ID)
                addProperty("client_id", 46941)
                addProperty("ts", now)
                addProperty("url", track.string("permalink_url").ifBlank { SoundCloudClient.WEB })
                addProperty("session_id", PLAY_SESSION)
                addProperty("user", "soundcloud:users:$user")
            }
            val event = JsonObject().apply { addProperty("event", "audio"); addProperty("version", "v1.27.47"); add("payload", payload) }
            return JsonObject().apply { add("events", JsonArray().apply { add(event) }) }
        }

        // the api links 100px art, the same file comes in 500px
        fun art(url: String) = url.replace("-large.", "-t500x500.")
        private fun art(item: JsonObject) = art(item.string("artwork_url").ifBlank { item.string("calculated_artwork_url") })
        // sets without their own art show their first track's, as on soundcloud
        private fun cover(set: JsonObject) = art(set).ifBlank { set.items("tracks").firstNotNullOfOrNull(::song)?.artworkUrl.orEmpty() }

        // the upload date stands in for a release date that was never filled in
        private fun year(item: JsonObject) = item.string("release_date").ifBlank { item.string("published_at") }.ifBlank { item.string("created_at") }.take(4).toIntOrNull() ?: 0

        // bare id stubs carry no title and are skipped
        fun song(t: JsonObject): Song? {
            val id = t.string("id")
            val title = t.string("title")
            if (id.isBlank() || title.isBlank()) return null
            val user = t.obj("user")
            val meta = t.obj("publisher_metadata")
            return Song(id, title, meta.string("artist").ifBlank { user.string("username") }, meta.string("album_title"),
                art(t.string("artwork_url").ifBlank { user.string("avatar_url") }),
                (t.int("full_duration").takeIf { it > 0 } ?: t.int("duration")) / 1000,
                explicit = meta.bool("explicit"), accentArgb = accentArgbFor(id), streamUrl = sentinel(id),
                artistId = user.string("id"), genre = t.string("genre"), year = year(t))
        }

        fun album(p: JsonObject) = Album(p.string("id"), p.string("title"), p.obj("user").string("username"), cover(p),
            year(p),
            p.int("track_count"), p.int("duration") / 1000, p.string("set_type"))

        fun playlist(p: JsonObject): Playlist {
            val id = p.string("urn").takeIf { it.startsWith(SYSTEM_PLAYLIST) } ?: p.string("id")
            return Playlist(id, p.string("title"), p.obj("user").string("username").ifBlank { p.string("short_description") }, cover(p),
                p.int("track_count").takeIf { it > 0 } ?: p.array("tracks").size(), accentArgbFor(id))
        }

        fun artist(u: JsonObject) = Artist(u.string("id"), u.string("username"), art(u.string("avatar_url")), 0)

        fun comment(c: JsonObject): TrackComment? {
            val id = c.string("id")
            val body = c.string("body").trim()
            if (id.isBlank() || body.isBlank()) return null
            val user = c.obj("user")
            return TrackComment(id, body, c.int("timestamp").toLong(), user.string("username"), art(user.string("avatar_url")))
        }

        private fun collection(item: JsonObject): HomeFeedItem? = when (item.string("kind")) {
            "track" -> song(item)?.let(HomeFeedItem::Track)
            "user" -> HomeFeedItem.Performer(artist(item))
            "playlist" -> if (item.bool("is_album")) HomeFeedItem.Record(album(item)) else HomeFeedItem.Collection(playlist(item))
            "system-playlist" -> HomeFeedItem.Collection(playlist(item))
            else -> null
        }

        private fun JsonObject.items(key: String) = array(key).filter { it.isJsonObject }.map { it.asJsonObject }
        private fun JsonObject.int(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isNumber }?.asInt ?: 0
        private fun JsonObject.bool(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isBoolean }?.asBoolean ?: false

        /** the signed-in account behind an oauth token: id, display name, avatar */
        suspend fun profile(api: SoundCloudTransport): Triple<String, String, String> {
            val me = api.get("/me").asJsonObject
            val id = me.string("id")
            if (id.isBlank()) throw IOException("Sign in to SoundCloud, then try connecting again.")
            return Triple(id, me.string("username").ifBlank { me.string("permalink") }, art(me.string("avatar_url")))
        }
    }
}
