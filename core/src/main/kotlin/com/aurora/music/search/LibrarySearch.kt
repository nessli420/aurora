package com.aurora.music.search

import com.aurora.music.data.MusicRepository
import com.aurora.music.data.SearchResults
import com.aurora.music.data.SearchSourceChoice
import com.aurora.music.data.ServerType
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
    private val clock: () -> Long = System::currentTimeMillis,
) : SearchBackend {
    private class Loaded(val key: Any, val index: SearchIndex, val at: Long)

    @Volatile private var loaded: Loaded? = null
    private var loading: Pair<Any, Deferred<SearchIndex>>? = null
    private var scan: Job? = null
    @Volatile private var stale = false

    init {
        scope.launch { repository.playlistChanges.collect { stale = true } }
    }

    private fun key(): Any = repository.searchLibraryKey to epoch()

    override val sources get() = repository.searchSources
    override val offline get() = repository.isOffline
    override fun catalogue(source: String) = repository.searchedCatalogue(source)

    override fun readyIndex(): SearchIndex? {
        val held = loaded?.takeIf { it.key == key() } ?: return null
        // an empty library is more often a server that didn't answer than one without songs
        val lasts = if (held.index.songs.isEmpty()) EMPTY_MS else FRESH_MS
        if (stale || clock() - held.at > lasts) load()
        return held.index
    }

    override suspend fun index(): SearchIndex = readyIndex() ?: load().await()

    override fun warm() { if (readyIndex() == null) load() }

    @Synchronized private fun load(): Deferred<SearchIndex> {
        val key = key()
        loading?.takeIf { it.first == key && !it.second.isCompleted }?.let { return it.second }
        stale = false
        return scope.async(Dispatchers.Default) {
            val held = repository.searchLibrary()
            val index = SearchIndex(held.songs, held.albums, held.artists, held.playlists)
            if (key == key()) { loaded = Loaded(key, index, clock()); readLyrics(index) }
            index
        }.also { loading = key to it }
    }

    private fun readLyrics(index: SearchIndex) {
        scan?.cancel()
        scan = scope.launch(Dispatchers.IO) { lyrics.scan(index.songs) }
    }

    override suspend fun ask(text: String, source: String) = repository.search(text, source)
    override suspend fun withDurations(results: SearchResults) = repository.enrichSearchDurations(results)
    override fun savedLyrics(phrase: String, scattered: Boolean) = lyrics.find(phrase, scattered)
    override suspend fun lyricsOnline(phrase: String): List<LyricMatch> = if (offline) emptyList() else
        runInterruptible(Dispatchers.IO) { genius().byLyrics(phrase) }.map { LyricMatch(it.title, it.artist, it.line) }

    private companion object {
        const val FRESH_MS = 10 * 60_000L
        const val EMPTY_MS = 20_000L
    }
}
