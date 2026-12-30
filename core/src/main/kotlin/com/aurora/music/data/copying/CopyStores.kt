package com.aurora.music.data.copying

import com.aurora.music.data.CoverImage
import com.aurora.music.data.DetailedListeningRepository
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.GuestLikes
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.LOCAL_PLAYLIST_PREFIX
import com.aurora.music.data.LocalCatalog
import com.aurora.music.data.LocalFile
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.LocalStore
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.ORIGIN_MIX
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.PlaylistCovers
import com.aurora.music.data.ProcessingPresetCodec
import com.aurora.music.data.ServerType
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SongEdits
import com.aurora.music.data.TrackChoices
import com.aurora.music.data.artistKey
import com.aurora.music.data.stripMergeNamespace
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Reads what this device has into a copy and adds another device's copy to it. Playlists that are on both follow what was
 * changed last, so songs can leave those; nothing else here removes or replaces anything.
 */
class CopyStores(
    private val library: LocalCatalog,
    private val local: LocalStore,
    private val history: PlayHistoryStore,
    private val details: () -> DetailedListeningRepository,
    private val guests: GuestLikes,
    private val choices: TrackChoices,
    private val settings: SettingsStore,
    private val detailsOn: suspend () -> Boolean,
    private val limits: CopyLimits = CopyLimits(),
    private val covers: PlaylistCovers? = null,
    // a playlist here got another cover, with the one it had
    private val dressed: suspend (String, CoverImage?) -> Unit = { _, _ -> },
    // gets the ids of the playlists that came along
    private val changed: suspend (Set<String>) -> Unit = {},
) {
    private val mutex = Mutex()

    private suspend fun ready() {
        // without its files a device still has its lists, and what they pointed at the last time they were read
        try { library.ensureLoaded() } catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        if (library.songs.isNotEmpty()) withContext(Dispatchers.Default) { local.follow(library) }
    }

    /** How much of each there is, for the switches on the page. */
    suspend fun counts(): Map<CopyPart, Int> = withContext(Dispatchers.IO) {
        val lists = settings.copyLists()
        val types = ServerType.entries.filter { it.supportsGuest }
        linkedMapOf(
            CopyPart.PLAYLISTS to local.playlists().size + types.sumOf { guests.playlists(it).size } + lists.smart.size,
            CopyPart.LIKES to local.likedIds().size + types.sumOf { guests.count(it) + guests.likedCollections(it).size } + lists.follows.size +
                (lists.likedPlaylists - lists.mixes).size,
            CopyPart.HISTORY to history.snapshot().size,
            CopyPart.DETAILS to details().measured(),
            CopyPart.HIDDEN to lists.hidden.size + lists.blocked.size + choices.hidden.value.values.sumOf { it.size },
            CopyPart.MATCHES to choices.matches.value.size,
            CopyPart.PRESETS to lists.presets.orEmpty().count { it.travels },
            CopyPart.PINS to lists.pins.count(::travels),
        )
    }

    // the playlist an [id] on screen stands for, null for a saved mix and for one of a server or a service, also a guest's
    suspend fun playlist(id: String): OnePlaylist? = withContext(Dispatchers.IO) {
        val raw = stripMergeNamespace(id)
        val title = local.playlists().firstOrNull { it.id == raw && it.origin != ORIGIN_MIX }?.title
            ?: settings.copyLists().smart.firstOrNull { it.id == raw }?.name
        title?.let { OnePlaylist(raw, it) }
    }

    // a pin of the device's own albums and artists goes by ids that only exist here
    private fun travels(pin: com.aurora.music.data.Pin) = '@' !in pin.serverId && !pin.id.startsWith("local-album") && !pin.id.startsWith("local-artist") &&
        !pin.id.startsWith("local-dsd") && (pin.serverId != "local" || pin.id.startsWith(LOCAL_PLAYLIST_PREFIX) || pin.kind !in setOf("album", "artist", "folder"))

    private fun catalogSong(id: String): CopiedSong? = library.song(id)?.let { CopiedSong(id, it.title, it.artist, it.album, it.durationSec, CopyMatcher.tail(it.path)) }

    /** Whether the song with this [id] is a file here. Servers number their songs too, so the title has to agree. */
    private fun ownFile(id: String, title: String): Boolean {
        val raw = stripMergeNamespace(id)
        return raw.startsWith("local-") || library.song(raw)?.let { TrackMatch.identity(it.title) == TrackMatch.identity(title) } == true
    }

    // [only] leaves every playlist but that one out
    suspend fun write(parts: Set<CopyPart>, to: File, name: String, only: String? = null, onProgress: (Float) -> Unit = {}): CopyFile = withContext(Dispatchers.IO) {
        ready()
        val lists = settings.copyLists()
        val files = local.savedFiles()
        val types = ServerType.entries.filter { it.supportsGuest }
        val presets = lists.presets.orEmpty()
        val writer = CopyWriter(to, name, parts, if (CopyPart.PRESETS in parts) presets.count { !it.travels } else 0)
        try {
            val sent = HashSet<String>()
            fun song(id: String) {
                if (!sent.add(id)) return
                (catalogSong(id) ?: files[id]?.let { CopiedSong(id, it.title.orEmpty(), it.artist.orEmpty(), "", it.durationSec, CopyMatcher.tail(it.path.orEmpty())) })?.let(writer::song)
            }
            fun ownSong(id: String) = stripMergeNamespace(id).let { raw -> if (raw !in sent) catalogSong(raw)?.let { sent += raw; writer.song(it) } }
            if (CopyPart.PLAYLISTS in parts) {
                for (p in local.playlists()) {
                    if (only != null && p.id != only) continue
                    val lent = p.foreign.orEmpty().mapTo(HashSet()) { it.id }
                    p.trackIds.orEmpty().forEach { if (MERGE_NAMESPACE_SEP !in it && it !in lent) song(it) }
                    p.edited.orEmpty().keys.forEach { if (MERGE_NAMESPACE_SEP !in it && it !in lent) song(it) }
                    writer.playlist(p, covers?.copied(p.id))
                }
                types.forEach { type -> guests.playlists(type).forEach { if (only == null || it.id == only) writer.guestPlaylist(type, it, covers?.copied(it.id)) } }
                lists.smart.filter { only == null || it.id == only }.forEach(writer::smartPlaylist)
            }
            if (CopyPart.LIKES in parts) {
                local.likedIds().toList().let { ids -> ids.forEach(::song); writer.likes(ids) }
                for (type in types) {
                    guests.of(type).forEach { writer.guestSong(type, it) }
                    guests.likedCollections(type).forEach { writer.guestLike(type, it) }
                }
                lists.follows.forEach(writer::follow)
                writer.likedPlaylists((lists.likedPlaylists - lists.mixes).toList())
            }
            if (CopyPart.HIDDEN in parts) {
                for (h in lists.hidden) ownFile(h.id.orEmpty(), h.title.orEmpty()).let { own -> if (own) ownSong(h.id.orEmpty()); writer.hiddenSong(h, own) }
                lists.blocked.forEach(writer::blockedArtist)
                for ((collection, ids) in choices.hidden.value) {
                    val id = collection.substringAfter(':')
                    if (id.startsWith("local-") && !id.startsWith(LOCAL_PLAYLIST_PREFIX)) continue
                    if (id.startsWith(LOCAL_PLAYLIST_PREFIX)) ids.forEach(::song)
                    writer.hiddenIn(collection, ids.toList())
                }
            }
            if (CopyPart.MATCHES in parts) choices.matches.value.forEach { (key, choice) -> writer.match(key, choice) }
            if (CopyPart.PRESETS in parts) presets.filter { it.travels }.forEach(writer::preset)
            if (CopyPart.PINS in parts) lists.pins.filter(::travels).forEach(writer::pin)
            if (CopyPart.HISTORY in parts) {
                val plays = history.snapshot()
                plays.forEachIndexed { i, e ->
                    val own = ownFile((e.songId as String?).orEmpty(), (e.title as String?).orEmpty())
                    if (own) ownSong(e.songId)
                    if (!(e.songId as String?).isNullOrBlank() && e.timestamp > 0) writer.play(e, own)
                    if (i % 5_000 == 0) { ensureRunning(); onProgress(i.toFloat() / plays.size) }
                }
            }
            if (CopyPart.DETAILS in parts) eachDetail { d ->
                val own = ownFile(d.track.songId, d.track.title)
                if (own) ownSong(d.track.songId)
                if (d.track.songId.isNotBlank() && d.startedAt > 0) writer.detail(d, own)
            }
            val sha = writer.finish()
            CopyFile(to, to.length(), sha)
        } catch (e: Throwable) {
            runCatching { writer.close() }
            to.delete()
            throw e
        }
    }

    private suspend fun ensureRunning() = kotlinx.coroutines.currentCoroutineContext().let { if (!(it[kotlinx.coroutines.Job]?.isActive ?: true)) throw CancellationException() }

    // a month at a time, because years of them don't have to fit in memory together
    private suspend fun eachDetail(use: (DetailedPlay) -> Unit) {
        val repository = details()
        if (repository.measured() == 0) return
        var from = repository.summary().since ?: return
        val end = System.currentTimeMillis() + DAY_MS
        while (from < end) {
            ensureRunning()
            repository.plays(from, from + MONTH_MS).forEach { if (!it.imported) use(it) }
            from += MONTH_MS
        }
        repository.plays(end, Long.MAX_VALUE).forEach { if (!it.imported && it.startedAt >= from) use(it) }
    }

    /** What [copy] would change, without changing it. */
    suspend fun preview(copy: CopyPackage): CopyResult = mutex.withLock { Run(copy, dry = true).all() }

    /** Adds [copy], or fails and leaves everything as it was. Once begun it isn't stopped halfway. */
    suspend fun merge(copy: CopyPackage): CopyResult = mutex.withLock {
        withContext(NonCancellable) {
            val run = Run(copy, dry = false)
            val result = try { run.all() } catch (failure: Throwable) {
                run.takeBack()
                throw failure
            }
            run.worn.forEach { (id, before) -> runCatching { dressed(id, before) } }
            // a sync that found nothing new leaves the pages alone
            if (!result.changesNothing || copy.parts != setOf(CopyPart.PLAYLISTS)) runCatching { changed(copy.playlistIds) }
            result
        }
    }

    private inner class Run(private val copy: CopyPackage, private val dry: Boolean) {
        // newest first, the way they are taken back
        private val undo = ArrayDeque<suspend () -> Unit>()
        private val added = LinkedHashMap<CopyPart, Int>().apply { copy.parts.forEach { put(it, 0) } }
        private val same = LinkedHashMap<CopyPart, Int>()
        private var grownPlaylists = 0
        private var grownSongs = 0
        private var cutSongs = 0
        private var renewedSmart = 0
        private var renamed = 0
        private var described = 0
        private var covered = 0
        var worn: Map<String, CoverImage?> = emptyMap()
            private set
        private val unmatched = LinkedHashMap<String, UnmatchedSong>()
        private lateinit var matcher: CopyMatcher

        private fun count(part: CopyPart, merged: Merged<*>) = count(part, merged.added, merged.same)
        private fun count(part: CopyPart, new: Int, there: Int) { added.merge(part, new, Int::plus); same.merge(part, there, Int::plus) }

        suspend fun takeBack() { for (step in undo) try { step() } catch (_: Exception) { /* the others can still be taken back */ } }

        suspend fun all(): CopyResult = withContext(Dispatchers.IO) {
            ready()
            matcher = CopyMatcher(library.songs, local.savedFiles().filterKeys { library.song(it) == null })
            val known = playlistIds()
            playlistsAndLikes()
            guests()
            covers(known)
            val picks = choices.merge(if (CopyPart.MATCHES in copy.parts) copy.matches else emptyMap(), if (CopyPart.HIDDEN in copy.parts) hiddenIn() else emptyMap(), dry)
            undo.addFirst { picks.undo() }
            count(CopyPart.MATCHES, picks.matches, picks.sameMatches)
            count(CopyPart.HIDDEN, picks.hidden, picks.sameHidden)
            val plays = plays()
            val statistics = detailed(plays)
            // the last step and a single edit, so there is nothing to take back in it
            val presetsLeftOut = lists()
            CopyResult(added.filterKeys { it in copy.parts }, same.filterKeys { it in copy.parts }, grownPlaylists, grownSongs, cutSongs, renewedSmart, plays?.leftOut ?: 0,
                plays?.add.orEmpty().count { it.songId.startsWith(com.aurora.music.data.IMPORTED_SONG_PREFIX) && it.origin == null }, statistics,
                presetsLeftOut + copy.presetsLeftOut, unmatched.values.take(CopyResult.MAX_UNMATCHED), unmatched.size, renamed, described, covered)
        }

        /**
         * The id a song of the other device has here, or the one it waits under until its file comes. Null when that device
         * lost the file itself and nobody knows what it was. A song that was taken [out] of a playlist isn't missed here.
         */
        private fun here(id: String, files: MutableMap<String, LocalFile>?, out: Boolean = false): String? {
            val song = copy.songs[id]?.takeIf { it.title.isNotBlank() } ?: run {
                if (files != null && !out) unmatched.putIfAbsent(id, UnmatchedSong())
                return null
            }
            val found = matcher.find(song)
            if (found != null && library.song(found.id) != null) return found.id
            val missing = found?.id ?: CopyMatcher.missingId(song)
            if (files != null) {
                if (!out) unmatched.putIfAbsent(missing, UnmatchedSong(song.title, song.artist))
                if (found == null) files.putIfAbsent(missing, LocalFile(song.path, song.title, song.artist, song.durationSec))
            }
            return missing
        }

        private suspend fun playlistsAndLikes() {
            val files = HashMap<String, LocalFile>()
            val playlists = if (CopyPart.PLAYLISTS !in copy.parts) emptyList() else copy.playlists.map { p ->
                val lent = p.foreign.orEmpty().mapTo(HashSet()) { it.id }
                val songs = p.trackIds.orEmpty().toSet()
                fun own(id: String) = if (MERGE_NAMESPACE_SEP in id || id in lent) id else here(id, files, out = id !in songs)
                p.copy(trackIds = songs.mapNotNull(::own).distinct(), edited = SongEdits.renamed(p.edited, ::own))
            }
            val likes = if (CopyPart.LIKES !in copy.parts) emptyList() else copy.likedIds.mapNotNull { here(it, files) }.distinct()
            fun merged(now: List<LocalPlaylist>, liked: List<String>) = localPlaylistMerge.merge(now, playlists) to union(liked, likes, infront = true) { it }
            var counted: Pair<Merged<LocalPlaylist>, Merged<String>>? = null
            if (dry) counted = merged(local.playlists(), local.likedIds().toList())
            else local.merge { now, liked ->
                val (lists, hearts) = merged(now, liked).also { counted = it }
                if (!lists.changed && hearts.added == 0) null else LocalStore.Addition(lists.list, hearts.list, files)
            }?.let { token -> undo.addFirst { local.rollbackBackup(token) } }
            val (lists, hearts) = counted!!
            count(CopyPart.PLAYLISTS, lists)
            count(CopyPart.LIKES, hearts)
            grownPlaylists += lists.grown
            grownSongs += lists.grownSongs
            cutSongs += lists.cutSongs
            renamed += lists.renamed
            described += lists.described
        }

        private fun guests() {
            val likes = CopyPart.LIKES in copy.parts
            val lists = CopyPart.PLAYLISTS in copy.parts
            val more = guests.merge(if (likes) copy.guestSongs else emptyMap(), if (likes) copy.guestLikes else emptyMap(), if (lists) copy.guestPlaylists else emptyMap(), dry)
            undo.addFirst { more.undo() }
            count(CopyPart.LIKES, more.likes)
            count(CopyPart.PLAYLISTS, more.playlists)
            grownPlaylists += more.playlists.grown
            grownSongs += more.playlists.grownSongs
            cutSongs += more.playlists.cutSongs
            renamed += more.playlists.renamed
            described += more.playlists.described
        }

        private fun playlistIds(): Set<String> = local.playlists().mapTo(HashSet()) { it.id } + ServerType.entries.filter { it.supportsGuest }.flatMap { type -> guests.playlists(type).map { it.id } }

        // [known] were there before this copy, so only their covers count as changed
        private fun covers(known: Set<String>) {
            if (covers == null || CopyPart.PLAYLISTS !in copy.parts) return
            val here = if (dry) known else playlistIds()
            val more = covers.merge(copy.covers.filterKeys { it in here }, dry)
            undo.addFirst { more.undo() }
            worn = more.worn.filterKeys { it in known }
            covered = worn.size
        }

        private fun hiddenIn(): Map<String, List<String>> = copy.hiddenIn.mapValues { (collection, ids) ->
            // songs of a service keep their id; only the files of a device have another one here
            if (LOCAL_PLAYLIST_PREFIX in collection) ids.mapNotNull { if (it in copy.songs) here(it, null) else it } else ids
        }

        // a play keeps what it says about its song, and points at the file here when there is one
        private fun relinked(e: PlayEvent, own: Boolean): PlayEvent {
            if (!own) return if (clashes(e.songId, e.title)) e.copy(songId = unlinked(e.artist, e.title), albumId = "", artistId = "") else e
            val song = file(e.songId, e.title, e.artist, e.album, e.durationSec) ?: return e.copy(songId = unlinked(e.artist, e.title))
            return e.copy(songId = song.id, albumId = song.albumId, artistId = song.artistId, artworkUrl = song.artworkUrl)
        }

        private fun file(id: String, title: String, artist: String, album: String, durationSec: Int): Song? {
            val known = copy.songs[stripMergeNamespace(id)]?.takeIf { TrackMatch.identity(it.title) == TrackMatch.identity(title) }
            return matcher.find(known ?: CopiedSong(id, title, artist, album, durationSec))?.takeIf { library.song(it.id) != null }
        }

        // a number that is one song on the server over there and another file here
        private fun clashes(id: String, title: String) = MERGE_NAMESPACE_SEP !in id && library.song(id)?.let { TrackMatch.identity(it.title) != TrackMatch.identity(title) } == true
        private fun unlinked(artist: String, title: String) = com.aurora.music.data.IMPORTED_SONG_PREFIX + TrackMatch.key(artist, title)

        private suspend fun plays(): HistoryAdditions? {
            if (CopyPart.HISTORY !in copy.parts) return null
            val incoming = copy.history.map { relinked(it.event, it.own) }
            val more = if (dry) HistoryMerge.additions(history.snapshot(), incoming, PlayHistoryStore.MAX)
                else history.merge { HistoryMerge.additions(it, incoming, PlayHistoryStore.MAX) }.also { undo.addFirst { history.undoMerge(it) } }
            count(CopyPart.HISTORY, more.add.size, more.same)
            return more
        }

        /** True when the statistics came in but are switched off here. */
        private suspend fun detailed(plays: HistoryAdditions?): Boolean {
            val on = detailsOn()
            val incoming = if (CopyPart.DETAILS !in copy.parts) emptyList() else copy.details
            val repository = details()
            val known = if (incoming.isEmpty()) emptySet() else repository.known(incoming.map { it.play.id })
            val fresh = incoming.distinctBy { it.play.id }.filter { it.play.id !in known }.map { (it.play to it.own).let { (play, own) -> relinked(play, own) } }
            count(CopyPart.DETAILS, fresh.size, incoming.size - fresh.size)
            val fromHistory = plays?.add.orEmpty()
            if (dry || fresh.isEmpty() && (!on || fromHistory.isEmpty())) return !on && fresh.isNotEmpty()
            // the detailed statistics also hold the history, without the plays that were measured. some of what they took
            // from it before can be measured now
            val affected = if (fresh.isEmpty()) emptyList() else {
                val from = fresh.minOf { it.startedAt } - DAY_MS
                val to = fresh.maxOf { it.endedAt } + DAY_MS
                history.snapshot().filter { it.timestamp in from..to }
            }
            undo.addFirst {
                repository.remove(fresh.map { it.id })
                if (on) { repository.removeHistory(fromHistory); repository.importHistory(affected - fromHistory.toSet()) }
            }
            if (fresh.isNotEmpty()) repository.add(fresh)
            if (on) repository.importHistory((affected + fromHistory).distinct())
            return !on && fresh.isNotEmpty()
        }

        private fun relinked(play: DetailedPlay, own: Boolean): DetailedPlay {
            val t = play.track
            if (!own) return if (clashes(t.songId, t.title)) play.copy(track = t.copy(songId = unlinked(t.artist, t.title), albumId = "", artistId = "")) else play
            val song = file(t.songId, t.title, t.artist, t.album, t.durationSec)
            return play.copy(track = if (song == null) t.copy(songId = unlinked(t.artist, t.title)) else t.copy(songId = song.id, albumId = song.albumId, artistId = song.artistId))
        }

        private suspend fun lists(): Int {
            var leftOut = 0
            val hidden = if (CopyPart.HIDDEN !in copy.parts) emptyList() else copy.hiddenSongs.map { h ->
                if (!h.own) h.song else {
                    val song = h.song
                    val id = file(song.id.orEmpty(), song.title.orEmpty(), song.artist.orEmpty(), song.album.orEmpty(), song.durationSec ?: 0)?.id
                    song.copy(id = id ?: CopyMatcher.missingId(CopiedSong("", song.title.orEmpty(), song.artist.orEmpty(), "", song.durationSec ?: 0)))
                }
            }
            fun merged(now: CopyLists): CopyLists {
                val counts = !counted
                counted = true
                fun <T> Merged<T>.noted(part: CopyPart): List<T> = list.also { if (counts && part in copy.parts) count(part, this) }
                fun <T> of(part: CopyPart, list: List<T>) = if (part in copy.parts) list else emptyList()
                val liked = union(now.likedPlaylists.toList(), of(CopyPart.LIKES, copy.likedPlaylists)) { it }
                val presets = now.presets?.let { mine ->
                    val fresh = union(mine, of(CopyPart.PRESETS, copy.presets)) { it.id }
                    val fit = fresh.list.take(maxOf(ProcessingPresetCodec.MAX_PRESETS, mine.size)).takeIf { fresh.added > 0 && runCatching { ProcessingPresetCodec.encode(it) }.isSuccess } ?: mine
                    leftOut = mine.size + fresh.added - fit.size
                    Merged(fit, fit.size - mine.size, fresh.same).noted(CopyPart.PRESETS)
                }
                if (now.presets == null) leftOut = of(CopyPart.PRESETS, copy.presets).size
                return now.copy(
                    smart = mergeSmart(now.smart, of(CopyPart.PLAYLISTS, copy.smartPlaylists)).also { if (counts) renewedSmart = it.grown }.noted(CopyPart.PLAYLISTS),
                    hidden = union(now.hidden, hidden) { listOf(TrackMatch.key(it.artist.orEmpty(), it.title.orEmpty()), it.durationSec) }.noted(CopyPart.HIDDEN),
                    blocked = union(now.blocked, of(CopyPart.HIDDEN, copy.blockedArtists)) { artistKey(it) }.noted(CopyPart.HIDDEN),
                    follows = union(now.follows, of(CopyPart.LIKES, copy.follows)) { it.account to it.id }.noted(CopyPart.LIKES),
                    likedPlaylists = liked.noted(CopyPart.LIKES).let { if (liked.added == 0) now.likedPlaylists else it.toSet() },
                    pins = union(now.pins, of(CopyPart.PINS, copy.pins)) { Triple(it.id, it.kind, it.serverId) }.noted(CopyPart.PINS),
                    presets = presets,
                )
            }
            if (dry) merged(settings.copyLists()) else settings.changeCopyLists(::merged)
            return leftOut
        }

        // an edit that is tried again would count twice
        private var counted = false
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val MONTH_MS = 30 * DAY_MS
    }
}

/** Why something went wrong, for the page: a disk without room says so in many ways. */
internal fun copyProblem(error: Throwable, dir: File): String = when {
    error is CopyException -> error.code
    generateSequence(error) { it.cause }.take(8).any { it is IOException || it.javaClass.simpleName.startsWith("SQLiteFull") } &&
        (dir.usableSpace < 16L shl 20 || generateSequence(error) { it.cause }.take(8).any { e -> e.message.orEmpty().let { "ENOSPC" in it || "No space" in it || "not enough space" in it } }) -> CopyException.STORAGE_FULL
    else -> CopyException.FAILED
}
