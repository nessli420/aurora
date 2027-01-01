package com.aurora.music.data.merged

import com.aurora.music.data.CatalogueMatchPrefs
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.ServerType
import com.aurora.music.data.SourceCopy
import com.aurora.music.data.StandIn
import com.aurora.music.data.accountKey
import com.aurora.music.data.attempt
import com.aurora.music.data.findTwin
import com.aurora.music.data.providerNamespace
import com.aurora.music.data.sourceLabels
import com.aurora.music.data.merged.SourceRouter.Companion.COPY_TIMEOUT_MS
import com.aurora.music.data.merged.SourceRouter.Companion.DOWN_MS
import com.aurora.music.data.merged.SourceRouter.Companion.SEP
import com.aurora.music.data.recordingMatches
import com.aurora.music.data.recordingTitle
import com.aurora.music.data.sameLength
import com.aurora.music.data.withPlaybackFrom
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

internal class MergeMatcher(
    private val router: SourceRouter,
    private val priority: () -> List<String>,
    private val downloads: (Song) -> List<Song>,
    private val catalogueMatch: () -> CatalogueMatchPrefs,
) {

    private val matchCache = LinkedHashMap<String, Pair<Long, List<Song>>>()
    // apart from downUntil: running out of this short budget says nothing about browsing that server
    private val matchDownUntil = ConcurrentHashMap<Int, Long>()

    suspend fun playbackCandidates(song: Song): List<Song> {
        // a song that can't play from its own source takes any copy there is
        val standIn = StandIn.isOne(song)
        if (!standIn && SEP in song.id && router.unwrap(song.id) == null) return emptyList()
        val index = router.unwrap(song.id)?.first ?: router.sources.indexOfFirst { it.session.accountKey() == router.session.accountKey() }
        if (!standIn && (index !in router.sources.indices || !router.isCatalogue(router.sources[index]))) return emptyList()
        val rules = catalogueMatch().let { if (standIn) it.copy(useLibrary = true, losslessOnly = false) else it }
        if (!rules.useLibrary) return emptyList()
        val order = priority()
        val key = order.joinToString(",") + "\u0000" + recordingTitle(song.title) + "\u0000" + song.artist
        // the lock never spans the search, so a tap doesn't queue behind a prefetch
        val copies = synchronized(matchCache) { matchCache[key]?.takeIf { System.nanoTime() - it.first < 60_000_000_000L }?.second } ?: coroutineScope {
            router.sources.mapIndexedNotNull { i, source ->
                if (router.isCatalogue(source) || router.isDown(i) || (matchDownUntil[i] ?: 0L) > System.currentTimeMillis()) null else async<List<Song>> {
                    try {
                        val found = withTimeoutOrNull(3_000) { source.matchingSongs(song).map { router.wrap(it, i) } }
                        // the device's library can't be unreachable, only busy with its first scan or index
                        if (found == null && source.session.type != ServerType.LOCAL) matchDownUntil[i] = System.currentTimeMillis() + DOWN_MS
                        found.orEmpty()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyList<Song>() }
                }
            }.awaitAll().flatten()
        }.also { fresh ->
            synchronized(matchCache) {
                matchCache[key] = System.nanoTime() to fresh
                while (matchCache.size > 128) matchCache.remove(matchCache.keys.first())
            }
        }
        fun tier(copy: Song) = when {
            copy.playbackSource?.source == com.aurora.music.data.rules.RuleSource.DOWNLOAD -> "downloaded"
            copy.streamUrl.startsWith("file:") || copy.streamUrl.startsWith("content:") -> "local"
            else -> "stream"
        }
        fun itself(copy: Song) = account(copy) == account(song) && original(copy) == original(song)
        // on soundcloud another upload is another song, however alike the two are
        val uploads = !standIn && router.sources[index].session.type == ServerType.SOUNDCLOUD
        return (copies + downloads(song)).filter { copy ->
            copy.streamUrl.isNotBlank() && (recordingMatches(song, copy) || rules.relaxed && sameLength(song, copy)) &&
                (!rules.losslessOnly || copy.suffix.lowercase() in LOSSLESS) && !(uploads && account(copy) == account(song) && !itself(copy))
        }
            .distinctBy { it.streamUrl }
            .sortedWith(compareBy<Song> { order.indexOf(tier(it)).let { rank -> if (rank < 0) Int.MAX_VALUE else rank } }
                .thenBy { !itself(it) }
                .thenBy { if (song.durationSec > 0 && it.durationSec > 0 && kotlin.math.abs(song.durationSec - it.durationSec) > TrackMatch.DURATION_TOLERANCE_SEC) 1 else 0 }
                .thenByDescending { qualityScore(it) })
            .map { song.withPlaybackFrom(it) }
    }

    // the song itself on its own source and the closest twin on each other one; a source too slow to answer is left out
    suspend fun copies(song: Song, playing: Song = song, asked: (MediaBackend) -> Boolean = { true }): List<SourceCopy> = coroutineScope {
        val owner = router.unwrap(song.id)?.first ?: -1
        val current = router.unwrap(playing.id)?.first ?: owner
        val labels = sourceLabels(router.sources)
        val heard = playing.playbackSource?.providerId
        router.sources.mapIndexed { i, source ->
            async {
                val copy = if (!asked(source)) null else if (i == current) playing else if (i == owner) song else if (router.isDown(i)) null else attempt(null) {
                    withTimeoutOrNull(COPY_TIMEOUT_MS) { findTwin(source, song) }
                }?.let { router.wrap(it, i) }
                copy?.let {
                    val provider = PlaybackSourceIdentity.fromSession(source.session, "").providerId
                    SourceCopy(labels[i], it, if (heard != null) heard == provider else i == current)
                }
            }
        }.awaitAll().filterNotNull()
    }

    // the first source that has an album lists it; two of the same name on one source are two albums
    fun dedupAlbums(all: List<Album>): List<Album> {
        val owners = HashMap<String, String>()
        return all.distinctBy { it.id }.filter { album ->
            val source = album.id.substringBefore(SEP, "")
            owners.getOrPut(TrackMatch.key(album.artist, album.title)) { source } == source
        }
    }

    fun dedupArtists(all: List<Artist>): List<Artist> =
        all.distinctBy { TrackMatch.identity(it.name) }.filter { it.name.isNotBlank() }

    // cluster by real duration window not fixed bins so near-equal durations dont split across a boundary
    fun dedupSongs(all: List<Song>): List<Song> =
        all.groupBy { TrackMatch.key(it.artist, it.title) }
            .values
            .flatMap { group ->
                val clusters = ArrayList<MutableList<Song>>()
                for (s in group.sortedBy { it.durationSec }) {
                    val cur = clusters.lastOrNull()
                    if (cur != null && s.durationSec - cur.first().durationSec <= TrackMatch.DURATION_TOLERANCE_SEC) cur.add(s)
                    else clusters.add(mutableListOf(s))
                }
                clusters.map { c -> c.maxByOrNull { qualityScore(it) } ?: c.first() }
            }

    // one like, of all the accounts that have this very song. [index] is where the first of them has it
    private class Like(val index: Int, val song: Song, val accounts: Set<String>) { val seconds get() = song.durationSec }

    // two likes of one account are two songs, however alike they are. another account's copy joins one of them, and each account
    // gives it at most one; the best copy is shown, where the first of them was liked
    fun mergeLikedSongs(all: List<Song>): List<Song> {
        // a song that was downloaded before the accounts were merged, and again since then, is still one
        val likes = all.groupBy { account(it) + SEP + original(it) }.values.map { files -> files.maxBy(::qualityScore) }
        if (likes.distinctBy(::account).size < 2) return likes
        val shown = arrayOfNulls<Song>(likes.size)
        for (group in likes.withIndex().groupBy { (_, song) -> TrackMatch.key(song.artist, song.title) }.values) {
            // accounts of one service can like the same song, which then stays together
            val songs = group.groupBy { (_, song) -> original(song) to song.durationSec }.values
                .map { same -> Like(same.first().index, same.maxBy { qualityScore(it.value) }.value, same.mapTo(LinkedHashSet()) { account(it.value) }) }
                .sortedWith(compareBy<Like> { it.seconds }.thenByDescending { it.accounts.size })
            val left = LinkedHashMap<String, ArrayDeque<Like>>()
            songs.forEach { like -> like.accounts.forEach { left.getOrPut(it, ::ArrayDeque).add(like) } }
            while (left.isNotEmpty()) {
                val shortest = left.values.minOf { it.first().seconds }
                fun near(like: Like) = like.seconds - shortest <= TrackMatch.DURATION_TOLERANCE_SEC
                val open = left.entries.filter { near(it.value.first()) }.sortedBy { it.value.first().seconds }
                val copies = ArrayList<Like>()
                val taken = HashSet<String>()
                for ((account, own) in open) {
                    if (account in taken) continue
                    val like = own.firstOrNull { it.accounts.none(taken::contains) }?.takeIf(::near) ?: continue
                    fun apart(other: Like) = abs(other.seconds - like.seconds)
                    // when another account has songs to spare, a copy waits for the one closest to it in length
                    if (open.any { (_, others) -> others.size > own.size && apart(others[1]) < apart(others.first()) }) continue
                    copies += like
                    taken += like.accounts
                }
                shown[copies.minOf { it.index }] = copies.sortedBy { it.seconds }.maxBy { qualityScore(it.song) }.song
                copies.forEach { like -> like.accounts.forEach { left.getValue(it).remove(like) } }
                left.values.removeIf { it.isEmpty() }
            }
        }
        return shown.filterNotNull()
    }

    private fun original(song: Song) = song.id.substringAfter(SEP)

    // a download from before the accounts were merged lacks the account in its id
    private fun account(song: Song): String =
        if (SEP in song.id) song.id.substringBefore(SEP) else song.playbackSource?.providerId?.let(::providerNamespace).orEmpty()

    private fun qualityScore(s: Song): Long {
        var score = 0L
        if (s.suffix.lowercase() in LOSSLESS) score += 2_000_000
        score += s.bitDepth.toLong() * 100_000
        score += s.sampleRateHz.toLong() / 100
        score += s.bitrateKbps.toLong()
        return score
    }

    fun mergeHomes(homes: List<HomeData?>): HomeData {
        val albums = ArrayList<Album>(); val recent = ArrayList<Album>(); val most = ArrayList<Album>(); val random = ArrayList<Album>()
        val playlists = ArrayList<Playlist>(); val artists = ArrayList<Artist>(); val starred = ArrayList<Song>()
        val perSource = ArrayList<List<HomeFeedSection>>()
        for ((idx, h) in homes.withIndex()) {
            if (h == null) continue
            albums += h.newReleases.map { router.wrap(it, idx) }
            recent += h.recentlyPlayed.map { router.wrap(it, idx) }
            most += h.mostPlayed.map { router.wrap(it, idx) }
            random += h.random.map { router.wrap(it, idx) }
            playlists += h.playlists.map { router.wrap(it, idx) }
            artists += h.artists.map { router.wrap(it, idx) }
            starred += h.starred.map { router.wrap(it, idx) }
            perSource += router.wrapSections(h.sections, idx)
        }
        return HomeData(
            newReleases = dedupAlbums(albums),
            recentlyPlayed = dedupAlbums(recent),
            mostPlayed = dedupAlbums(most),
            random = dedupAlbums(random),
            playlists = playlists,
            artists = dedupArtists(artists),
            starred = mergeLikedSongs(starred),
            // one shelf from each source in turn, so no catalogue buries the others
            sections = (0 until (perSource.maxOfOrNull { it.size } ?: 0)).flatMap { row -> perSource.mapNotNull { it.getOrNull(row) } },
        )
    }

    private companion object {
        val LOSSLESS = setOf("flac", "alac", "wav", "aiff", "aif", "aifc", "ape", "wv", "tta", "dsf", "dff", "iso")
    }
}
