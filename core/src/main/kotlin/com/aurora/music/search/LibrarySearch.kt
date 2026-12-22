package com.aurora.music.search

import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.SearchResults
import com.aurora.music.data.SearchSourceChoice
import com.aurora.music.data.ServerType
import com.aurora.music.data.mergeNamespace
import com.aurora.music.data.remote.GeniusClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

const val SAVED_LYRICS = "saved-lyrics.txt"

// what a search can ask; the controller decides when
interface SearchBackend {
    val sources: List<SearchSourceChoice>
    val offline: Boolean
    // the streaming catalogue behind a source, or null for your own library
    fun catalogue(source: String): ServerType?
    // your library in memory; what is there already comes back at once, else null until [index] has loaded it
    fun readyIndex(): SearchIndex?
    suspend fun index(): SearchIndex
    // starts loading it ahead of the first search
    fun warm()
    suspend fun ask(text: String, source: String): SearchResults
    suspend fun withDurations(results: SearchResults): SearchResults
    // one entry for what several merged sources have
    fun distinct(results: SearchResults): SearchResults = results
    // songs as they would play now: the quality limit and the downloads may have changed since the library was read
    fun current(results: SearchResults): SearchResults = results
    // [scattered] also takes the songs that only have all the words somewhere
    fun savedLyrics(phrase: String, scattered: Boolean = true): List<LyricMatch>
    suspend fun lyricsOnline(phrase: String): List<LyricMatch>
}

class LibrarySearch(
    private val repository: MusicRepository,
    private val lyrics: SavedLyrics,
    private val genius: () -> GeniusClient,
    private val scope: CoroutineScope,
    // moves on when accounts or files change under the same library
    private val epoch: () -> Any? = { null },
    private val maxBitrate: () -> Int = { 0 },
    private val clock: () -> Long = System::currentTimeMillis,
) : SearchBackend {
    // [doubted] is how much the last read brought, where that was too little to go by before a second one agrees
    private class Loaded(val key: Any, val index: SearchIndex, val at: Long, val lasts: Long, val tagEdits: Int, val doubted: List<Int>? = null)
    private class Slot { @Volatile var held: Loaded? = null; @Volatile var playlistsChanged = false; var loading: Pair<Any, Deferred<SearchIndex>>? = null }

    private val online = Slot()
    // the downloads have a place of their own, so a short loss of the connection doesn't cost what was read before it
    private val downloads = Slot()
    private val slot: Slot get() = if (repository.isOffline) downloads else online
    private var scan: Job? = null

    init {
        scope.launch { repository.playlistChanges.collect { online.playlistsChanged = true; downloads.playlistsChanged = true } }
    }

    private fun key(): Any = repository.searchLibraryKey to epoch()

    override val sources get() = repository.searchSources
    override val offline get() = repository.isOffline
    override fun catalogue(source: String) = repository.searchedCatalogue(source)

    override fun readyIndex(): SearchIndex? {
        val slot = slot
        val held = slot.held?.takeIf { it.key == key() } ?: return null
        // tags edited here show up within minutes, without a read for every song of an album
        val lasts = if (held.tagEdits == repository.tagEdits) held.lasts else minOf(held.lasts, PARTLY_MS)
        if (clock() - held.at > lasts) load() else if (slot.playlistsChanged) loadPlaylists(slot, held)
        return held.index
    }

    override suspend fun index(): SearchIndex = readyIndex() ?: load().await()

    override fun warm() { if (readyIndex() == null) load() }

    @Synchronized private fun load(): Deferred<SearchIndex> {
        val slot = slot
        val key = key()
        slot.loading?.takeIf { it.first == key && !it.second.isCompleted }?.let { return it.second }
        slot.playlistsChanged = false
        val tagEdits = repository.tagEdits
        return scope.async(Dispatchers.Default) {
            val read = repository.searchLibrary(MOST_SONGS)
            val index = SearchIndex(read.songs, read.albums, read.artists, read.playlists)
            if (key != key()) return@async index
            val old = slot.held?.takeIf { it.key == key }
            val sizes = sizes(index)
            val shrunk = old != null && sizes(old.index).withIndex().any { (i, size) -> sizes[i] < size - size / 10 }
            val doubted = (shrunk || looksCut(read)) && sizes != old?.doubted
            val lasts = when {
                // an empty library is more often a server that didn't answer than one without songs
                index.songs.isEmpty() -> EMPTY_MS
                doubted -> DOUBT_MS
                !allAnswered(read) -> PARTLY_MS
                else -> FRESH_MS
            }
            val kept = old?.index?.takeIf { shrunk && doubted } ?: index
            slot.held = Loaded(key, kept, clock(), lasts, tagEdits, sizes.takeIf { doubted })
            if (kept === index) readLyrics(index)
            kept
        }.also { slot.loading = key to it }
    }

    private fun sizes(index: SearchIndex) = listOf(index.songs.size, index.albums.size, index.artists.size, index.playlists.size)

    // a request that failed looks like the end of a list, so the parts of a read have to add up before it is kept for hours
    private fun looksCut(read: SearchResults): Boolean = read.songs.size < minOf(read.albums.sumOf { it.songCount }, MOST_SONGS) * 4 / 5 ||
        read.albums.isEmpty() && read.songs.any { it.albumId.isNotBlank() } || read.artists.isEmpty() && read.songs.any { it.artistId.isNotBlank() }

    // a merged server out of reach, such as the one at home, leaves nothing to miss it by
    private fun allAnswered(read: SearchResults): Boolean {
        val answered = read.songs.mapTo(HashSet()) { it.id.substringBefore(MERGE_NAMESPACE_SEP) }
        return repository.mergedSources.all { it.session.type == ServerType.LOCAL || it.session.type.isCatalogue || mergeNamespace(it.session) in answered }
    }

    // an edited playlist changes nothing about the songs, so those aren't read again
    @Synchronized private fun loadPlaylists(slot: Slot, held: Loaded) {
        if (slot.loading?.second?.isCompleted == false) return
        slot.playlistsChanged = false
        slot.loading = held.key to scope.async(Dispatchers.Default) {
            val old = held.index
            val playlists = repository.searchPlaylists()
            // the connection went in the meantime, so they are asked for again once it is back
            if (held.key != key()) return@async old.also { slot.playlistsChanged = true }
            // none where there were several is a request that failed, so all of it is read again soon
            slot.held = if (playlists.isEmpty() && old.playlists.size > 1) Loaded(held.key, old, clock(), DOUBT_MS, held.tagEdits, held.doubted)
                else Loaded(held.key, SearchIndex(old.songs, old.albums, old.artists, playlists), held.at, held.lasts, held.tagEdits, held.doubted)
            old
        }
    }

    private fun readLyrics(index: SearchIndex) {
        scan?.cancel()
        scan = scope.launch(Dispatchers.IO) { lyrics.scan(index.songs) }
    }

    override suspend fun ask(text: String, source: String) = repository.search(text, source)
    override suspend fun withDurations(results: SearchResults) = repository.enrichSearchDurations(results)
    override fun distinct(results: SearchResults) = repository.distinct(results)
    override fun current(results: SearchResults): SearchResults {
        val limit = maxBitrate()
        return results.copy(songs = results.songs.map { repository.withCurrentAddress(it, limit) })
    }
    override fun savedLyrics(phrase: String, scattered: Boolean) = lyrics.find(phrase, scattered)
    override suspend fun lyricsOnline(phrase: String): List<LyricMatch> = if (offline) emptyList() else
        runInterruptible(Dispatchers.IO) { genius().byLyrics(phrase) }.map { LyricMatch(it.title, it.artist, it.line) }

    private companion object {
        const val FRESH_MS = 6 * 60 * 60_000L
        const val PARTLY_MS = 10 * 60_000L
        // a merged library leaves a source that failed alone for a minute
        const val DOUBT_MS = 90_000L
        const val EMPTY_MS = 20_000L
        const val MOST_SONGS = 50_000
    }
}
