package com.aurora.music.data

import com.aurora.music.data.settings.CollectionSettings
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// the hearts: a song is liked when its own source likes it or any other active account likes the same recording
class Likes(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    // a generated mix keeps its like as a saved copy; null means the copy could not be made
    private val toggleMix: suspend (String) -> Boolean? = { null },
    // stations and podcasts are no source's, so their hearts keep aurora's radio favourites and podcast follows
    private val appItems: CollectionSettings? = null,
    private val savePlaylistLike: suspend (String, Boolean) -> Unit,
) {
    val ledger = LikeLedger(repository::likeSources) { repository.activeSession }

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()
    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val failures: SharedFlow<Unit> = _failures.asSharedFlow()

    private var serverLikedIds: Set<String> = emptySet()
    private var playlistIds: Set<String> = emptySet()
    // replaced, never mutated, so a lookup can read it off this thread
    private var checked: Set<String> = emptySet()
    private var lastAsked: List<Song>? = null
    private var edits = 0
    private var resets = 0
    private val inFlight = mutableListOf<String>()
    private var ledgerLoad: Job? = null
    private var starredLoad: Job? = null
    private var elsewhere: Set<String> = emptySet()
    private var recountJob: Job? = null
    private var stationIds: Set<String> = emptySet()
    private var shows: List<Podcast> = emptyList()
    private val episodes = HashMap<String, Song>()
    private val seen = object : LinkedHashMap<String, Pair<Song, String>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Song, String>>?) = size > SEEN_CAP
    }

    init {
        scope.launch { ledger.revision.collect { recount() } }
        scope.launch { repository.likesElsewhere.collect { (song, liked) -> note(song, liked) } }
        appItems?.let { s ->
            scope.launch {
                combine(s.radioFavorites, s.podcastSubs, ::Pair).collect { (stations, subs) ->
                    stationIds = stations.mapTo(HashSet()) { "radio:${it.uuid}" }
                    shows = subs
                    publish()
                }
            }
        }
    }

    private fun publish() {
        _likedIds.value = if (appItems == null) serverLikedIds + elsewhere + playlistIds
            else (serverLikedIds + elsewhere).filterNotTo(HashSet(), ::keptByAurora) + playlistIds + stationIds +
                episodes.values.filter { followed(it) }.map { it.id }
    }

    private fun showOf(song: Song): String? = song.podcastFeed() ?: shows.firstOrNull { it.displayTitle.equals(song.album, true) }?.feedUrl
    private fun followed(song: Song): Boolean = showOf(song)?.let { feed -> shows.any { it.feedUrl == feed } } == true

    private fun toggleKept(song: Song, settings: CollectionSettings) {
        scope.launch {
            val ok = attempt(false) {
                if (song.isRadio()) {
                    if (song.id in stationIds) settings.deleteRadioStation(song.id.removePrefix("radio:")) else settings.saveRadioStation(song.toStation())
                    return@attempt true
                }
                episodes[song.id] = song
                val feed = showOf(song) ?: return@attempt false
                if (followed(song)) settings.deletePodcast(feed)
                else settings.savePodcast(Podcast(feedUrl = feed, title = song.album.ifBlank { song.artist }, imageUrl = song.artworkUrl))
                true
            }
            if (!ok) _failures.tryEmit(Unit)
        }
    }

    // only the matching leaves this thread; seen stays here, where even a get reorders it
    private fun recount() {
        val snapshot = seen.entries.map { it.key to it.value }
        recountJob?.cancel()
        recountJob = scope.launch {
            elsewhere = withContext(Dispatchers.Default) {
                snapshot.mapNotNullTo(HashSet<String>()) { (id, entry) -> id.takeIf { ledger.likedAnywhere(entry.first, entry.second) } }
            }
            publish()
        }
    }

    fun setLikedPlaylists(ids: Set<String>) {
        playlistIds = ids
        publish()
    }

    // likes belong to the account, so the incoming one starts from its own
    fun reset() {
        resets++
        ledgerLoad?.cancel()
        starredLoad?.cancel()
        recountJob?.cancel()
        serverLikedIds = emptySet()
        elsewhere = emptySet()
        checked = emptySet()
        lastAsked = null
        seen.clear()
        publish()
        refresh()
    }

    // a library change renames ids, so restart drops a fetch still answering for the old ones
    fun refresh(restart: Boolean = false) {
        if (restart) { starredLoad?.cancel(); ledgerLoad?.cancel() }
        if (starredLoad?.isActive != true) starredLoad = scope.launch {
            val before = edits
            val fetched = attempt(null) {
                try { repository.starredIds() } catch (e: SilentSources) { e.likedIds + serverLikedIds.filter(e::covers) }
            } ?: return@launch
            // a like toggled mid-fetch makes the fetched set stale
            if (before != edits) return@launch
            serverLikedIds = fetched - inFlight.toSet() + inFlight.filter { it in serverLikedIds }
            publish()
            attempt(Unit) { repository.markDownloadsLiked(fetched, true) }
        }
        // a streaming library of likes can take a while; a resume meanwhile doesn't start another
        if (ledgerLoad?.isActive != true) ledgerLoad = scope.launch { ledger.refresh() }
    }

    // a short list on screen, keyed and asked about together
    fun check(songs: List<Song>) {
        checkVisible(songs)
        checkList(songs)
    }

    /** The playing song and those around it in the queue, one question for all of them instead of one with each song. */
    fun checkPlaying(song: Song, queue: List<Song>, index: Int) {
        checkVisible(listOf(song))
        checkList(listOf(song) + likeWindow(queue, index / LIKE_BUCKET))
    }

    // the rows near the scroll position; keying them is what lets another account's like show
    fun checkVisible(songs: List<Song>) {
        val fresh = songs.filter { s -> s.id.isNotEmpty() && seen[s.id]?.first?.let { it.title != s.title || it.artist != s.artist } ?: true }.distinctBy { it.id }
        if (fresh.isEmpty()) return
        scope.launch {
            if (appItems != null) fresh.forEach { if (it.isPodcast()) episodes[it.id] = it }
            val keyed = withContext(Dispatchers.Default) { fresh.map { it to recordingKey(it.title) } }
            keyed.forEach { seen[it.first.id] = it }
            recount()
        }
    }

    // a starred set can be partial, so ones it doesn't have are asked about, once per list
    fun checkList(songs: List<Song>) {
        if (songs === lastAsked) return
        lastAsked = songs
        val known = serverLikedIds
        val done = checked
        val before = edits
        val account = resets
        scope.launch {
            val toCheck = withContext(Dispatchers.Default) {
                songs.mapNotNull { s -> s.id.takeIf { it.isNotEmpty() && it !in known && it !in done && !(appItems != null && keptByAurora(it)) } }.distinct()
            }
            if (toCheck.isEmpty()) return@launch
            val answer = attempt(null) {
                try { repository.likedSongIds(toCheck) to emptySet<String>() } catch (e: PartialLikes) { e.liked to e.unanswered }
            }
            // the old account's answer means nothing now
            if (account != resets) return@launch
            // a like toggled meanwhile or a silent source gets the list asked again
            val stale = before != edits
            if ((answer == null || answer.second.isNotEmpty() || stale) && lastAsked === songs) lastAsked = null
            if (stale) return@launch
            val (liked, unanswered) = answer ?: return@launch
            checked = checked + toCheck.filterNot { it in unanswered }
            attempt(Unit) { repository.markDownloadsLiked(liked, true) }
            if (liked.isNotEmpty()) {
                serverLikedIds = serverLikedIds + liked
                publish()
            }
        }
    }

    // liked somewhere else in the app, and already told to its source
    private suspend fun note(song: Song, liked: Boolean) {
        serverLikedIds = if (liked) serverLikedIds + song.id else serverLikedIds - song.id
        edits++
        ledger.note(song, liked)
        publish()
        attempt(Unit) { repository.markDownloadsLiked(listOf(song.id), liked) }
    }

    // what a connected device reports for the song it plays
    fun remote(id: String, liked: Boolean) {
        serverLikedIds = if (liked) serverLikedIds + id else serverLikedIds - id
        publish()
    }

    // songs toggle on the source they play from; album, artist and playlist likes stay with the active source
    fun toggle(id: String, kind: String = "song") {
        if (kind == com.aurora.music.foryou.MIX_KIND) {
            scope.launch { if (attempt(null) { toggleMix(id) } == null) _failures.tryEmit(Unit) }
            return
        }
        if (id.isEmpty() || id.startsWith("aurora-mix:") || !(if (kind == "song") repository.canLikeSong(id) else repository.canLike(id))) return
        when (kind) {
            "song" -> toggle(seen[id]?.first ?: Song(id, "", "", "", "", 0))
            "playlist" -> {
                val now = id !in _likedIds.value
                playlistIds = if (now) playlistIds + id else playlistIds - id
                scope.launch { attempt(Unit) { savePlaylistLike(id, now) } }
                // backends that can't star playlists keep the local like
                launchChange(id, now, report = false) { repository.setStarred(id, now, "playlist") }
            }
            else -> {
                val now = id !in serverLikedIds
                launchChange(id, now) { repository.setStarred(id, now, kind) }
            }
        }
    }

    fun toggle(song: Song) {
        appItems?.takeIf { keptByAurora(song.id) }?.let { return toggleKept(song, it) }
        if (song.id.isEmpty() || song.id.startsWith("aurora-mix:") || !repository.canLikeSong(song.id)) return
        val now = !ownLiked(song)
        launchChange(song.id, now) { setOwn(song, now) }
    }

    suspend fun options(song: Song): List<LikeOption> = if (appItems != null && keptByAurora(song.id)) emptyList() else ledger.options(song, song.id in serverLikedIds)

    fun likedSources(): List<LikedSource> = ledger.likedSources(repository.mergedSources)

    // the menu's choice for one account; the playing one is the heart's own toggle
    suspend fun set(song: Song, option: LikeOption, liked: Boolean): List<LikeOption> {
        if (option.playing) change(song.id, liked) { setOwn(song, liked) }
        else if (option.available) change("${option.key}$MERGE_NAMESPACE_SEP${option.id}", liked) { ledger.set(song, option.key, liked) ?: false }
        return options(song)
    }

    private fun ownLiked(song: Song): Boolean =
        song.id in serverLikedIds || ledger.owner(song.id)?.let { ledger.likedOn(it.first, song) } == true

    private suspend fun setOwn(song: Song, liked: Boolean): Boolean {
        // a guest source has no account for the ledger to write to; it keeps the like on this device
        if (!repository.canLike(song.id) && repository.likesLocally(song.id)) return repository.setStarred(song.id, liked)
        val key = ledger.owner(song.id)?.first?.takeUnless { song.id.startsWith("cached:") }
        return key?.let { ledger.set(song, it, liked) } ?: repository.setStarred(song.id, liked)
    }

    private fun launchChange(id: String, liked: Boolean, report: Boolean = true, call: suspend () -> Boolean) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { change(id, liked, report, call) }
    }

    // a like can wait for its song to be looked up, and an unlike sent meanwhile would be overtaken by it
    private val turns = HashMap<String, Mutex>()

    private suspend fun change(id: String, liked: Boolean, report: Boolean = true, call: suspend () -> Boolean) {
        serverLikedIds = if (liked) serverLikedIds + id else serverLikedIds - id
        edits++
        inFlight += id
        publish()
        attempt(Unit) { repository.markDownloadsLiked(listOf(id), liked) }
        val ok = attempt(false) { turns.getOrPut(id) { Mutex() }.withLock { call() } }
        if (!ok && (id in serverLikedIds) == liked) {
            serverLikedIds = if (liked) serverLikedIds - id else serverLikedIds + id
            attempt(Unit) { repository.markDownloadsLiked(listOf(id), !liked) }
        }
        edits++
        inFlight -= id
        if (id !in inFlight) turns -= id
        publish()
        if (!ok && report) _failures.tryEmit(Unit)
    }

    private companion object {
        const val SEEN_CAP = 5000
    }
}

// a station or podcast episode, whose heart aurora keeps whatever the source
fun keptByAurora(id: String): Boolean = id.startsWith("radio:") || id.startsWith("podcast:")

// scroll moves in buckets of this many rows, so hearts resolve per bucket, not per frame
const val LIKE_BUCKET = 50

// the bucket plus one before and two after, enough for any screen
fun likeWindow(songs: List<Song>, bucket: Int): List<Song> {
    val from = ((bucket - 1) * LIKE_BUCKET).coerceIn(0, songs.size)
    return songs.subList(from, ((bucket + 3) * LIKE_BUCKET).coerceIn(from, songs.size))
}
