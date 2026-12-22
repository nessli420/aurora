package com.aurora.music.data

import com.aurora.music.data.remote.AudiobookshelfClient
import com.aurora.music.data.remote.ShelfItemIds
import com.aurora.music.data.remote.obj
import com.aurora.music.data.remote.string
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.DetailInfo
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenPart
import com.aurora.music.util.accentArgbFor
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import java.util.concurrent.ConcurrentHashMap

class AudiobookshelfBackend(override val session: Session, private val localize: (Song) -> Song = { it }) : MediaBackend {
    private val client = AudiobookshelfClient(session)
    private val api = client.api
    // A position sent after a finished mark undoes it, so the two never overlap, and what was playing
    // when it was marked stops counting until it's started again.
    private val progressOrder = Mutex()
    private val finishedAtMs = HashMap<Pair<String, String>, Long>()

    override suspend fun ping(): Boolean = client.me().string("id").isNotBlank()

    private suspend fun libraries() = api.libraries().rows("libraries").filter { it.string("mediaType") in setOf("book", "podcast") }

    private class ItemPage(val items: List<Pair<String, Album?>>, val total: Int?)
    // What every step of one walk through the songs needs again: which items there are, and the listener's places.
    private class Walk(val libraries: List<String>) {
        val pages = ConcurrentHashMap<Pair<String, Int>, ItemPage>()
        @Volatile var progress: Map<Pair<String, String>, JsonObject>? = null
        @Volatile var usedAt = System.nanoTime()
    }
    @Volatile private var walk: Walk? = null
    private suspend fun newWalk() = Walk(libraries().map { it.string("id") })

    override suspend fun home(): HomeData {
        val shelves = linkedMapOf("book" to mutableListOf<HomeFeedItem>(), "podcast" to mutableListOf())
        for (library in libraries()) {
            val shelf = shelves.getValue(library.string("mediaType"))
            val page = api.items(library.string("id"), 0, 20)
            shelf += page.rows("results").mapNotNull { ShelfItem(it, client).album()?.let(HomeFeedItem::Record) }
        }
        val sections = shelves.mapNotNull { (type, items) ->
            if (items.isEmpty()) null else HomeFeedSection("abs-$type", if (type == "book") "Audiobooks" else "Podcasts", items = items)
        }
        return HomeData(sections = sections)
    }

    // The list endpoint returns summaries. Fetch audio files in batches only for items needed by the song list.
    private suspend fun visitPages(walk: Walk, visit: suspend (List<Album>) -> Boolean) {
        for (library in walk.libraries) {
            var number = 0
            val seen = hashSetOf<String>()
            do {
                val page = walk.pages.getOrPut(library to number) {
                    val response = api.items(library, number, PAGE_SIZE)
                    ItemPage(response.rows("results").map { it.string("id") to ShelfItem(it, client).album() }, response.string("total").toIntOrNull())
                }
                number++
                val fresh = page.items.filter { (id, _) -> id.isNotBlank() && seen.add(id) }
                if (fresh.isEmpty()) break
                if (!visit(fresh.mapNotNull { it.second })) return
                if (page.total != null && seen.size >= page.total || page.total == null && page.items.size < PAGE_SIZE) break
            } while (true)
        }
    }

    override suspend fun allAlbums(): List<Album> = readPages { albums -> visitPages(newWalk()) { page -> albums.addAll(page); true } }

    override suspend fun allSongs(): List<Song> = songsPage(0, Int.MAX_VALUE)
    override suspend fun librarySongs(limit: Int): List<Song> = songsPage(0, limit)
    override suspend fun songsPage(offset: Int, count: Int): List<Song> {
        if (count <= 0 || offset < 0) return emptyList()
        val result = mutableListOf<Song>()
        var skip = offset
        // One that starts over always sees what is new on the server.
        val walk = walk?.takeIf { offset > 0 && System.nanoTime() - it.usedAt < WALK_KEPT_NS } ?: newWalk().also { walk = it }
        val progress = walk.progress ?: userProgress().also { if (it.isNotEmpty()) walk.progress = it }
        visitPages(walk) { albums ->
            // Skip complete leading items by their server counts before expanding any media files.
            val needed = albums.dropWhile { album ->
                if (album.songCount > 0 && skip >= album.songCount) {
                    skip -= album.songCount
                    true
                } else false
            }.map { it.id }
            for (ids in needed.chunked(20)) {
                val expanded = api.expand(ShelfItemIds(ids)).rows("libraryItems").associateBy { it.string("id") }
                for (id in ids) {
                    val tracks = expanded[id]?.let { ShelfItem(it, client).tracks(progress) }.orEmpty()
                    val ignored = minOf(skip, tracks.size)
                    skip -= ignored
                    result += tracks.drop(ignored).take(count - result.size).map(localize)
                    if (result.size >= count) return@visitPages false
                }
            }
            true
        }
        walk.usedAt = System.nanoTime()
        if (result.size < count && this.walk === walk) this.walk = null
        return result
    }

    override suspend fun search(query: String): SearchResults {
        if (query.isBlank()) return SearchResults()
        val albums = mutableListOf<Album>()
        val episodes = mutableListOf<JsonObject>()
        for (library in libraries()) {
            val type = library.string("mediaType")
            val results = api.search(library.string("id"), query.trim())
            albums += results.rows(type).mapNotNull { ShelfItem(it.obj("libraryItem"), client).album() }
            episodes += results.rows("episodes").map { it.obj("libraryItem") }
        }
        val progress = if (episodes.isEmpty()) emptyMap() else userProgress()
        val songs = episodes.mapNotNull { ShelfItem(it, client).episode(it.obj("recentEpisode"), progress) }
        return SearchResults(albums = albums.distinctBy { it.id }, songs = songs.distinctBy { it.id }.map(localize))
    }

    // A show contains independent progress per episode. The expanded book already includes its own position.
    private suspend fun userProgress(): Map<Pair<String, String>, JsonObject> = try {
        client.me().rows("mediaProgress").associateBy { it.string("libraryItemId") to it.string("episodeId") }
    } catch (e: CancellationException) { throw e }
      catch (_: java.io.IOException) { emptyMap() }
      catch (_: HttpException) { emptyMap() }

    override suspend fun detail(kind: String, id: String): DetailData? {
        if (kind != "album" || id.isBlank()) return null
        val item = ShelfItem(api.item(id), client)
        val album = item.album() ?: return null
        val tracks = item.tracks(if (item.isPodcast) userProgress() else emptyMap()).map(localize)
        return DetailData(DetailInfo(album.title, album.artist, album.artworkUrl, accentArgbFor(album.id), false,
            tracks.size, album.releaseType, description = item.description, statsLine = true, editable = false), tracks)
    }

    override suspend fun songFor(id: String): Song? {
        val ref = ShelfTrackId.parse(id, client.account) ?: return null
        return detail("album", ref.item)?.tracks?.find { it.id == id }
    }

    override fun streamUrl(songId: String, maxBitrate: Int, lossless: Boolean): String =
        ShelfTrackId.parse(songId, client.account)?.let { client.mediaUrl(it.item, it.file) }.orEmpty()

    override fun coverArtUrl(id: String, size: Int): String = client.mediaUrl(ShelfTrackId.parse(id, client.account)?.item ?: id)

    override suspend fun spokenPlace(songId: String, part: SpokenPart): SpokenPart? =
        ShelfTrackId.parse(songId, client.account)?.let { progress(it) }?.let(part::at)

    private suspend fun progress(ref: ShelfTrackId): JsonObject? = client.me().rows("mediaProgress")
        .find { it.string("libraryItemId") == ref.item && it.string("episodeId") == ref.episode }

    override suspend fun reportPlayback(report: PlaybackReport) {
        if (!report.savesPlace) return
        val ref = ShelfTrackId.parse(report.song.id, client.account) ?: return
        val part = report.song.spokenPart ?: return
        val total = part.totalDurationMs.takeIf { it > 0 } ?: return
        val position = (part.startMs + report.positionMs.coerceIn(0, part.durationMs)).coerceIn(0, total)
        val finished = report.event == PlaybackReportEvent.STOP && part.startMs + part.durationMs >= total - 1 &&
            total - position <= minOf(1000L, total / 100)
        val body = JsonObject().apply {
            addProperty("currentTime", position / 1000.0)
            addProperty("duration", total / 1000.0)
            addProperty("progress", position.toDouble() / total)
            // ABS otherwise finishes any update with under ten seconds left, even a paused short episode.
            if (finished) addProperty("isFinished", true) else addProperty("markAsFinishedTimeRemaining", 0)
        }
        progressOrder.withLock {
            if (report.startedAtMs <= (finishedAtMs[ref.item to ref.episode] ?: -1)) return
            // A player that closes hours after its pause, or a phone that was offline, tells its place late. Heard further
            // on another device since, that one stays.
            val heardAt = report.heardAtMs?.takeIf { System.currentTimeMillis() - it > LATE_MS }
            if (heardAt != null && (progress(ref)?.string("lastUpdate")?.toLongOrNull() ?: 0) >= heardAt) return
            save(ref, body)
        }
    }

    override suspend fun setSpokenFinished(songId: String, finished: Boolean): Boolean {
        val ref = ShelfTrackId.parse(songId, client.account) ?: return false
        progressOrder.withLock {
            save(ref, JsonObject().apply {
                addProperty("isFinished", finished)
                // one listened to the end would otherwise pick up again in its last seconds
                if (!finished && listenedToEnd(ref)) { addProperty("currentTime", 0); addProperty("progress", 0) }
            })
            if (finished) finishedAtMs[ref.item to ref.episode] = System.currentTimeMillis() else finishedAtMs -= ref.item to ref.episode
        }
        return true
    }

    private suspend fun save(ref: ShelfTrackId, body: JsonObject) {
        val result = if (ref.episode.isEmpty()) api.bookProgress(ref.item, body) else api.episodeProgress(ref.item, ref.episode, body)
        if (!result.isSuccessful) throw HttpException(result)
        walk?.progress = null
    }

    private suspend fun listenedToEnd(ref: ShelfTrackId): Boolean {
        val saved = userProgress()[ref.item to ref.episode] ?: return false
        val position = saved.string("currentTime").toDoubleOrNull() ?: return false
        val total = saved.string("duration").toDoubleOrNull()?.takeIf { it > 0 } ?: return false
        return total - position <= maxOf(30.0, total / 100)
    }

    override fun likesLocally(id: String): Boolean = true
    override suspend fun allArtists(): List<Artist> = emptyList()
    override suspend fun allPlaylists(): List<Playlist> = emptyList()
    override suspend fun starredCount(): Int = 0
    override suspend fun starredSongs(): List<Song> = emptyList()
    override suspend fun starredIds(): Set<String> = emptySet()
    override suspend fun setStarred(id: String, starred: Boolean, kind: String): Boolean = false
    override suspend fun createPlaylist(name: String): Boolean = false
    override suspend fun updatePlaylist(id: String, name: String?, comment: String?): Boolean = false
    override suspend fun deletePlaylist(id: String): Boolean = false
    override suspend fun radio(seedId: String): List<Song> = emptyList()
    override suspend fun scrobble(id: String) = Unit
    override suspend fun serverLyrics(song: Song): Lyrics? = null

    private companion object {
        const val PAGE_SIZE = 100
        const val LATE_MS = 60_000L
        const val WALK_KEPT_NS = 60_000_000_000L
    }
}
