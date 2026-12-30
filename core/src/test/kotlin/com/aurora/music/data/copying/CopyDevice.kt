package com.aurora.music.data.copying

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aurora.music.data.CoverImage
import com.aurora.music.data.DetailedListeningRepository
import com.aurora.music.data.GuestLikes
import com.aurora.music.data.JsonLinesDetailedListeningStore
import com.aurora.music.data.LocalBackend
import com.aurora.music.data.LocalCatalog
import com.aurora.music.data.LocalStore
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MergedBackend
import com.aurora.music.data.NoDeviceFiles
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.PlaylistCovers
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.TrackChoices
import com.aurora.music.data.persistBackupFileAtomically
import com.aurora.music.data.writeFileAtomically
import com.aurora.music.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files

/** One aurora with a throwaway profile of its own. */
internal class CopyDevice(name: String, files: List<Song> = emptyList()) : AutoCloseable {
    val folder: File = Files.createTempDirectory("aurora-copy-$name-").toFile()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // names of the stores whose next write finds a full disk
    val broken = HashSet<String>()
    var detailsOn = true
    var library: List<Song> = files

    private val catalog = object : LocalCatalog by NoDeviceFiles {
        override val songs: List<Song> get() = library
        override fun song(id: String) = library.firstOrNull { it.id == id }
    }
    private fun check(file: File) { if (file.name in broken) throw IOException("No space left on device") }
    private val persist: (File, ByteArray) -> Unit = { file, bytes -> check(file); persistBackupFileAtomically(file, bytes) }

    val local = LocalStore(folder, persist)
    val history = PlayHistoryStore(folder) { file: File, content: (OutputStream) -> Unit -> check(file); writeFileAtomically(file, content) }
    val details = JsonLinesDetailedListeningStore(File(folder, "details.jsonl"), "test")
    // the last thing the statistics are asked for, after everything else went in
    private val touchyDetails = object : DetailedListeningRepository by details {
        override suspend fun importHistory(events: List<PlayEvent>): Int = details.importHistory(events).also { if ("details.jsonl" in broken) throw IOException("No space left on device") }
    }
    val guests = GuestLikes(folder, persist)
    val choices = TrackChoices(folder, persist)
    val settingsStore = SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { File(folder, "prefs.preferences_pb") }, folder, folder)
    /** Its library of only its own files, or merged with [servers]; [accounts] are signed in without being part of it. */
    fun library(servers: List<MediaBackend> = emptyList(), accounts: List<Session> = emptyList()): MediaBackend {
        val own = LocalBackend(catalog, local, Session.local()) { accounts }
        return if (servers.isEmpty()) own else MergedBackend(listOf(own) + servers, servers.first().session, accounts = accounts)
    }
    val covers = PlaylistCovers(folder, { "file://$it" })
    val dressed = ArrayList<Pair<String, CoverImage?>>()
    var changes = 0
    val stores = CopyStores(catalog, local, history, { touchyDetails }, guests, choices, settingsStore, { detailsOn }, covers = covers, dressed = { id, worn -> dressed += id to worn }, changed = { changes++ })

    suspend fun file(parts: Set<CopyPart> = CopyPart.entries.toSet()): File =
        File(folder, "out-${System.nanoTime()}.copy").also { stores.write(parts, it, "Phone") }

    suspend fun take(from: CopyDevice, parts: Set<CopyPart> = CopyPart.entries.toSet()): CopyResult = stores.merge(CopyReader.read(from.file(parts)))

    /** Everything it keeps, to compare before and after. */
    suspend fun everything(): String = listOf(local.playlists(), local.likedIds(), history.snapshot(), details.plays(0, Long.MAX_VALUE), guests.exportBackup(null),
        choices.exportBackup(null), covers.exportBackup(null), settingsStore.copyLists()).joinToString("\n")

    override fun close() { scope.cancel(); folder.deleteRecursively() }
}

// the start of a jpeg of that size, with [mark] to tell it by
internal fun jpeg(mark: Int, width: Int = 600, height: Int = 600): ByteArray =
    intArrayOf(0xFF, 0xD8, 0xFF, 0xE0, 0, 4, 1, 1, 0xFF, 0xC0, 0, 11, 8, height shr 8, height and 0xFF, width shr 8, width and 0xFF, 1, 1, 0x11, 0, 0xFF, 0xDA, mark, 0xFF, 0xD9).map { it.toByte() }.toByteArray()

internal fun song(id: String, title: String, artist: String = "Band", album: String = "Album", seconds: Int = 200, path: String = "/music/$artist/$album/$title.flac") =
    Song(id, title, artist, album, "", seconds, albumId = "local-album-$album", artistId = "local-artist-$artist", path = path)

internal fun play(id: String, title: String, at: Long, artist: String = "Band", listened: Long? = 180_000, origin: String? = null) =
    PlayEvent(id, title, artist, "Album", "al", "ar", "", 200, at, listened, origin)
