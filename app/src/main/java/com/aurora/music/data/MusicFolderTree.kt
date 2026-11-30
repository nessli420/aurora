package com.aurora.music.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import com.aurora.music.util.accentArgbFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object MusicFolderTree {
    internal fun uri(value: String): Uri? = if (value.startsWith("content://"))
        Uri.parse(value).takeIf { it.authority != null && DocumentsContract.isTreeUri(it) } else null

    // Existing preferences contain filesystem paths. New selections retain the actual grant.
    fun path(value: String): String {
        val tree = uri(value) ?: return value
        return CueLibrary.treePath(tree) ?: documentKey(tree, DocumentsContract.getTreeDocumentId(tree))
    }

    internal fun documentKey(tree: Uri, id: String) = "/${tree.authority}/${Uri.encode(id)}"

    fun hasAccess(context: Context, folders: Collection<String>): Boolean {
        if (folders.none { it.startsWith("content://") }) return false
        return context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() in folders }
    }
}

// MediaStore can omit files on a removable card. Read only the trees the user explicitly chose.
internal class GrantedMusicScanner(private val context: Context) {
    private data class Directory(val id: String, val path: String)
    private data class Entry(val id: String, val name: String, val mime: String, val size: Long, val modified: Long)
    private data class Cached(val size: Long, val modified: Long, val song: Song)
    private var cache = emptyMap<String, Cached>()

    suspend fun songs(folders: Collection<String>, excluded: Collection<String>, indexed: Collection<Song>): List<Song> {
        val trees = folders.mapNotNull(MusicFolderTree::uri)
        if (trees.isEmpty()) { cache = emptyMap(); return emptyList() }
        val allowedRoots = folders.map(MusicFolderTree::path)
        val excludedPaths = excluded.map(MusicFolderTree::path)
        val indexedPaths = indexed.mapTo(HashSet()) { it.path.lowercase() }
        val indexedAlbums = indexed.groupBy { it.path.substringBeforeLast('/').lowercase() to it.album.lowercase() }
            .mapValues { (_, songs) -> songs.distinctBy { it.albumId }.singleOrNull() }
        val visited = hashSetOf<String>()
        val result = mutableListOf<Song>()
        val nextCache = hashMapOf<String, Cached>()
        for (tree in trees) {
            val queue = ArrayDeque<Directory>()
            queue.add(Directory(DocumentsContract.getTreeDocumentId(tree), MusicFolderTree.path(tree.toString())))
            while (queue.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val dir = queue.removeFirst()
                val dirKey = MusicFolderTree.documentKey(tree, dir.id)
                if (dirKey in excludedPaths || !LocalRescan.inScope(dir.path, allowedRoots, excludedPaths)) continue
                if (!visited.add(dirKey)) continue
                for (entry in children(tree, dir.id)) {
                    currentCoroutineContext().ensureActive()
                    val path = "${dir.path}/${entry.name}"
                    if (entry.mime == Document.MIME_TYPE_DIR) {
                        queue.add(Directory(entry.id, path))
                        continue
                    }
                    val suffix = entry.name.substringAfterLast('.', "").lowercase()
                    if (suffix !in LocalRescan.AUDIO_EXTENSIONS && !entry.mime.startsWith("audio/")) continue
                    if (path.lowercase() in indexedPaths || !LocalRescan.inScope(path, allowedRoots, excludedPaths)) continue
                    val key = MusicFolderTree.documentKey(tree, entry.id)
                    if (!visited.add(key)) continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.id)
                    val cached = cache[key]?.takeIf { it.size == entry.size && it.modified == entry.modified && entry.modified > 0 }
                    val song = cached?.song?.copy(streamUrl = uri.toString(), path = path)
                        ?: readSong(uri, entry, key, path, suffix)
                    val sibling = indexedAlbums[dir.path.lowercase() to song.album.lowercase()]
                    result += if (sibling == null) song else song.copy(albumId = sibling.albumId, artworkUrl = sibling.artworkUrl)
                    nextCache[key] = Cached(entry.size, entry.modified, song)
                }
            }
        }
        cache = nextCache
        return result
    }

    private fun children(tree: Uri, parent: String): List<Entry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        return try {
            buildList {
                context.contentResolver.query(uri, columns, null, null, null)?.use { rows ->
                    while (rows.moveToNext()) {
                        val id = rows.getString(0) ?: continue
                        val name = rows.getString(1)?.takeIf { it.isNotEmpty() } ?: continue
                        add(Entry(id, name, rows.getString(2).orEmpty(), rows.getLong(3), rows.getLong(4)))
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            AppLog.w("LocalLibrary", "Unable to list a selected directory (${e.javaClass.simpleName})")
            emptyList()
        }
    }

    private fun readSong(uri: Uri, entry: Entry, key: String, path: String, suffix: String): Song {
        val id = "local-doc-" + sha256Hex(key)
        val dir = path.substringBeforeLast('/')
        val base = Song(id, entry.name.substringBeforeLast('.'), "Unknown Artist", dir.substringAfterLast('/'), "", 0,
            streamUrl = uri.toString(), albumId = "local-doc-album-" + sha256Hex(dir), accentArgb = accentArgbFor(id),
            suffix = suffix, path = path, dateAddedSec = entry.modified / 1000)
        if (suffix == "dsf" || suffix == "dff") return base // LocalLibrary reads native DSD tags separately.
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            fun tag(key: Int) = reader.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
            val album = tag(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            val artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val albumArtist = tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: artist
            base.copy(title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: base.title, artist = artist ?: base.artist,
                album = album ?: base.album, albumId = if (album == null) base.albumId else "local-doc-album-" + sha256Hex("${albumArtist.orEmpty()}\u0000$album"),
                durationSec = ((tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000).toInt(),
                bitrateKbps = (tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0) / 1000,
                genre = tag(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty(),
                trackNumber = tag(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0,
                discNumber = tag(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0)
        } catch (_: RuntimeException) { base }
        finally { runCatching { reader.release() } }
    }

    private companion object {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
