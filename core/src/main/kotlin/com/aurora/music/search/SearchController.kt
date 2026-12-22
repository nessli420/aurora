package com.aurora.music.search

import com.aurora.music.data.SearchResults
import com.aurora.music.data.ServerType
import com.aurora.music.viewmodel.SearchUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SearchNote {
    // the catalogue gives songs no year, so only albums are left
    ALBUM_YEARS_ONLY,
    // length is only checked on what the catalogue sent back
    LENGTH_AFTERWARDS,
    // the catalogue can't look through lyrics
    NO_LYRICS,
    // the catalogue matches lyrics in its own way, among titles and names
    LYRICS_ITS_WAY,
    // a catalogue has to be asked for something
    NEEDS_WORDS,
    // songs have no year there and albums no length, so nothing can pass both
    YEAR_OR_LENGTH,
    // saved lyrics, and genius for the rest
    LYRICS_GENIUS,
    LYRICS_SAVED,
}

// one search screen's state, the same for both apps. your own library answers each keystroke from memory;
// a server or catalogue is asked once the typing pauses, and only the newest search may show its answer
class SearchController(private val scope: CoroutineScope, private val backend: SearchBackend,
    private val problem: () -> String, private val work: CoroutineDispatcher = Dispatchers.Default) {
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private var job: Job? = null

    private class Answer(val source: String, val text: String, val results: SearchResults)
    // what catalogues said lately, the one shown last at the end; stepping back a letter asks nothing
    private val answers = ArrayDeque<Answer>()
    // the last phrase looked up online, so reading more files does not ask for it again
    private var heard: Pair<String, List<LyricMatch>>? = null
    // the source the listener picked, which is back when it can be asked again, such as after a tunnel
    private var picked: String? = null
    private var asked = ""

    // what goes in the recent searches
    val typed: String get() = _state.value.let { it.filters.with(it.query) }

    fun refreshSources() {
        answers.clear()
        val sources = backend.sources
        _state.update { now -> now.copy(selectedSource = sources.firstOrNull { it.id == picked }?.id ?: now.selectedSource).withSources(sources) }
        run()
    }

    // the screen is up: your library is read before the first letter, unless a catalogue is what gets searched
    fun open() { if (backend.catalogue(_state.value.searchSource) == null) backend.warm() }

    fun selectSource(id: String) {
        val now = _state.value
        if (id == now.selectedSource || now.sources.none { it.id == id }) return
        picked = id
        _state.update { it.copy(selectedSource = id, longForm = false, results = SearchResults()) }
        open()
        run()
    }

    fun toggleLongForm() {
        if (_state.value.selectedSource != "soundcloud") return
        _state.update { it.copy(longForm = !it.longForm, results = SearchResults()) }
        run()
    }

    fun setFilters(filters: SearchFilters) {
        if (filters == _state.value.filters) return
        _state.update { it.copy(filters = filters) }
        run()
    }

    fun onQuery(text: String) {
        _state.update { it.copy(query = text) }
        run()
    }

    // a recent search comes back the way it was made: year, length and lyrics among the filters, the words in the field
    fun recall(text: String) {
        val query = SearchQuery.parse(text)
        val sung = query.lyrics != null && query.text.isBlank()
        val words = if (sung) query.lyrics.orEmpty() else listOfNotNull(query.text, query.lyrics?.let { "lyrics:$it" }).joinToString(" ")
        _state.update { it.copy(query = words, filters = SearchFilters(query.years, query.seconds, sung)) }
        run()
    }

    // a spoken search looks in your own library first
    fun speak(text: String) {
        val own = _state.value.sources.any { it.id == "library" }
        if (own) picked = "library"
        _state.update { now ->
            now.copy(query = text, filters = SearchFilters(), selectedSource = if (own) "library" else now.selectedSource,
                longForm = now.longForm && !own, results = if (own) SearchResults() else now.results)
        }
        run()
    }

    // your files gave up more lyrics; a search still under way picks them up at its end
    fun lyricsAdded() {
        val now = _state.value
        if (!now.loading && !now.idle && (now.note == SearchNote.LYRICS_GENIUS || now.note == SearchNote.LYRICS_SAVED)) run()
    }

    fun run() {
        job?.cancel()
        val now = _state.value
        val query = SearchQuery.parse(now.query, now.filters)
        val source = now.searchSource
        val catalogue = backend.catalogue(source)
        val note = note(query, catalogue, now.longForm)
        val idle = query.isBlank && !now.longForm || note == SearchNote.NO_LYRICS || note == SearchNote.NEEDS_WORDS || note == SearchNote.YEAR_OR_LENGTH ||
            query.lyrics != null && query.lyrics.isBlank()
        asked = "$source|${query.key}"
        _state.update { it.copy(loading = !idle, error = null, idle = idle, note = note, catalogue = catalogue, results = if (idle) SearchResults() else it.results) }
        if (idle) return
        job = scope.launch {
            try {
                when {
                    catalogue != null -> catalogue(query, source, catalogue, now.longForm)
                    query.lyrics != null -> lyrics(query, query.lyrics)
                    else -> library(query, source)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { currentCoroutineContext().ensureActive(); _state.update { it.copy(loading = false, error = problem()) } }
        }
    }

    private fun note(query: SearchQuery, catalogue: ServerType?, longForm: Boolean): SearchNote? = when {
        query.lyrics != null && catalogue == null -> if (backend.offline) SearchNote.LYRICS_SAVED else SearchNote.LYRICS_GENIUS
        catalogue == null -> null
        query.lyrics != null && catalogue == ServerType.SOUNDCLOUD -> SearchNote.NO_LYRICS
        query.narrows && query.text.isBlank() && query.lyrics.isNullOrBlank() && !longForm -> SearchNote.NEEDS_WORDS
        query.years != null && catalogue == ServerType.YOUTUBE_MUSIC -> if (query.seconds != null) SearchNote.YEAR_OR_LENGTH else SearchNote.ALBUM_YEARS_ONLY
        query.seconds != null -> SearchNote.LENGTH_AFTERWARDS
        query.lyrics != null -> SearchNote.LYRICS_ITS_WAY
        else -> null
    }

    // a backend that swallows cancellation must not get an old answer through
    private suspend fun show(results: SearchResults, loading: Boolean) {
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(results = results, loading = loading, error = null, resultsFor = asked) }
    }

    private suspend fun library(query: SearchQuery, source: String) {
        val ready = backend.readyIndex()
        val online = !backend.offline && query.terms.isNotEmpty()
        var shown = if (ready != null) withContext(work) { own(ready, query, null) } else null
        if (shown != null) show(shown, loading = online)
        var found: SearchResults? = null
        var failure: Exception? = null
        if (online) {
            delay(PAUSE_MS)
            try { found = backend.ask(query.text, source) }
            catch (e: CancellationException) { throw e }
            // the library in memory still has an answer
            catch (e: Exception) { failure = e }
            if (ready == null && found != null) shown = withContext(work) { own(EMPTY, query, found) }.also { show(it, loading = true) }
        }
        val index = ready ?: backend.index()
        if (failure != null && index.songs.isEmpty()) throw failure
        val results = shown?.takeIf { ready != null && found == null } ?: withContext(work) { own(index, query, found, shown.takeIf { ready == null }) }
        show(results, loading = false)
        if (results.songs.any { it.durationSec <= 0 }) show(backend.withDurations(results), loading = false)
    }

    private fun own(index: SearchIndex, query: SearchQuery, found: SearchResults?, shown: SearchResults? = null): SearchResults {
        var results = index.search(query, found, shown = shown)
        // a remembered line typed as it is finds its song too, after everything with the words in its name
        if (query.text.count { it == ' ' } >= 2) {
            val sung = index.withLyrics(SearchQuery.parse("", SearchFilters(query.years, query.seconds)), backend.savedLyrics(query.text, scattered = false))
            val known = results.songs.mapTo(HashSet()) { it.id }
            results = results.copy(songs = results.songs + sung.songs.filter { it.id !in known }, lyricLines = sung.lyricLines - known)
        }
        // a server only sends its first matches, so another source's copy of a song can come without the one it was merged into
        if (found != null) results = inOrderOf(results, backend.distinct(results))
        return backend.current(results)
    }

    private fun inOrderOf(ranked: SearchResults, left: SearchResults): SearchResults {
        fun <T> sorted(all: List<T>, items: List<T>, id: (T) -> String): List<T> {
            val places = HashMap<String, Int>()
            all.forEachIndexed { i, item -> places.putIfAbsent(id(item), i) }
            return items.sortedBy { places[id(it)] ?: Int.MAX_VALUE }
        }
        return left.copy(songs = sorted(ranked.songs, left.songs) { it.id }, albums = sorted(ranked.albums, left.albums) { it.id },
            artists = sorted(ranked.artists, left.artists) { it.id })
    }

    private suspend fun lyrics(query: SearchQuery, phrase: String) {
        val index = backend.readyIndex() ?: backend.index()
        val saved = withContext(work) { backend.savedLyrics(phrase) }
        val known = heard?.takeIf { it.first == phrase }?.second
        // one word is in too many songs to be worth asking about
        val online = known == null && !backend.offline && SearchText.words(phrase).size > 1
        show(withContext(work) { backend.current(index.withLyrics(query, saved + known.orEmpty())) }, loading = online)
        if (!online) return
        delay(PAUSE_MS)
        val more = try { backend.lyricsOnline(phrase).also { currentCoroutineContext().ensureActive(); heard = phrase to it } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (saved.isEmpty()) throw e else emptyList() }
        show(withContext(work) { backend.current(index.withLyrics(query, backend.savedLyrics(phrase) + more)) }, loading = false)
    }

    private suspend fun catalogue(query: SearchQuery, source: String, type: ServerType, longForm: Boolean) {
        val text = listOfNotNull(query.text, query.lyrics, query.years?.takeIf { type == ServerType.SPOTIFY }?.let { "year:${maxOf(it.first, 1900)}-${it.last}" })
            .filter { it.isNotBlank() }.joinToString(" ")
        // spotify was asked for the years itself and leaves them out of its web answers
        fun shown(r: SearchResults) = query.narrow(if (query.lyrics != null) SearchResults(songs = r.songs) else r, trustYears = type == ServerType.SPOTIFY)
        val known = answers.lastOrNull { it.source == source && it.text == text }?.also { answers.remove(it); answers.addLast(it) }
        val answer = known ?: run {
            // until the answer is in, what is already here is cut down to what still matches
            answers.lastOrNull { it.source == source }?.takeIf { query.lyrics == null && !longForm }?.let { last ->
                val left = withContext(work) { shown(matching(query, last.results)) }
                // only the catalogue understands a misspelt word, so its answer stays while that word goes on
                if (left != SearchResults() || !text.startsWith(last.text)) show(left, loading = true)
            }
            delay(PAUSE_MS)
            Answer(source, text, backend.ask(text, source)).also { currentCoroutineContext().ensureActive(); remember(it) }
        }
        val unknown = answer.results.songs.any { it.durationSec <= 0 }
        show(shown(answer.results), loading = unknown && query.seconds != null)
        if (!unknown) return
        val timed = Answer(source, text, backend.withDurations(answer.results))
        currentCoroutineContext().ensureActive()
        answers.remove(answer)
        remember(timed)
        show(shown(timed.results), loading = false)
    }

    private fun remember(answer: Answer) {
        // some catalogues answer a failed request with nothing, so nothing is asked for again
        if (answer.results.let { it.songs.size + it.albums.size + it.artists.size + it.playlists.size } == 0) return
        answers.addLast(answer)
        while (answers.size > KEPT_ANSWERS) answers.removeFirst()
    }

    // in the catalogue's own order, which knows what is popular
    private fun matching(query: SearchQuery, last: SearchResults): SearchResults {
        val hits = SearchIndex(last.songs, last.albums, last.artists, last.playlists).search(SearchQuery.parse(query.text), typos = false)
        val songs = hits.songs.toSet(); val albums = hits.albums.toSet(); val artists = hits.artists.toSet(); val playlists = hits.playlists.toSet()
        return SearchResults(last.songs.filter(songs::contains), last.albums.filter(albums::contains), last.artists.filter(artists::contains), last.playlists.filter(playlists::contains))
    }

    private companion object {
        const val PAUSE_MS = 300L
        const val KEPT_ANSWERS = 20
        val EMPTY = SearchIndex(emptyList(), emptyList())
    }
}
