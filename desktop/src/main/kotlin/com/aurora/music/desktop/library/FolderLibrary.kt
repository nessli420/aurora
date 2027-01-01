package com.aurora.music.desktop.library

import com.aurora.music.data.ArtistSeparators
import com.aurora.music.data.CueSheets
import com.aurora.music.data.LocalArtistIndex
import com.aurora.music.data.LocalCatalog
import com.aurora.music.data.LocalCatalogIndex
import com.aurora.music.data.SacdLink
import com.aurora.music.data.songs
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.ProbeResult
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.platform.pathKey
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Song
import com.aurora.music.desktop.audio.gainTags
import com.aurora.music.playback.loudness.GainTags
import com.aurora.music.playback.loudness.withGain
import com.aurora.music.playback.sacd.SacdFileInput
import com.aurora.music.playback.sacd.SacdImage
import com.aurora.music.util.AppLog
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class LibraryScan(val running: Boolean = false, val scanned: Int = 0, val total: Int = 0)

class FolderLibrary(
    dir: File,
    private val folders: suspend () -> List<String>,
    private val fileUri: (String) -> String,
    private val scope: CoroutineScope,
    private val gainProvider: (String) -> GainTags? = { null },
    private val separatorsProvider: suspend () -> ArtistSeparators = { ArtistSeparators() },
    private val probe: (File, AtomicBoolean) -> ProbeResult = FfmpegDecoder::probe,
    // the folder a drive is mounted on is still there without the drive, but empty; on windows it goes with the drive
    private val drivesLeaveFolders: Boolean = !HostPlatform.isWindows,
) : LocalCatalog, AutoCloseable {
    private val index = LibraryIndex(File(dir, "index.json"))
    private val covers = File(dir, "covers")
    private val mutex = Mutex()
    private val prober = Dispatchers.IO.limitedParallelism(4)
    private val probing = ConcurrentHashMap.newKeySet<AtomicBoolean>()
    @Volatile private var closed = false

    @Volatile private var loaded = false
    override val isLoaded get() = loaded
    @Volatile private var scannedAt = 0L
    @Volatile private var tracks: List<IndexedTrack> = emptyList()
    @Volatile private var cues: List<IndexedCue> = emptyList()
    @Volatile override var songs: List<Song> = emptyList(); private set
    @Volatile override var albums: List<Album> = emptyList(); private set
    @Volatile override var artists: List<Artist> = emptyList(); private set
    @Volatile override var folderRoot: String = ""; private set
    @Volatile private var rawSongs: List<Song> = emptyList()
    @Volatile private var byId: Map<String, Song> = emptyMap()
    @Volatile private var byAlbum: Map<String, List<Song>> = emptyMap()
    @Volatile private var positions: Map<String, Int> = emptyMap()
    @Volatile private var dirOf: Map<String, String> = emptyMap()
    @Volatile private var matchIndex: Map<String, List<Song>> = emptyMap()
    @Volatile private var artistIndex = LocalArtistIndex(emptyList(), ArtistSeparators())
    @Volatile private var appliedSeparators: ArtistSeparators? = null

    private val _scan = MutableStateFlow(LibraryScan())
    val scan: StateFlow<LibraryScan> = _scan.asStateFlow()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    override suspend fun ensureLoaded() {
        val separators = separatorsProvider()
        if (loaded && separators == appliedSeparators) return
        mutex.withLock {
            val current = separatorsProvider()
            if (!loaded) {
                val cached = withContext(Dispatchers.IO) { index.read() }
                if (cached != null && cached.folders == configured()) {
                    withContext(Dispatchers.IO) { publish(cached.tracks, cached.cues, current) }
                    loaded = true
                    scannedAt = System.nanoTime() // the refresh below counts already
                    scope.launch {
                        runCatching { refresh(cached.folders) }.onFailure { if (it !is CancellationException) AppLog.e(TAG, "Library refresh failed", it) }
                    }
                } else {
                    scan(cached?.tracks.orEmpty(), cached?.cues.orEmpty(), current)
                    loaded = true
                }
            } else if (current != appliedSeparators) withContext(Dispatchers.Default) { indexArtists(current) }
        }
    }

    // an unchanged scan of the folders the index was read for skips the rewrite and republish
    suspend fun refresh(indexedFolders: List<String>? = null) = mutex.withLock {
        val cached = if (loaded) null else withContext(Dispatchers.IO) { index.read() }
        scan(if (loaded) tracks else cached?.tracks.orEmpty(), if (loaded) cues else cached?.cues.orEmpty(), separatorsProvider(), indexedFolders)
        loaded = true
    }

    /** the store of measured levels has new ones. */
    suspend fun takeLevels() = mutex.withLock {
        if (!loaded) return@withLock
        withContext(Dispatchers.IO) { publish(tracks, cues, separatorsProvider()) }
        _revision.value++
    }

    // for coming back to the window: shows no progress, and does nothing more when the folders are as they were
    suspend fun refreshIfOlderThan(ms: Long) {
        fun due() = loaded && System.nanoTime() - scannedAt >= ms * 1_000_000
        if (due()) mutex.withLock { if (due()) scan(tracks, cues, separatorsProvider(), configured(), quiet = true) }
    }

    override fun close() {
        closed = true
        val deadline = System.nanoTime() + CLOSE_TIMEOUT_NS
        while (probing.isNotEmpty() && System.nanoTime() < deadline) {
            probing.forEach { it.set(true) }
            Thread.sleep(5)
        }
    }

    override fun song(id: String): Song? = byId[id]

    override fun findMatch(artist: String, title: String, durationSec: Int): Song? =
        LocalCatalogIndex.findMatch(matchIndex, artist, title, durationSec)

    override fun browse(path: String): Pair<List<String>, List<Song>> = LocalCatalogIndex.browse(path, folderRoot, songs, dirOf, positions)

    override fun songsByAlbumId(albumId: String): List<Song> = byAlbum[albumId].orEmpty()
    override fun artist(id: String): Artist? = artistIndex.artist(id)
    override fun songsByArtistId(artistId: String): List<Song> = artistIndex.songsBy(artistId)
    override fun albumsByArtistId(artistId: String): List<Album> =
        songsByArtistId(artistId).map { it.albumId }.distinct().mapNotNull { id -> albums.firstOrNull { it.id == id } }

    private suspend fun configured(): List<String> =
        folders().map { File(it).absoluteFile.normalize().path }.distinctBy(::pathKey)

    private suspend fun scan(previous: List<IndexedTrack>, previousCues: List<IndexedCue>, separators: ArtistSeparators,
        indexedFolders: List<String>? = null, quiet: Boolean = false) = withContext(Dispatchers.IO) {
        val roots = configured()
        val known = previous.groupBy { pathKey(it.path) }
        if (!quiet) _scan.value = LibraryScan(running = true)
        try {
            val (available, missing) = roots.partition { isThere(it, previous) }
            val files = audioFiles(available)
            val foundCues = files.sheets.mapNotNull { file -> runCatching { IndexedCue(file.path, CueSheets.decode(file.readBytes())) }.getOrNull() }
            if (!quiet) _scan.value = LibraryScan(true, 0, files.songs.size)
            val present = covers.list()?.toHashSet().orEmpty()
            val found = coroutineScope {
                files.songs.map { (file, attributes) ->
                    async(prober) {
                        entries(file, attributes, known[pathKey(file.path)].orEmpty(), present).also { if (!quiet) _scan.update { it.copy(scanned = it.scanned + 1) } }
                    }
                }.awaitAll()
            }.flatten()
            scannedAt = System.nanoTime()
            // keep what is on unplugged drives and in folders that can't be read right now until they return
            val away = (missing + files.unread).mapTo(HashSet(), ::pathKey)
            val read = (found.map { it.path } + foundCues.map { it.path }).mapTo(HashSet(), ::pathKey)
            fun kept(path: String) = away.isNotEmpty() && pathKey(path) !in read && upwards(path).any(away::contains)
            val next = found + previous.filter { kept(it.path) }
            val nextCues = foundCues + previousCues.filter { kept(it.path) }
            val changed = next.toSet() != tracks.toSet() || nextCues.toSet() != cues.toSet()
            if (!changed && roots == indexedFolders) return@withContext
            publish(next, nextCues, separators)
            if (changed) _revision.value++
            // the index only spares the next start from reading every file again, so the songs stay when it can't be saved
            try {
                index.write(roots, next, nextCues)
                val used = next.mapTo(HashSet()) { it.cover }
                covers.listFiles()?.filter { it.isFile && it.name !in used }?.forEach(File::delete)
            } catch (e: Exception) {
                AppLog.e(TAG, "Library index not saved", e)
            }
        } finally {
            if (!quiet) _scan.value = LibraryScan()
        }
    }

    private fun mayMissItsDrive(folder: File) = drivesLeaveFolders && folder.list()?.isEmpty() == true

    private fun isThere(root: String, previous: List<IndexedTrack>): Boolean {
        val folder = File(root).takeIf(File::isDirectory) ?: return false
        return !mayMissItsDrive(folder) || previous.none { pathKey(root) in upwards(it.path) }
    }

    private class AudioFiles {
        val songs = ArrayList<Pair<File, BasicFileAttributes>>()
        val sheets = ArrayList<File>()
        val unread = ArrayList<String>()
    }

    // a link's songs are listed under the link. links come after everything else and no folder is read twice, so a song that a link leads to as
    // well keeps its place, and a link back up is left out
    private fun audioFiles(roots: List<String>): AudioFiles {
        val out = AudioFiles()
        val read = HashSet<Path>()
        val listed = HashSet<Path>()
        val links = TreeMap<Path, Path>()

        fun walk(start: Path, target: Path) {
            val chosen = start in listed
            if (!chosen && generateSequence(target) { it.parent }.any(read::contains)) return
            read.add(target)
            val from = if (Files.isSymbolicLink(start)) target else start
            Files.walkFileTree(from, object : SimpleFileVisitor<Path>() {
                fun shown(path: Path): Path = start.resolve(from.relativize(path))
                fun real(path: Path): Path = target.resolve(from.relativize(path))

                // a junction is a folder to java, which would follow one that leads back up again and again
                fun leadsUp(dir: Path): Boolean = try {
                    val to = dir.toRealPath()
                    generateSequence(dir.parent) { it.parent }.takeWhile { it.startsWith(from) }.any { it.toRealPath().startsWith(to) }
                } catch (_: IOException) { false }

                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val done = if (chosen) dir in listed else real(dir) in read
                    return if (dir != from && (done || attrs.isOther && leadsUp(dir))) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val place = shown(file)
                    val name = place.fileName.toString()
                    if (attrs.isSymbolicLink) {
                        val to = try { file.toRealPath() } catch (_: IOException) { null }
                        if (to == null) out.unread += place.toString() else if (!real(file).startsWith(to)) links[place] = to
                    } else if (attrs.isRegularFile && (file == from || real(file) !in read)) {
                        if (!name.startsWith("._") && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in EXTENSIONS) out.songs += place.toFile() to attrs
                        else if (CueSheets.isCue(name) && attrs.size() in 1..MAX_CUE_BYTES) out.sheets += place.toFile()
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    out.unread += shown(file).toString()
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) out.unread += shown(dir).toString()
                    return FileVisitResult.CONTINUE
                }
            })
        }

        val (linked, plain) = roots.map { Path.of(it) }.partition(Files::isSymbolicLink)
        fun realPath(root: Path): Path = try { root.toRealPath() } catch (_: IOException) { root }
        // windows shows a junction as a plain folder. one that was added as a music folder keeps its songs, whatever else leads to them
        plain.forEach { root -> if (generateSequence(root) { it.parent }.none(listed::contains)) { listed.add(root); walk(root, realPath(root)) } }
        linked.associateWithTo(links, ::realPath)
        while (links.isNotEmpty()) links.pollFirstEntry().let { (place, target) ->
            if (mayMissItsDrive(target.toFile())) out.unread += place.toString() else walk(place, target)
        }
        return out
    }

    private fun entries(file: File, attributes: BasicFileAttributes, previous: List<IndexedTrack>, present: Set<String>): List<IndexedTrack> =
        if (!file.extension.equals(IMAGE, ignoreCase = true)) listOfNotNull(entry(file, attributes, previous.firstOrNull(), present))
        else image(file, attributes, previous)

    private fun image(file: File, attributes: BasicFileAttributes, previous: List<IndexedTrack>): List<IndexedTrack> {
        val size = attributes.size()
        val modified = attributes.lastModifiedTime().toMillis()
        if (previous.isNotEmpty() && previous.all { it.size == size && it.modifiedMs == modified }) return previous.map { it.copy(path = file.path) }
        val disc = try { FileChannel.open(file.toPath()).use { SacdImage(SacdFileInput(it)).disc } } catch (e: Exception) {
            if (closed) throw CancellationException("Library closed")
            // most images hold something else than a disc's music
            if (e !is IllegalArgumentException) AppLog.w(TAG, "Skipping ${file.path}", e)
            return previous.takeIf { !file.isFile }.orEmpty()
        }
        return disc.songs("", file.name) { "" }.mapIndexed { i, song ->
            val track = disc.tracks[i]
            IndexedTrack(path = file.path, size = size, modifiedMs = modified,
                addedSec = previous.firstOrNull()?.addedSec ?: (attributes.creationTime().toMillis() / 1000),
                title = song.title, artist = song.artist, album = song.album, albumArtist = disc.artist.ifBlank { null }, track = track.number,
                durationMs = track.frames * 1000L / 75, codec = if (disc.frameFormat == 0) "dst" else "dsd_msbf", sampleRate = 352_800, channels = 2,
                bitDepth = 1, bitrate = 5_644_800, sacd = track.number)
        }
    }

    private fun entry(file: File, attributes: BasicFileAttributes, previous: IndexedTrack?, present: Set<String>): IndexedTrack? {
        val size = attributes.size()
        val modified = attributes.lastModifiedTime().toMillis()
        if (previous != null && previous.size == size && previous.modifiedMs == modified &&
            (previous.cover.isEmpty() || previous.cover in present)) return previous.copy(path = file.path)
        val result = try { interruptibleProbe(file) } catch (e: Throwable) {
            if (closed || e is CancellationException) throw CancellationException("Library closed")
            // one file that needs more memory than there is must not cost the others
            if (e !is Exception && e !is OutOfMemoryError) throw e
            AppLog.w(TAG, "Skipping ${file.path}", e)
            return previous?.takeIf { !file.isFile } // the drive went away meanwhile
        }
        val tags = result.tags
        val gains = tags.gainTags
        val info = result.info
        return IndexedTrack(
            path = file.path,
            size = size,
            modifiedMs = modified,
            addedSec = previous?.addedSec ?: (attributes.creationTime().toMillis() / 1000),
            title = tags.title,
            artist = tags.artist,
            album = tags.album,
            albumArtist = tags.albumArtist,
            track = tags.track ?: 0,
            disc = tags.disc ?: 0,
            year = tags.date?.let { YEAR.find(it)?.value?.toInt() } ?: 0,
            genre = tags.genre,
            durationMs = info.durationMs.coerceAtLeast(0),
            codec = info.codec,
            sampleRate = info.sampleRate,
            channels = info.channels,
            bitDepth = if (info.sampleFormat.kind == SampleKind.LOSSY) 0 else info.sampleFormat.bits,
            bitrate = info.bitrate,
            trackGainDb = gains.track,
            albumGainDb = gains.album,
            trackPeak = gains.trackPeak,
            albumPeak = gains.albumPeak,
            cover = result.cover?.let(::saveCover).orEmpty(),
        )
    }

    private fun interruptibleProbe(file: File): ProbeResult {
        val interrupt = AtomicBoolean()
        probing += interrupt
        try {
            if (closed) throw CancellationException("Library closed")
            return probe(file, interrupt)
        } finally {
            probing -= interrupt
        }
    }

    private fun saveCover(bytes: ByteArray): String? {
        val name = sha1(bytes) + when {
            bytes.size > 3 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> ".png"
            bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> ".jpg"
            else -> ".img"
        }
        val target = File(covers, name)
        if (!target.isFile) runCatching {
            covers.mkdirs()
            val temporary = File(covers, ".$name-${UUID.randomUUID()}.tmp")
            try {
                temporary.writeBytes(bytes)
                // same name is same bytes; replacing deletes first on windows
                Files.move(temporary.toPath(), target.toPath())
            } finally {
                temporary.delete()
            }
        }
        return name.takeIf { target.isFile }
    }

    private fun publish(entries: List<IndexedTrack>, sheets: List<IndexedCue>, separators: ArtistSeparators) {
        val folderArt = HashMap<String, String>()
        val ids = songIds(entries.map { it.path })
        val whole = entries.map { it to song(it, ids.getValue(it.path) + if (it.sacd > 0) "-sacd-${it.sacd}" else "", folderArt) }
        val parts = CueSheets.split(whole.filter { it.first.sacd == 0 }.map { it.second }, sheets.groupBy({ CueSheets.dirKey(File(it.path).parent.orEmpty()) }) { CueSheets.parse(it.text) }, byTitle = true)
        val split = parts.mapTo(HashSet()) { it.whole.id }
        val trackOf = whole.filter { it.second.id in split }.associate { it.second.id to it.first }
        val built = (whole.filter { it.second.id !in split } + parts.map { part ->
            val track = trackOf.getValue(part.whole.id)
            track.copy(year = part.year.takeIf { it > 0 } ?: track.year) to part.song.copy(accentArgb = accentArgbFor(part.song.id))
        }).sortedBy { it.second.title.lowercase() }
        val cueOrder = parts.associate { it.song.id to it.position }
        tracks = entries
        cues = sheets
        rawSongs = built.map { it.second }
        positions = built.associate { (track, song) -> song.id to (cueOrder[song.id] ?: (track.disc * 10_000 + track.track)) }
        dirOf = built.associate { (_, song) -> song.id to dirKey(File(song.path).parent.orEmpty()) }
        folderRoot = LocalCatalogIndex.commonDir(dirOf.values)
        matchIndex = LocalCatalogIndex.matchIndex(rawSongs)
        albums = built.groupBy { it.second.albumId }
            .map { (id, group) -> album(id, group) to group.maxOf { it.second.dateAddedSec } }
            .sortedByDescending { it.second }
            .map { it.first }
        indexArtists(separators)
    }

    private fun album(id: String, group: List<Pair<IndexedTrack, Song>>): Album {
        val tracks = group.map { it.second }
        return Album(
            id = id,
            title = tracks.first().album,
            artist = LocalCatalogIndex.albumCredit(group.map { it.first.albumArtist }, tracks.map { it.artist }),
            artworkUrl = tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty(),
            year = group.firstOrNull { it.first.year > 0 }?.first?.year ?: 0,
            songCount = tracks.size,
            durationSec = tracks.sumOf { it.durationSec },
        )
    }

    // likes, playlists and history know a song by its path in lower case. where that is the same for two, the second adds how it is written
    internal fun songIds(paths: List<String>): Map<String, String> {
        val taken = HashSet<String>()
        return paths.toSortedSet().associateWith { path -> "local-" + sha1(key(path).let { if (taken.add(it)) it else "$it\u0000$path" }.toByteArray()) }
    }

    private fun song(track: IndexedTrack, id: String, folderArt: MutableMap<String, String>): Song {
        val file = File(track.path)
        val folder = file.parent.orEmpty()
        val album = track.album.clean() ?: file.parentFile?.name.clean() ?: UNKNOWN_ALBUM
        val owner = track.albumArtist.clean()?.lowercase(Locale.ROOT) ?: key(albumFolder(file))
        val dsd = track.codec.startsWith("dsd_") || track.codec == "dst"
        val sampleRate = if (dsd) track.sampleRate * 8 else track.sampleRate
        val own = GainTags(track.trackGainDb, track.albumGainDb, track.trackPeak, track.albumPeak)
        val stored = gainProvider(track.path)
        // songs indexed by an earlier version know no peaks
        val gains = if (own.trackPeak == null && own.albumPeak == null) stored ?: own else own.or(stored)
        return Song(
            id = id,
            title = track.title.clean() ?: file.nameWithoutExtension,
            artist = track.artist.clean() ?: track.albumArtist.clean() ?: UNKNOWN_ARTIST,
            album = album,
            artworkUrl = if (track.cover.isNotEmpty()) fileUri(File(covers, track.cover).path) else folderArt.getOrPut(folder) { folderImage(folder) },
            durationSec = ((track.durationMs + 500) / 1000).toInt(),
            accentArgb = accentArgbFor(id),
            streamUrl = fileUri(track.path).let { if (track.sacd > 0) SacdLink(it, track.sacd).url else it },
            albumId = "local-album-" + sha1("${album.lowercase(Locale.ROOT)}\u0000$owner".toByteArray()),
            suffix = file.extension.lowercase(Locale.ROOT),
            bitrateKbps = when {
                dsd -> sampleRate * track.channels / 1000
                track.bitrate > 0 -> (track.bitrate / 1000).toInt()
                track.durationMs > 0 -> (track.size * 8 / track.durationMs).toInt()
                else -> 0
            },
            sampleRateHz = sampleRate,
            bitDepth = if (dsd) 1 else track.bitDepth,
            path = track.path,
            genre = track.genre.clean().orEmpty(),
            dateAddedSec = track.addedSec,
            year = track.year,
        ).withGain(gains)
    }

    private fun folderImage(folder: String): String =
        FOLDER_IMAGES.map { File(folder, it) }.firstOrNull { it.isFile }?.let { fileUri(it.path) }.orEmpty()

    private fun albumFolder(file: File): String {
        val parent = file.absoluteFile.parentFile ?: return ""
        return (if (DISC_FOLDER.matches(parent.name)) parent.parentFile ?: parent else parent).path
    }

    private fun indexArtists(separators: ArtistSeparators) {
        val index = LocalArtistIndex(rawSongs, separators)
        artistIndex = index
        songs = index.songs
        artists = index.artists
        byId = index.songs.associateBy { it.id }
        byAlbum = index.songs.groupBy { it.albumId }
            .mapValues { (_, list) -> list.sortedWith(compareBy<Song>({ positions[it.id] ?: 0 }, { it.title.lowercase() })) }
        appliedSeparators = separators
    }

    private companion object {
        const val TAG = "FolderLibrary"
        const val CLOSE_TIMEOUT_NS = 3_000_000_000L
        const val MAX_CUE_BYTES = 1L shl 20
        // virtual root so folders on different drives still share a parent
        const val ROOT = "Computer"
        const val UNKNOWN_ARTIST = "Unknown Artist"
        const val UNKNOWN_ALBUM = "Unknown Album"
        const val IMAGE = "iso"
        val EXTENSIONS = setOf(
            "flac", "mp3", "m4a", "aac", "alac", "ogg", "oga", "opus", "wav", "wave", "aif", "aiff", "aifc",
            "wv", "ape", "dsf", "dff", "wma", "mpc", "tta", "mka", IMAGE,
        )
        val FOLDER_IMAGES = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "front.png", "album.jpg", "album.png")
        val YEAR = Regex("\\d{4}")
        val DISC_FOLDER = Regex("(?i)(cd|dis[ck])\\s*\\d+")

        fun key(path: String): String = File(path).absoluteFile.normalize().path.replace('\\', '/').lowercase(Locale.ROOT)

        fun dirKey(dir: String): String = "$ROOT/" + dir.replace('\\', '/').trim('/')

        // itself and every folder it is in
        fun upwards(path: String): Sequence<String> = generateSequence(File(path)) { it.parentFile }.map { pathKey(it.path) }

        fun sha1(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes))

        fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
    }
}
