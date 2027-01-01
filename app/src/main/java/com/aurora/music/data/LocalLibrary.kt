package com.aurora.music.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Song
import com.aurora.music.playback.dsd.DsdMetadataReader
import com.aurora.music.playback.lossless.LosslessFormats
import com.aurora.music.playback.lossless.UnsupportedLosslessException
import com.aurora.music.util.AppLog
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import com.aurora.music.playback.loudness.withGain
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

private fun Song.leveled(tags: com.aurora.music.playback.loudness.GainTags?): Song = if (tags == null) this else withGain(tags)

class LocalLibrary(
    private val context: Context,
    // scanned replaygain overlaid by path since mediastore tags rarely carry it
    private val gainProvider: (String) -> com.aurora.music.playback.loudness.GainTags? = { null },
    private val separatorsProvider: suspend () -> ArtistSeparators = { ArtistSeparators() },
    private val trackCoversProvider: suspend () -> Boolean = { false },
    // chosen folders (empty = whole device) and excluded folders
    private val foldersProvider: suspend () -> Pair<Set<String>, Set<String>> = { emptySet<String>() to emptySet() },
    // new files that take longer are read here while the rest of the library is up already
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onFilesRead: () -> Unit = {},
) : LocalCatalog {

    @Volatile private var loaded = false
        set(value) { field = value; ready.value = value }
    /** turns true once the songs are there for the first time. */
    val ready = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val isLoaded get() = loaded
    // the media store could not be read, so what is shown is older than it should be
    @Volatile private var missed = false
    // one scan at a time; mutex guards only the moment the lists change, so pages never wait for a long scan
    private val scanning = Mutex()
    private val mutex = Mutex()
    @Volatile private var reading: Job? = null
    private val grantedMusic = GrantedMusicScanner(context)
    @Volatile private var indexedSignature: List<Long>? = null
    // tags that only aurora reads outlive the process so a cold start does not reopen every such file
    private val dsdFile by lazy { AtomicFile(File(context.noBackupFilesDir, "dsd_tags.bin")) }
    private val dsdCache by lazy {
        ConcurrentHashMap<String, Pair<String, DsdTags>>(runCatching { dsdFile.openRead().use { readDsdTags(it) } }.getOrDefault(emptyMap()))
    }
    @Volatile private var dsdChanged = false

    @Volatile override var songs: List<Song> = emptyList(); private set
    @Volatile override var albums: List<Album> = emptyList(); private set
    @Volatile override var artists: List<Artist> = emptyList(); private set
    private var byId: Map<String, Song> = emptyMap()
    @Volatile private var rawSongs: List<Song> = emptyList()
    private var scannedTreeFiles = 0
    @Volatile private var artistIndex = LocalArtistIndex(emptyList(), ArtistSeparators())
    @Volatile private var appliedSeparators: ArtistSeparators? = null
    @Volatile private var appliedTrackCovers = false

    @Volatile private var matchIndex: Map<String, List<Song>> = emptyMap()

    @Volatile private var dirOf: Map<String, String> = emptyMap()
    @Volatile private var positions: Map<String, Int> = emptyMap()
    // untagged files fall back to filename order, ties keep scan order
    private val trackOrder = compareBy<Song>({ positions[it.id] ?: 0 }, { it.path.substringAfterLast('/').lowercase() })

    @Volatile override var folderRoot: String = ""; private set

    override suspend fun ensureLoaded() {
        val separators = separatorsProvider()
        if (loaded && separators == appliedSeparators && trackCoversProvider() == appliedTrackCovers) return
        if (!loaded) scanning.withLock { if (!loaded) look() }
        mutex.withLock {
            val current = separatorsProvider()
            val covers = trackCoversProvider()
            if (loaded && (current != appliedSeparators || covers != appliedTrackCovers)) withContext(Dispatchers.IO) { indexArtists(current, covers) }
        }
    }

    val inUse: Boolean get() = loaded || missed

    // the tags of a whole card can take minutes to read, so after a few seconds the rest follows in the background
    private suspend fun look() {
        if (scan(rescanFolders = false, readFor = FIRST_LOOK_MS, listFor = FIRST_LOOK_MS) > 0) readRest()
    }

    private fun readRest() {
        reading?.cancel()
        reading = scope.launch {
            try { if (scanAll(rescanFolders = false)) onFilesRead() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { AppLog.w(TAG, "Could not read the chosen folders", e) }
        }
    }

    // in steps, so the songs of a slow card show up, and stay when the app is closed, while the rest is still being read
    private suspend fun scanAll(rescanFolders: Boolean): Boolean {
        val before = rawSongs
        var readFor = STEP_MS
        var steps = 0
        var left = scanning.withLock { scan(rescanFolders, readFor) }
        while (left > 0) {
            // the pages ask every server again each time, so only after the 1st, 2nd, 4th, 8th step and so on
            if ((++steps).countOneBits() == 1) onFilesRead()
            val still = scanning.withLock { scan(rescanFolders = false, readFor) }
            // damaged dsd files are tried again in every step, enough of them would use up the time
            if (still >= left) readFor = Long.MAX_VALUE
            left = still
        }
        return rawSongs != before
    }

    // for work that needs every song: whatever another scan has not got to yet is read right here
    suspend fun ensureComplete() {
        ensureLoaded()
        if (scanAll(rescanFolders = false)) onFilesRead()
    }

    suspend fun scanReport(): String = withContext(Dispatchers.IO) {
        ensureLoaded()
        mutex.withLock {
            val selected = foldersProvider().first
            val readable = context.contentResolver.persistedUriPermissions.count {
                it.isReadPermission && it.uri.toString() in selected
            }
            listOf(
                "Aurora SD card scan",
                "Android API: ${Build.VERSION.SDK_INT}",
                "Device-wide audio permission: ${canReadAudio()}",
                "Selected folders: ${selected.size}",
                "Selected folders with persisted read access: $readable",
                "Songs in the local index: ${rawSongs.size}",
                "Audio files supplied by SAF: $scannedTreeFiles",
            ).joinToString("\n")
        }
    }

    suspend fun refresh(): Boolean = try {
        ensureLoaded()
        // this scan reads everything itself and goes on where the other one stopped
        reading?.cancelAndJoin()
        scanAll(rescanFolders = true)
    } catch (e: CancellationException) {
        readRest()
        throw e
    }

    suspend fun rescan(full: Boolean = false, folder: String? = null): LocalRescanResult {
        ensureLoaded()
        val before = songKeys()
        val chosen = foldersProvider().first
        // A tree is scanned via its grant below, even when the system index has no rows.
        val legacyPaths = chosen.filter { MusicFolderTree.uri(it) == null }
        val targets = when {
            folder != null -> listOf(folder).filter { MusicFolderTree.uri(it) == null }
            full -> if (chosen.isEmpty()) volumeRoots() else LocalRescan.roots(legacyPaths)
            chosen.isNotEmpty() -> LocalRescan.roots(legacyPaths)
            else -> LocalRescan.roots(standardFolders() + dirOf.values)
        }
        requestMediaScan(targets, if (full) FULL_SCAN_TIMEOUT_MS else SCAN_TIMEOUT_MS)
        refresh()
        return LocalRescan.result(before, songKeys())
    }

    // a newly chosen folder, often on an sd card, may not be in the system's media index yet
    suspend fun index(folders: Collection<String>) = requestMediaScan(LocalRescan.roots(folders), SCAN_TIMEOUT_MS)

    // change notifications only rebuild when the indexed rows really changed the media scanner stays manual
    suspend fun syncWithMediaStore(): Boolean {
        val current = withContext(Dispatchers.IO) { mediaSignature() }
        if (current != null && current == indexedSignature) return false
        reading?.cancelAndJoin()
        return scanning.withLock {
            val before = rawSongs
            look()
            rawSongs != before
        }
    }

    private fun mediaSignature(): List<Long>? = runCatching {
        rowSignature(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null)?.let { music ->
            rowSignature(MediaStore.Files.getContentUri("external"), DSD_SELECTION, DSD_ARGS)?.let { music + it }
        }
    }.getOrNull()

    private fun rowSignature(uri: Uri, selection: String, args: Array<String>?): List<Long>? {
        val generations = Build.VERSION.SDK_INT >= 30
        val columns = if (generations) arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.GENERATION_MODIFIED)
            else arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED)
        var rows = 0L
        var hash = 17L
        val cursor = context.contentResolver.query(uri, columns, selection, args, "${MediaStore.MediaColumns._ID} ASC") ?: return null
        cursor.use { c ->
            while (c.moveToNext()) {
                rows++
                hash = hash * 31 + c.getLong(0)
                hash = hash * 31 + c.getLong(1)
                if (generations) hash = hash * 31 + c.getLong(2)
            }
        }
        return listOf(rows, hash)
    }

    private fun songKeys(): Set<String> = songs.mapTo(HashSet()) { it.path.ifBlank { it.id } }

    private fun volumeRoots(): List<String> = context.getExternalFilesDirs(null).filterNotNull()
        .map { it.absolutePath.substringBefore("/Android/data/") }.distinct()

    // songs aurora saved itself stay unless that folder is excluded
    @Suppress("DEPRECATION")
    private fun auroraFolder(): String =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), YouTubeDownloader.FOLDER).absolutePath

    @Suppress("DEPRECATION")
    private fun standardFolders(): List<String> = listOf(Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_DOWNLOADS)
        .map { Environment.getExternalStoragePublicDirectory(it).absolutePath }

    // before android 10 the system scanner does not descend into folders
    private fun audioFilesUnder(folder: String): List<String> = File(folder).walkTopDown().maxDepth(12)
        .filter { it.isFile && it.extension.lowercase() in LocalRescan.AUDIO_EXTENSIONS }
        .take(MAX_LEGACY_SCAN_FILES).map { it.absolutePath }.toList()

    private suspend fun requestMediaScan(paths: List<String>, timeoutMs: Long) {
        if (!canReadAudio()) return
        val targets = if (Build.VERSION.SDK_INT >= 29) paths
            else withContext(Dispatchers.IO) { paths.flatMap { runCatching { audioFilesUnder(it) }.getOrDefault(emptyList()) } }
        if (targets.isEmpty()) return
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                val remaining = AtomicInteger(targets.size)
                MediaScannerConnection.scanFile(context, targets.toTypedArray(), null) { _, _ ->
                    if (remaining.decrementAndGet() == 0 && continuation.isActive) continuation.resume(Unit)
                }
            }
        }
    }

    private fun canReadAudio(): Boolean = context.checkSelfPermission(
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE,
    ) == PackageManager.PERMISSION_GRANTED

    suspend fun canReadLibrary() = canReadAudio() || MusicFolderTree.hasAccess(context, foldersProvider().first)

    override fun song(id: String): Song? = byId[id]

    override fun findMatch(artist: String, title: String, durationSec: Int): Song? =
        LocalCatalogIndex.findMatch(matchIndex, artist, title, durationSec)

    override fun browse(path: String): Pair<List<String>, List<Song>> = LocalCatalogIndex.browse(path, folderRoot, songs, dirOf, positions)

    fun songsIn(album: Album): List<Song> = songsByAlbumId(album.id)
    override fun songsByAlbumId(albumId: String): List<Song> = songs.filter { it.albumId == albumId }.sortedWith(trackOrder)
    override fun artist(id: String): Artist? = artistIndex.artist(id)
    override fun songsByArtistId(artistId: String): List<Song> = artistIndex.songsBy(artistId)
    override fun albumsByArtistId(artistId: String): List<Album> =
        songsByArtistId(artistId).map { it.albumId }.distinct()
            .mapNotNull { aid -> albums.firstOrNull { it.id == aid } }

    private fun albumArtUri(albumId: Long): String =
        if (albumId <= 0) "" else ContentUris.withAppendedId(ALBUM_ART_BASE, albumId).toString()

    private fun leadingNumber(tag: String?): Int? = tag?.trim()?.takeWhile(Char::isDigit)?.toIntOrNull()?.takeIf { it > 0 }

    private fun suffixFrom(displayName: String?, mime: String?): String {
        displayName?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() && it.length in 2..4 }?.let { return it.lowercase() }
        val m = mime?.lowercase() ?: return ""
        return when {
            m.contains("flac") -> "flac"
            m.contains("wavpack") -> "wv"
            m.contains("monkey") || m.contains("x-ape") -> "ape"
            m.contains("tta") -> "tta"
            m.contains("wma") || m.contains("ms-asf") -> "wma"
            m.contains("musepack") -> "mpc"
            m.contains("mpeg") || m.contains("mp3") -> "mp3"
            m.contains("aac") || m.contains("mp4") || m.contains("m4a") -> "m4a"
            m.contains("opus") -> "opus"
            m.contains("ogg") || m.contains("vorbis") -> "ogg"
            m.contains("wav") -> "wav"
            m.contains("aiff") || m.contains("aif") -> "aiff"
            m.contains("dsf") -> "dsf"
            m.contains("dff") || m.contains("dsdiff") -> "dff"
            else -> ""
        }
    }

    private fun knownDsdTags(song: Song, stamp: String?): DsdTags? = dsdCache[song.streamUrl]?.takeIf { stamp != null && it.first == stamp }?.second

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun readDsdMetadata(song: Song, stamp: String?): DsdTags? {
        val read = if (song.suffix != "dsf" && song.suffix != "dff") {
            try { LosslessFile.open(context, song.streamUrl)?.use { it.tags() } }
            catch (_: UnsupportedLosslessException) { DsdTags.UNPLAYABLE }
            catch (_: Exception) { null }
        } else DsdMetadataReader.read(context, Uri.parse(song.streamUrl))?.let { file ->
            val tags = file.metadata
            DsdTags(tags.title?.toString(), tags.artist?.toString(), tags.albumTitle?.toString(), tags.albumArtist?.toString(),
                tags.genre?.toString(), tags.trackNumber, tags.discNumber, tags.releaseYear ?: tags.recordingYear,
                file.durationUs, file.source.bitRate, file.source.channels)
        }
        if (stamp != null && read != null) { dsdCache[song.streamUrl] = stamp to read; dsdChanged = true }
        return read
    }

    private fun saveDsdTags() {
        val output = runCatching { dsdFile.startWrite() }.getOrNull() ?: return
        try {
            writeDsdTags(dsdCache, output)
            dsdFile.finishWrite(output)
            dsdChanged = false
        } catch (_: Exception) { dsdFile.failWrite(output) }
    }

    // returns how many new files are left for the next scan
    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun scan(rescanFolders: Boolean, readFor: Long, listFor: Long = Long.MAX_VALUE): Int = withContext(Dispatchers.IO) {
        val started = SystemClock.elapsedRealtime()
        val signature = mediaSignature()
        val (folders, excluded) = foldersProvider()
        val kept = listOf(auroraFolder())
        val chosenPaths = folders.map(MusicFolderTree::path)
        val excludedPaths = excluded.map(MusicFolderTree::path)
        val keep = { path: String -> LocalRescan.inScope(path, chosenPaths, excludedPaths, kept) }
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = arrayListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.SIZE,
            @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA,
        )
        if (Build.VERSION.SDK_INT >= 30) {
            cols.add(MediaStore.Audio.Media.BITRATE) // columns absent pre-30
            cols.add(MediaStore.Audio.Media.GENRE)
            cols.add(MediaStore.Audio.Media.CD_TRACK_NUMBER)
            cols.add(MediaStore.Audio.Media.DISC_NUMBER)
            cols.add(MediaStore.Audio.Media.ALBUM_ARTIST)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            cols.add(MediaStore.MediaColumns.RELATIVE_PATH)
            cols.add(MediaStore.MediaColumns.VOLUME_NAME)
        }
        val projection = cols.toTypedArray()
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sort = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        val out = ArrayList<Song>()
        val albumDateAdded = HashMap<String, Long>()
        val albumYear = HashMap<String, Int>()
        val albumArtists = HashMap<String, String>()
        val dirs = HashMap<String, String>()
        val order = HashMap<String, Int>()
        val stamps = HashMap<String, String>()
        val music = runCatching {
            context.contentResolver.query(collection, projection, selection, null, sort)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val artistIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST_ID)
                val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val modifiedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val bitrateCol = c.getColumnIndex(MediaStore.Audio.Media.BITRATE)
                val genreCol = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.GENRE) else -1
                val trackCol = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
                val cdTrackCol = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.CD_TRACK_NUMBER) else -1
                val discCol = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.DISC_NUMBER) else -1
                val albumArtistCol = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST) else -1
                @Suppress("DEPRECATION") val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                val relativeCol = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) else -1
                val volumeCol = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME) else -1
                while (c.moveToNext()) {
                    val display = if (nameCol >= 0) c.getString(nameCol) else null
                    val rawPath = if (dataCol >= 0) c.getString(dataCol).orEmpty() else ""
                    val data = if (rawPath.isNotBlank() && keep(rawPath)) rawPath else {
                        val volume = if (volumeCol >= 0) c.getString(volumeCol) else null
                        val relative = if (relativeCol >= 0) c.getString(relativeCol) else null
                        mediaPath(volume, relative, display) ?: rawPath
                    }
                    if (!keep(data)) continue
                    val id = c.getLong(idCol)
                    val albumId = c.getLong(albumIdCol)
                    val artistId = c.getLong(artistIdCol)
                    val title = c.getString(titleCol) ?: continue
                    val artistName = c.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Unknown Artist"
                    val albumName = c.getString(albumCol)?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                    val durSec = (c.getLong(durCol) / 1000L).toInt()
                    val year = runCatching { c.getInt(yearCol) }.getOrDefault(0)
                    val added = runCatching { c.getLong(addedCol) }.getOrDefault(0L)
                    val mime = if (mimeCol >= 0) c.getString(mimeCol) else null
                    val suffix = suffixFrom(display, mime)
                    if (suffix in LocalRescan.UNPLAYABLE) continue
                    if (suffix in LocalRescan.OWN_TAGS && modifiedCol >= 0 && sizeCol >= 0)
                        stamps[id.toString()] = "${c.getLong(modifiedCol)}:${c.getLong(sizeCol)}"
                    val bitrateKbps = if (bitrateCol >= 0) (runCatching { c.getInt(bitrateCol) }.getOrDefault(0) / 1000) else 0
                    val art = albumArtUri(albumId)
                    val uri = ContentUris.withAppendedId(collection, id).toString()
                    if (data.contains('/')) dirs[id.toString()] = data.substringBeforeLast('/')
                    // TRACK packs disc * 1000 + track; the raw tags are preferred when android exposes them
                    val packed = if (trackCol >= 0) runCatching { c.getInt(trackCol) }.getOrDefault(0) else 0
                    val track = leadingNumber(if (cdTrackCol >= 0) c.getString(cdTrackCol) else null) ?: (packed % 1000)
                    val disc = leadingNumber(if (discCol >= 0) c.getString(discCol) else null) ?: (packed / 1000)
                    if (track > 0 || disc > 0) order[id.toString()] = disc * 10_000 + track
                    val rg = if (data.isNotBlank()) gainProvider(data) else null
                    val sidAlbum = albumId.toString()
                    if (added > (albumDateAdded[sidAlbum] ?: 0L)) albumDateAdded[sidAlbum] = added
                    if (year > 0 && albumYear[sidAlbum] == null) albumYear[sidAlbum] = year
                    if (albumArtistCol >= 0) c.getString(albumArtistCol)?.let { albumArtists[id.toString()] = it }
                    out += Song(
                        id = id.toString(),
                        title = title,
                        artist = artistName,
                        album = albumName,
                        artworkUrl = art,
                        durationSec = durSec,
                        accentArgb = accentArgbFor(id.toString()),
                        streamUrl = uri,
                        albumId = sidAlbum,
                        artistId = artistId.toString(),
                        suffix = suffix,
                        bitrateKbps = bitrateKbps,
                        path = data,
                        genre = if (genreCol >= 0) c.getString(genreCol).orEmpty() else "",
                        dateAddedSec = added,
                        trackNumber = track, discNumber = disc, year = maxOf(year, 0),
                    ).leveled(rg)
                }
            }
        }.getOrNull()
        // the provider restarts or a card is being mounted; taking that for an empty phone would stick
        missed = music == null && canReadAudio()
        if (missed) AppLog.w(TAG, "The media store could not be read")
        if (missed && loaded) {
            indexedSignature = null
            return@withContext 0
        }
        val dsdFiles = visibleDsdFiles(out.mapTo(hashSetOf()) { it.id }, dirs, stamps, keep)
        out += dsdFiles.orEmpty()
        val granted = grantedMusic.songs(folders, excluded, out, rescanFolders, stamps, listFor, readFor)
        var unread = granted.unread
        albumArtists += granted.albumArtists
        val fromTrees = granted.songs.map { song -> song.leveled(gainProvider(song.path)) }
        for (song in fromTrees) {
            dirs[song.id] = song.path.substringBeforeLast('/')
            if (song.trackNumber > 0 || song.discNumber > 0) order[song.id] = song.discNumber * 10_000 + song.trackNumber
            albumDateAdded[song.albumId] = maxOf(song.dateAddedSec, albumDateAdded[song.albumId] ?: 0)
        }
        if (fromTrees.isNotEmpty()) {
            out += fromTrees
            out.sortBy { it.title.lowercase() }
        }
        val queried = SystemClock.elapsedRealtime()
        // only a complete list tells which files are gone
        if (!missed && dsdFiles != null && unread == 0 &&
            dsdCache.keys.retainAll(out.filter { it.suffix in LocalRescan.OWN_TAGS }.mapTo(HashSet()) { it.streamUrl })) dsdChanged = true
        val unplayable = HashSet<String>()
        for (index in out.indices) {
            currentCoroutineContext().ensureActive()
            val song = out[index]
            if (song.suffix !in LocalRescan.OWN_TAGS) continue
            val known = knownDsdTags(song, stamps[song.id])
            if (known == null && SystemClock.elapsedRealtime() - queried > readFor) { unread++; continue }
            val tags = known ?: readDsdMetadata(song, stamps[song.id]) ?: continue
            if (tags == DsdTags.UNPLAYABLE) { unplayable += song.id; continue }
            tags.albumArtist?.let { albumArtists[song.id] = it }
            val artist = tags.artist?.takeIf(String::isNotBlank) ?: song.artist
            val album = tags.album?.takeIf(String::isNotBlank) ?: song.album
            val albumId = if (!tags.album.isNullOrBlank()) {
                "local-dsd-album-" + UUID.nameUUIDFromBytes("${tags.albumArtist ?: artist}\u0000$album".toByteArray(Charsets.UTF_8))
            } else song.albumId
            out[index] = song.copy(
                title = tags.title?.takeIf(String::isNotBlank) ?: song.title,
                artist = artist,
                album = album,
                albumId = albumId,
                durationSec = (tags.durationUs / 1_000_000).toInt(),
                sampleRateHz = tags.bitRate,
                bitDepth = tags.bitDepth,
                bitrateKbps = tags.bitrateKbps,
                genre = tags.genre?.takeIf(String::isNotBlank) ?: song.genre,
                year = tags.year ?: song.year,
            )
            tags.track?.let { order[song.id] = (tags.disc ?: 0) * 10_000 + it }
            albumDateAdded[albumId] = maxOf(albumDateAdded[albumId] ?: 0, song.dateAddedSec)
            tags.year?.takeIf { it > 0 }?.let { albumYear[albumId] = it }
        }
        if (unplayable.isNotEmpty()) out.removeAll { it.id in unplayable }
        if (dsdChanged) saveDsdTags()
        val tagged = SystemClock.elapsedRealtime()
        val albumFiles = out.filter { it.durationSec >= CUE_MIN_SEC }.mapNotNull { dirs[it.id] }
        val parts = if (albumFiles.isEmpty()) emptyList() else CueSheets.split(out, CueLibrary(context).sheets(albumFiles))
        if (parts.isNotEmpty()) {
            val wholes = parts.mapTo(HashSet()) { it.whole.id }
            out.removeAll { it.id in wholes }
            for (part in parts) {
                val song = part.song.copy(accentArgb = accentArgbFor(part.song.id))
                out += song
                order[song.id] = part.position
                dirs[part.whole.id]?.let { dirs[song.id] = it }
                albumDateAdded[song.albumId] = maxOf(albumDateAdded[song.albumId] ?: 0L, song.dateAddedSec)
                (part.year.takeIf { it > 0 } ?: albumYear[part.whole.albumId])?.let { albumYear[song.albumId] = it }
                albumArtists[part.whole.id]?.let { albumArtists[song.id] = it }
            }
            wholes.forEach(dirs::remove)
        }
        val split = SystemClock.elapsedRealtime()
        out += SacdLibrary(context).songs()
        val imported = SystemClock.elapsedRealtime()
        mutex.withLock {
            // without a signature the next check scans again
            indexedSignature = signature.takeIf { !missed && dsdFiles != null }
            positions = order
            rawSongs = out
            scannedTreeFiles = fromTrees.size
            indexArtists(separatorsProvider(), trackCoversProvider())
            matchIndex = LocalCatalogIndex.matchIndex(out)
            dirOf = dirs
            folderRoot = LocalCatalogIndex.commonDir(dirs.values)
            albums = out.groupBy { it.albumId }
                .map { (aid, tracks) ->
                    val f = tracks.first()
                    Album(
                        id = aid,
                        title = f.album,
                        artist = LocalCatalogIndex.albumCredit(tracks.map { albumArtists[it.id] }, tracks.map { it.artist }),
                        artworkUrl = tracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl ?: "",
                        year = albumYear[aid] ?: 0,
                        songCount = tracks.size,
                        durationSec = tracks.sumOf { it.durationSec },
                    )
                }
                .sortedByDescending { albumDateAdded[it.id] ?: 0L }
            loaded = !missed && canReadLibrary()
        }
        AppLog.d(TAG, "scanned ${out.size} songs (${fromTrees.size} from folder grants) in ${SystemClock.elapsedRealtime() - started} ms: query ${queried - started}, " +
            "own tags ${tagged - queried}, cue ${split - tagged}, sacd ${imported - split}")
        unread
    }

    // null when the media store could not be read
    private fun visibleDsdFiles(indexed: Set<String>, dirs: MutableMap<String, String>, stamps: MutableMap<String, String>,
                                keep: (String) -> Boolean): List<Song>? {
        val collection = MediaStore.Files.getContentUri("external")
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE, MediaStore.Files.FileColumns.MEDIA_TYPE,
            @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA)
        val files = ArrayList<Song>()
        return runCatching {
            context.contentResolver.query(collection, columns, DSD_SELECTION, DSD_ARGS, null)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val addedColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val modifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val typeColumn = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                @Suppress("DEPRECATION") val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idColumn)
                    if (mediaId.toString() in indexed) continue
                    val name = cursor.getString(nameColumn).orEmpty()
                    val suffix = suffixFrom(name, cursor.getString(mimeColumn))
                    if (suffix !in LocalRescan.OWN_TAGS) continue
                    // android knows this one as sound and not as music, so it is a ringtone or a recording
                    if (suffix in LosslessFormats.EXTENSIONS && cursor.getInt(typeColumn) == MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) continue
                    val path = cursor.getString(pathColumn).orEmpty()
                    if (!keep(path)) continue
                    val id = "local-dsd-$mediaId"
                    stamps[id] = "${cursor.getLong(modifiedColumn)}:${cursor.getLong(sizeColumn)}"
                    val folder = path.substringBeforeLast('/', "")
                    if (folder.isNotBlank()) dirs[id] = folder
                    val gain = path.takeIf(String::isNotBlank)?.let(gainProvider)
                    files += Song(
                        id = id, title = name.substringBeforeLast('.'), artist = "Unknown Artist", album = "Unknown Album",
                        artworkUrl = "", durationSec = 0, accentArgb = accentArgbFor(id),
                        streamUrl = ContentUris.withAppendedId(collection, mediaId).toString(),
                        albumId = "local-dsd-folder-" + UUID.nameUUIDFromBytes(folder.ifBlank { id }.toByteArray(Charsets.UTF_8)),
                        suffix = suffix, path = path,
                        dateAddedSec = cursor.getLong(addedColumn),
                    ).leveled(gain)
                }
                files
            }
        }.getOrNull()
    }

    // albums keep mediastore's one cover per album; with track covers on, songs show their own file's embedded art
    private fun indexArtists(separators: ArtistSeparators, trackCovers: Boolean) {
        val index = LocalArtistIndex(if (trackCovers) rawSongs.map(::ownCover) else rawSongs, separators)
        artistIndex = index
        songs = index.songs
        artists = index.artists
        byId = index.songs.associateBy { it.id }
        appliedSeparators = separators
        appliedTrackCovers = trackCovers
    }

    private fun ownCover(song: Song): Song =
        if (AUDIO_ROW.matches(song.streamUrl)) song.copy(artworkUrl = "${song.streamUrl}/albumart") else song

    private companion object {
        const val TAG = "LocalLibrary"
        val ALBUM_ART_BASE: Uri = Uri.parse("content://media/external/audio/albumart")
        // cue parts (#t=) and dsd file rows have no per-row art
        val AUDIO_ROW = Regex("""content://media/external/audio/media/\d+""")
        const val SCAN_TIMEOUT_MS = 60_000L
        const val FULL_SCAN_TIMEOUT_MS = 300_000L
        const val MAX_LEGACY_SCAN_FILES = 20_000
        const val FIRST_LOOK_MS = 3_000L
        const val STEP_MS = 40_000L
        // a whole album in one file; shorter files are not worth a folder lookup
        const val CUE_MIN_SEC = 600
        val DSD_ARGS = LocalRescan.OWN_TAGS.map { "%.$it" }.toTypedArray()
        val DSD_SELECTION = DSD_ARGS.joinToString(" OR ") { "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?" }
    }
}

// of dsd files, and of the lossless ones that android does not know either
internal data class DsdTags(
    val title: String?, val artist: String?, val album: String?, val albumArtist: String?, val genre: String?,
    val track: Int?, val disc: Int?, val year: Int?, val durationUs: Long, val bitRate: Int, val channels: Int,
    val bitDepth: Int = 1, val bitrateKbps: Int = (bitRate.toLong() * channels / 1000).toInt(),
) {
    companion object {
        // the right name, but a kind of the format that does not play
        val UNPLAYABLE = DsdTags(null, null, null, null, null, null, null, null, 0, 0, 0)
    }
}

private const val DSD_TAGS_VERSION = 2

internal fun writeDsdTags(entries: Map<String, Pair<String, DsdTags>>, output: OutputStream) {
    val out = DataOutputStream(BufferedOutputStream(output))
    fun text(value: String?) { val bytes = value?.toByteArray(); out.writeInt(bytes?.size ?: -1); if (bytes != null) out.write(bytes) }
    fun number(value: Int?) { out.writeBoolean(value != null); if (value != null) out.writeInt(value) }
    val rows = entries.toList()
    out.writeInt(DSD_TAGS_VERSION)
    out.writeInt(rows.size)
    for ((url, entry) in rows) {
        val (stamp, tags) = entry
        text(url); text(stamp)
        text(tags.title); text(tags.artist); text(tags.album); text(tags.albumArtist); text(tags.genre)
        number(tags.track); number(tags.disc); number(tags.year)
        out.writeLong(tags.durationUs); out.writeInt(tags.bitRate); out.writeInt(tags.channels)
        out.writeInt(tags.bitDepth); out.writeInt(tags.bitrateKbps)
    }
    out.flush()
}

internal fun readDsdTags(input: InputStream): Map<String, Pair<String, DsdTags>> {
    val data = DataInputStream(BufferedInputStream(input))
    if (data.readInt() != DSD_TAGS_VERSION) return emptyMap()
    fun text(): String? = data.readInt().takeIf { it >= 0 }?.let { size -> String(ByteArray(size).also { data.readFully(it) }) }
    fun number(): Int? = if (data.readBoolean()) data.readInt() else null
    return HashMap<String, Pair<String, DsdTags>>().apply {
        repeat(data.readInt()) {
            val url = text().orEmpty()
            val stamp = text().orEmpty()
            put(url, stamp to DsdTags(text(), text(), text(), text(), text(), number(), number(), number(), data.readLong(), data.readInt(), data.readInt(),
                data.readInt(), data.readInt()))
        }
    }
}
