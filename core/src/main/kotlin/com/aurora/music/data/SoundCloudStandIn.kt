package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

// youtube refuses some songs (age gate, region block, removed video); the same recording on soundcloud plays instead,
// or first when the listener prefers soundcloud, youtube then covering the songs soundcloud has no full copy of
class SoundCloudStandIn(
    private val soundcloud: suspend () -> SoundCloudBackend?,
    private val relaxed: () -> Boolean = { false },
    private val preferred: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val found = object : LinkedHashMap<String, String?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?) = size > 256
    }
    // a refused search (bot check, offline) pauses soundcloud: asking on every song only deepens a block
    @Volatile private var downUntil = 0L

    // [chosen] is the soundcloud track the listener picked for this song; it plays first, and the usual order covers it failing
    suspend fun <T : Any> play(song: Song, youtube: suspend () -> T?, chosen: String? = null, standIn: (String) -> T): T? {
        chosen?.let { id -> chosenStream(id)?.let { return standIn(it) } }
        return if (preferred()) stream(song)?.let(standIn) ?: youtube() else youtube() ?: stream(song)?.let(standIn)
    }

    private suspend fun chosenStream(id: String): String? {
        val source = try { soundcloud() } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        return open(source, id)
    }

    suspend fun stream(song: Song): String? {
        if (song.title.isBlank() || song.durationSec <= 0 || now() < downUntil) return null
        val source = try { soundcloud() } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        val relaxed = relaxed()
        val key = "${recordingKey(song.title)}\u0000${song.artist.lowercase()}\u0000${song.durationSec}\u0000$relaxed"
        val known = synchronized(found) { if (found.containsKey(key)) found[key] ?: return null else null }
        known?.let { id -> open(source, id)?.let { return it } }
        val results = try { source.fullTracks("${recordingTitle(song.title)} ${song.artist}") }
            catch (e: CancellationException) { throw e } catch (_: Exception) { downUntil = now() + DOWN_MS; return null }
        val matches = matches(song, results, relaxed)
        val pick = matches.take(3).firstNotNullOfOrNull { match -> open(source, match.id)?.let { match.id to it } }
        // a match that failed to open may open next time; only a search without one is remembered as a miss
        if (pick != null || matches.isEmpty()) synchronized(found) { found[key] = pick?.first }
        return pick?.second
    }

    private suspend fun open(source: SoundCloudBackend, id: String): String? =
        try { source.playbackUrl(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    companion object {
        const val DOWN_MS = 10 * 60_000L

        // the artist's own upload first, then reposts named "artist - title" or "title - artist", then (relaxed) title and length
        fun matches(song: Song, candidates: List<Song>, relaxed: Boolean): List<Song> {
            if (song.durationSec <= 0) return emptyList()
            fun gap(candidate: Song) = abs(song.durationSec - candidate.durationSec)
            fun rank(candidate: Song): Int? = when {
                candidate.durationSec <= 0 || gap(candidate) > TrackMatch.DURATION_TOLERANCE_SEC -> null
                recordingMatches(song, candidate) -> 0
                recordingVariants(candidate).any { recordingMatches(song, it) } -> 1
                // "title - artist (hq)" uploads name the song in their own title, so the length alone confirms them, as the source picker does
                recordingVariants(candidate).drop(1).any { sameLength(song, it) } -> 2
                relaxed && sameLength(song, candidate) -> 3
                else -> null
            }
            return candidates.mapNotNull { candidate -> rank(candidate)?.let { it to candidate } }
                .sortedWith(compareBy({ it.first }, { gap(it.second) })).map { it.second }
        }
    }
}
