package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Spotify-style autoplay: once the queue is down to its last song, songs like what has been playing follow it,
 * shown in the queue ahead of time so the music never stops.
 */
object Autoplay {
    // songs added per top-up; the next top-up comes when the last of them starts
    const val BATCH = 10
    // recent plays the picks are built from, so they follow the session rather than only its last song
    const val SEEDS = 3

    /** A song autoplay can follow: stations, episodes, mixes and dj speech have nothing to be similar to, and another device's queue is not ours to go on with. */
    fun follows(song: Song): Boolean = song.id.isNotEmpty() && song.spokenPart == null && !song.isRadio() && !song.isPodcast() &&
        !song.id.startsWith("aurora-mix:") && !song.id.startsWith(RECEIVED_PREFIX) && !song.id.startsWith(com.aurora.music.ai.DJ_SPEECH_PREFIX)

    // Each Smart Shuffle group plays two queued songs followed by one discovery.
    const val SMART_STRIDE = 2
    const val SMART_MAX = 30
    const val SMART_SEEDS = 3

    /** Keep the last listener choice in range even after several batches of generated music. */
    fun seeds(played: List<Song>, count: Int = SEEDS, generatedIds: Set<String> = emptySet()): List<Song> {
        if (count <= 0) return emptyList()
        val recent = played.asReversed().asSequence().filter(::follows)
        val current = recent.firstOrNull() ?: return emptyList()
        val anchor = if (current.id in generatedIds) recent.firstOrNull { it.id !in generatedIds } else null
        val roots = listOfNotNull(current, anchor).take(count)
        val artists = roots.mapTo(HashSet()) { artist(it.artist).ifEmpty { it.id } }
        return roots + recent.filter { artists.add(artist(it.artist).ifEmpty { it.id }) }.take(count - roots.size)
    }

    /** How many picks shuffle with autoplay mixes into [upcoming] songs of your own. */
    fun smartCount(upcoming: Int): Int = (upcoming / SMART_STRIDE).coerceIn(0, SMART_MAX)

    /** Songs immediately before each recommendation when the picks are interleaved. */
    fun smartPredecessors(upcoming: List<Song>): List<Song> =
        List(smartCount(upcoming.size)) { slot -> upcoming[(slot + 1) * SMART_STRIDE - 1] }

    /** Insert at most one recommendation after each complete group of the listener's songs. */
    fun <T> interleave(upcoming: List<T>, picks: List<T>): List<T> {
        val out = ArrayList<T>(upcoming.size + picks.size)
        var next = 0
        upcoming.forEachIndexed { i, item ->
            out += item
            if ((i + 1) % SMART_STRIDE == 0 && next < picks.size) out += picks[next++]
        }
        return out
    }

    /** Whether a queue only changed its order. One that took its place keeps every song, also those once picked for the old one. */
    fun reordered(before: List<Song>, now: List<Song>): Boolean =
        before.size == now.size && before.groupingBy { it.id }.eachCount() == now.groupingBy { it.id }.eachCount()

    /** Retrieve candidates by seed, then sequence the playable recordings for this listening session. */
    suspend fun next(
        seeds: List<Song>,
        avoid: Collection<Song>,
        radio: suspend (Song) -> List<Song>,
        fallback: suspend (Song) -> List<Song> = { emptyList() },
        limit: Int = BATCH,
        hides: (Song) -> Boolean = { false },
        history: List<PlayEvent> = emptyList(),
        likedIds: Set<String> = emptySet(),
        sonic: (String) -> FloatArray? = { null },
        localSkips: List<PlayEvent> = emptyList(),
        transitionsFrom: List<Song> = emptyList(),
        libraryFallback: suspend (List<Song>, (Song) -> Boolean) -> List<Song> = { _, _ -> emptyList() },
    ): List<Song> = coroutineScope {
        if (seeds.isEmpty() || limit <= 0) return@coroutineScope emptyList()
        val stations = seeds.map { seed -> async { quietly { radio(seed) } } }.awaitAll()
        withContext(Dispatchers.Default) {
            val pool = AutoplayPool(avoid, seeds.size, hides)
            stations.forEachIndexed(pool::add)
            // A partial batch can already play. Sonic radio may need to decode a seed and scan
            // the local library, so only do that work if the queue would otherwise run dry.
            if (pool.isEmpty()) {
                for ((index, seed) in seeds.withIndex()) {
                    pool.add(index, quietly { fallback(seed) })
                    if (pool.capacity() >= limit) break
                }
            }
            // A server station can contain only the album that just ended. An unanalyzed
            // library can still continue with another playable recording from that source.
            if (pool.isEmpty()) {
                pool.add(0, quietly { libraryFallback(seeds, pool::accepts) })
            }
            pool.sequence(seeds, transitionsFrom, limit, AutoplayTaste(history, likedIds, localSkips = localSkips), sonic)
        }
    }

    // a server can take half a minute to name similar songs, which is too long once next was pressed
    const val NEXT_WAIT_MS = 3_000L

    /** What follows the last song: the [similar] ones of the server, or [others] of the library when next was [pressed] and those are there first. */
    suspend fun followers(pressed: Flow<Boolean>, similar: suspend () -> List<Song>, others: suspend () -> List<Song>): List<Song> = channelFlow {
        launch { send(similar()) }
        pressed.collectLatest {
            if (!it) return@collectLatest
            delay(NEXT_WAIT_MS)
            val songs = others()
            if (songs.isNotEmpty()) send(songs)
        }
    }.first()

    fun pick(lists: List<List<Song>>, avoid: Collection<Song>, limit: Int = BATCH): List<Song> {
        val pool = AutoplayPool(avoid, lists.size) { false }
        lists.forEachIndexed(pool::add)
        return pool.sequence(emptyList(), emptyList(), limit, AutoplayTaste(emptyList(), emptySet())) { null }
    }

    // a remaster, live take or radio edit is still the same song to the listener
    private val VERSION_TAG = Regex(
        "\\s*(?:[\\[(][^)\\]]*\\b(?:remaster(?:ed)?|live|edit|version|mono|stereo|deluxe|anniversary)\\b[^)\\]]*[)\\]]" +
            "|\\s[-–]\\s.*\\b(?:remaster(?:ed)?|live|edit|version|mono|stereo)\\b.*$)",
        RegexOption.IGNORE_CASE,
    )

    private val unknownArtists = setOf("unknown", "unknown artist", "various artists", "various")
    internal fun artist(name: String): String = artistKey(recordingTitle(name)).takeUnless { it in unknownArtists }.orEmpty()

    internal fun recording(id: String, artist: String, title: String): String {
        val credit = artist(artist)
        val name = recordingKey(title.replace(VERSION_TAG, "").ifBlank { title })
        return if (credit.isEmpty() || name.isEmpty()) "\u0000$id" else "$credit\u0000$name"
    }

    private suspend fun quietly(block: suspend () -> List<Song>): List<Song> = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
}
