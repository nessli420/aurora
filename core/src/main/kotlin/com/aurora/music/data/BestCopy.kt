package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import io.github.nessli420.tonearm.AudioStream
import io.github.nessli420.tonearm.Audius
import io.github.nessli420.tonearm.Source
import io.github.nessli420.tonearm.Tonearm
import io.github.nessli420.tonearm.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import kotlin.math.abs

/**
 * With the best quality asked for, a song plays from the source that has it best, not the one it is in the library from.
 * The number a source gives doesn't tell: SoundCloud's 160 kbps stops at 16 kHz where YouTube's 130 goes on to 20, and a
 * song at 320 kbps put up by a stranger is mostly a cover or a copy of a worse file. So the order is fixed, the artist's
 * own upload at Audius (320) or SoundCloud's for Go+ (256), then YouTube, then SoundCloud, and only the same recording counts.
 */
class BestCopy internal constructor(
    private val audius: Source,
    private val opens: (AudioStream) -> Boolean,
    private val soundcloud: suspend () -> SoundCloudBackend?,
    private val wanted: () -> Boolean,
    private val limitKbps: () -> Int = { 0 },
    private val waitMs: Long = WAIT_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(http: OkHttpClient, soundcloud: suspend () -> SoundCloudBackend?, wanted: () -> Boolean, limitKbps: () -> Int = { 0 }) :
        this(Audius(http), Tonearm(http, emptyList())::opens, soundcloud, wanted, limitKbps)

    /** [urls] all lead to the same file, and [renew] asks for them again when they stopped working. */
    class Copy(val urls: List<String>, val kbps: Int, val renew: (() -> List<String>?)? = null)

    private class Found(val audiusId: String? = null, val soundcloudId: String? = null)
    private val found = object : LinkedHashMap<String, Found>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?) = size > 512
    }
    // the lookups block and go on after the song has started, so the next time knows what they found
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var audiusDownUntil = 0L

    val on: Boolean get() = wanted()

    /** Plays [song] from its best copy, or else [youtube] when that has the same recording, or else its [own] stream. All are looked up at once. */
    suspend fun <T : Any> play(song: Song, own: suspend () -> T?, youtube: (suspend () -> T?)? = null, copy: (Copy) -> T): T? {
        if (!wanted() || song.title.isBlank() || song.artist.isBlank() || song.durationSec <= 0) return own()
        val better = scope.async { find(song) }
        val same = youtube?.let { scope.async { quietly { it() } } }
        val usual = scope.async { own() }
        try {
            // a song never waits long for something better than what it already has
            val deadline = System.nanoTime() + waitMs * 1_000_000
            suspend fun <R : Any> inTime(lookup: Deferred<R?>) = if (lookup.isCompleted) lookup.await()
                else withTimeoutOrNull((deadline - System.nanoTime()) / 1_000_000) { lookup.await() }
            inTime(better)?.let { return copy(it) }
            same?.let { inTime(it) }?.let { return it }
            // without a stream of its own the song may as well wait for the others
            return usual.await() ?: better.await()?.let(copy) ?: same?.await()
        } finally { usual.cancel() }
    }

    internal suspend fun find(song: Song): Copy? {
        if (limitKbps() in 1 until LEAST_KBPS) return null
        val account = quietly { soundcloud() }?.takeIf { it.signedIn }
        val key = "${recordingKey(song.title)}\u0000${song.artist.lowercase()}\u0000${song.durationSec}\u0000${account != null}"
        synchronized(found) { found[key] }?.let { known ->
            return known.audiusId?.let { id -> quietly { atAudius(id) } } ?: known.soundcloudId?.let { id -> quietly { atSoundCloud(account, id) } }
        }
        val query = "${recordingTitle(song.title)} ${leadCredit(song.artist)}"
        var complete = true
        if (now() < audiusDownUntil) complete = false else {
            val tracks = try { runInterruptible { audius.search(query, 20) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                AppLog.w(TAG, "Audius did not answer: ${e.message ?: e.javaClass.simpleName}")
                // without a network it is not audius that is down
                if (e !is java.net.UnknownHostException) audiusDownUntil = now() + DOWN_MS
                complete = false
                emptyList()
            }
            for (track in tracks.filter { it.verified && isRecording(song, it.song()) }.take(2)) quietly { atAudius(track.id) }?.let { return it.also { remember(key, Found(audiusId = track.id)) } }
        }
        if (account != null) {
            val tracks = quietly { account.highQualityTracks(query) }
            if (tracks == null) complete = false
            for (track in tracks.orEmpty().filter { isRecording(song, it) }.take(2)) quietly { atSoundCloud(account, track.id) }?.let { return it.also { remember(key, Found(soundcloudId = track.id)) } }
        }
        // a source that didn't answer may still have the song
        if (complete) remember(key, Found())
        return null
    }

    private fun remember(key: String, value: Found) { synchronized(found) { found[key] = value } }

    private suspend fun atAudius(id: String): Copy? {
        val streams = runInterruptible { audius.streams(id).audio }
        val open = firstOpen(streams.take(5)) ?: return null
        val urls = listOf(open.url) + (streams - open).map { it.url }
        return Copy(urls, open.kbps ?: AUDIUS_KBPS) {
            audius.refused(id)
            runCatching { audius.streams(id).audio.map { it.url } }.getOrNull()
        }
    }

    // some of audius' servers are down or take seconds at any time, so all are asked and the quickest plays
    private suspend fun firstOpen(streams: List<AudioStream>): AudioStream? {
        val asked = streams.map { stream -> scope.async { runInterruptible { stream.takeIf(opens) } } }
        val waiting = asked.toMutableList()
        try {
            while (waiting.isNotEmpty()) {
                val (answered, open) = select { waiting.forEach { lookup -> lookup.onAwait { lookup to it } } }
                if (open != null) return open
                waiting -= answered
            }
            return null
        } finally { asked.forEach { it.cancel() } }
    }

    private suspend fun atSoundCloud(account: SoundCloudBackend?, id: String): Copy? =
        account?.playbackUrl(id)?.let { Copy(listOf(it), GO_KBPS) }

    private suspend fun <T> quietly(ask: suspend () -> T?): T? =
        try { ask() } catch (e: CancellationException) { throw e } catch (e: Exception) { AppLog.w(TAG, "No better copy: ${e.message ?: e.javaClass.simpleName}"); null }

    private fun Track.song() = Song(id, title, artist, "", "", durationSec ?: 0)

    companion object {
        private const val TAG = "BestCopy"
        private const val AUDIUS_KBPS = 320
        private const val GO_KBPS = 256
        // under a lower streaming quality none of these may play
        private const val LEAST_KBPS = 256
        private const val WAIT_MS = 3_000L
        internal const val DOWN_MS = 5 * 60_000L
        // services round a song's length their own way
        private const val LENGTH_GAP_SEC = 2

        /** Whether [copy] is [song] itself, from its own artist. A cover or a remake can have the same title and length. */
        fun isRecording(song: Song, copy: Song): Boolean = song.durationSec > 0 && copy.durationSec > 0 && abs(song.durationSec - copy.durationSec) <= LENGTH_GAP_SEC &&
            recordingVariants(song).any { wanted -> artistsMatch(wanted.artist, copy.artist) && recordingVariants(copy).any { recordingTitlesMatch(wanted, it) } }

        /** The file behind an Audius link, whose servers and signatures change. */
        fun audiusFile(url: String): String? = url.substringAfter("/tracks/cidstream/", "").substringBefore('?').takeIf { it.isNotBlank() }
    }
}
