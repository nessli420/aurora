package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/**
 * Songs that would fit a playlist, a few at a time and without end: every round follows other songs of the playlist, and
 * what was suggested before comes back only once there is nothing new left.
 */
class PlaylistSuggestions(
    // songs like the seeds, leaving out the ones to avoid
    private val pick: suspend (seeds: List<Song>, avoid: List<Song>) -> List<Song>,
    // what to follow while the playlist has no songs of its own
    private val starters: suspend () -> List<Song> = { emptyList() },
    private val random: Random = Random.Default,
) {
    private val turn = Mutex()
    private val shown = ArrayList<Song>()
    private val ready = ArrayDeque<Song>()
    private val followed = HashSet<String>()

    suspend fun next(playlist: List<Song>, count: Int): List<Song> = turn.withLock {
        val out = ArrayList<Song>()
        serve(playlist, count, out)
        repeat(ROUNDS) { round ->
            if (out.size >= count) return@repeat
            val seeds = seeds(playlist).ifEmpty { return@repeat }
            var found = pick(seeds, playlist + shown)
            // everything these songs lead to has been shown; start over, except for what is on screen now
            if (found.isEmpty() && round > 0 && shown.size > out.size) {
                shown.clear()
                shown += out
                found = pick(seeds, playlist + shown)
            }
            ready += found
            serve(playlist, count, out)
        }
        out
    }

    private fun serve(playlist: List<Song>, count: Int, out: MutableList<Song>) {
        if (ready.isEmpty()) return
        val taken = (playlist + shown).mapTo(HashSet(), ::key)
        while (out.size < count && ready.isNotEmpty()) {
            val song = ready.removeFirst()
            if (!taken.add(key(song))) continue
            shown += song
            out += song
        }
    }

    // other songs by other artists each round, until every one has been followed
    private suspend fun seeds(playlist: List<Song>): List<Song> {
        val songs = playlist.filter(Autoplay::follows).ifEmpty { starters().filter(Autoplay::follows) }.distinctBy { it.id }
        if (songs.isEmpty()) return emptyList()
        if (songs.all { it.id in followed }) followed.clear()
        return songs.shuffled(random).sortedBy { it.id in followed }.distinctBy { Autoplay.artist(it.artist).ifEmpty { it.id } }
            .take(Autoplay.SEEDS).onEach { followed += it.id }
    }

    private fun key(song: Song) = Autoplay.recording(song.id, song.artist, song.title)

    companion object {
        /** Songs asked for at once, so most refreshes are there straight away. */
        const val POOL = 24
        private const val ROUNDS = 4
    }
}

data class SuggestionsState(
    val songs: List<Song> = emptyList(),
    val loading: Boolean = false,
    val adding: Set<String> = emptySet(),
)

/** The suggestions under one open playlist. */
class SuggestionShelf(
    private val scope: CoroutineScope,
    private val suggestions: PlaylistSuggestions,
    private val count: Int,
    private val playlist: () -> List<Song>,
    private val save: suspend (Song) -> Boolean,
) {
    private val _state = MutableStateFlow(SuggestionsState(loading = true))
    val state: StateFlow<SuggestionsState> = _state.asStateFlow()
    private var job: Job? = null

    fun start() { if (job == null) refresh() }

    fun refresh() {
        job?.cancel()
        _state.update { it.copy(loading = true) }
        job = scope.launch {
            val songs = quietly { suggestions.next(playlist(), count) }
            _state.update { it.copy(songs = songs, loading = false) }
        }
    }

    /** Adds a suggestion to the playlist and puts another in its place. */
    fun add(song: Song, onResult: (Boolean) -> Unit = {}) {
        if (song.id in _state.value.adding) return
        _state.update { it.copy(adding = it.adding + song.id) }
        scope.launch {
            val added = try { save(song) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            onResult(added)
            val next = if (added && _state.value.songs.any { it.id == song.id }) quietly { suggestions.next(playlist() + song, 1) } else emptyList()
            _state.update { state ->
                state.copy(songs = if (added) state.songs.flatMap { if (it.id == song.id) next else listOf(it) } else state.songs,
                    adding = state.adding - song.id)
            }
        }
    }

    private suspend fun quietly(block: suspend () -> List<Song>): List<Song> =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
}

/** Suggestions for one of the account's own playlists, from the same picks autoplay makes. */
fun MusicRepository.suggestionsFor(
    playlistId: String,
    // empty in a private session
    history: suspend () -> List<PlayEvent>,
    sonic: (String) -> FloatArray?,
): PlaylistSuggestions = PlaylistSuggestions(
    pick = { seeds, avoid ->
        Autoplay.next(
            seeds, avoid, limit = PlaylistSuggestions.POOL,
            radio = { radio(it.id) },
            libraryFallback = ::autoplayAlternatives,
            hides = { isHidden(it) || !playlistAccepts(playlistId, it) },
            history = history(), sonic = sonic,
        )
    },
    // an empty playlist starts from what the listener already loves, or plays
    starters = {
        val liked = try { detail("liked", "liked")?.tracks } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        liked.orEmpty().ifEmpty {
            history().filterNot { isImportedSongId(it.songId) }.distinctBy { it.songId }.take(STARTER_PLAYS)
                .map { Song(it.songId, it.title, it.artist, it.album, it.artworkUrl, it.durationSec) }
        }
    },
)

private const val STARTER_PLAYS = 50
