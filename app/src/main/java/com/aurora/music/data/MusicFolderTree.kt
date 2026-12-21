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
    private data class Listing(val documents: MutableMap<String, MusicDocument>, val complete: Boolean)
    private val index by lazy { MusicFolderIndex(context) }

    suspend fun songs(folders: Collection<String>, excluded: Collection<String>, indexed: Collection<Song>,
                      rescan: Boolean, dsdStamps: MutableMap<String, String>): List<Song> {
        val trees = folders.mapNotNull(MusicFolderTree::uri)
        index.retain(trees)
        if (trees.isEmpty()) return emptyList()
        val grants = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri }
        val excludedPaths = excluded.mapTo(hashSetOf(), MusicFolderTree::path)
        val indexedPaths = indexed.mapTo(HashSet()) { it.path.lowercase() }
        val indexedAlbums = indexed.groupBy { it.path.substringBeforeLast('/').lowercase() to it.album.lowercase() }
            .mapValues { (_, songs) -> songs.distinctBy { it.albumId }.singleOrNull() }
        val visited = hashSetOf<String>()
        val result = mutableListOf<Song>()

        for (tree in trees) {
            if (tree !in grants || !rootIsAvailable(tree)) continue
            val previous = index.read(tree)
            val cached = previous?.takeIf { !rescan && it.excluded == excludedPaths }
            val listing = cached?.let { Listing(it.documents, complete = true) }
                ?: scanTree(tree, excludedPaths, previous?.documents.orEmpty())
            var changed = cached == null
            val entries = listing.documents.entries.iterator()
            while (entries.hasNext()) {
                currentCoroutineContext().ensureActive()
                val row = entries.next()
                val id = row.key
                var document = row.value
                if (document.path.lowercase() in indexedPaths) {
                    if (document.song != null) { document.song = null; changed = true }
                    continue
                }
                val key = MusicFolderTree.documentKey(tree, id)
                if (key in visited) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                // If a MediaStore row disappeared, distinguish a de-indexed file from a deleted one.
                if (cached != null && document.song == null) {
                    val current = queryEntries(uri) ?: continue
                    val entry = current.firstOrNull { it.id == id && it.isAudio() }
                    if (entry == null) {
                        entries.remove()
                        changed = true
                        continue
                    }
                    document = MusicDocument(document.path.substringBeforeLast('/') + "/" + entry.name, entry.size, entry.modified)
                    row.setValue(document)
                }
                visited += key
                val song = document.song ?: readSong(uri, key, document).also { document.song = it; changed = true }
                if (document.modified > 0 && (song.suffix == "dsf" || song.suffix == "dff"))
                    dsdStamps[song.id] = "${document.modified}:${document.size}"
                val sibling = indexedAlbums[document.path.substringBeforeLast('/').lowercase() to song.album.lowercase()]
                result += if (sibling == null) song else song.copy(albumId = sibling.albumId, artworkUrl = sibling.artworkUrl)
            }
            currentCoroutineContext().ensureActive()
            if (changed && listing.complete) index.write(tree, MusicFolderSnapshot(excludedPaths, listing.documents))
        }
        return result
    }

    // A persisted grant can outlive a removed card. Probe the root without enumerating its children.
    private fun rootIsAvailable(tree: Uri): Boolean {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return try {
            context.contentResolver.query(root, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } == true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
    }

    private suspend fun scanTree(tree: Uri, excluded: Set<String>, previous: Map<String, MusicDocument>): Listing {
        val root = MusicFolderTree.path(tree.toString())
        val roots = listOf(root)
        val queue = ArrayDeque<Directory>()
        queue.add(Directory(DocumentsContract.getTreeDocumentId(tree), root))
        val visited = hashSetOf<String>()
        val documents = linkedMapOf<String, MusicDocument>()
        var complete = true
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val dir = queue.removeFirst()
            if (!visited.add(dir.id) || MusicFolderTree.documentKey(tree, dir.id) in excluded ||
                !LocalRescan.inScope(dir.path, roots, excluded)) continue
            val entries = queryEntries(DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir.id))
            if (entries == null) {
                complete = false
                continue
            }
            for (entry in entries) {
                val path = "${dir.path}/${entry.name}"
                if (entry.mime == Document.MIME_TYPE_DIR) {
                    queue.add(Directory(entry.id, path))
                    continue
                }
                if (!entry.isAudio()) continue
                if (!LocalRescan.inScope(path, roots, excluded)) continue
                val cached = previous[entry.id]?.takeIf {
                    !it.retryTags && entry.modified > 0 && it.modified == entry.modified && it.size == entry.size && it.path == path
                }
                documents[entry.id] = cached ?: MusicDocument(path, entry.size, entry.modified)
            }
        }
        return Listing(documents, complete)
    }

    private fun Entry.isAudio() = name.substringAfterLast('.', "").lowercase() in LocalRescan.AUDIO_EXTENSIONS || mime.startsWith("audio/")

    private fun queryEntries(uri: Uri): List<Entry>? {
        return try {
            context.contentResolver.query(uri, columns, null, null, null)?.use { rows ->
                if (rows.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || rows.extras.containsKey(DocumentsContract.EXTRA_ERROR)) return null
                buildList {
                    while (rows.moveToNext()) {
                        val id = rows.getString(0) ?: continue
                        val name = rows.getString(1)?.takeIf { it.isNotEmpty() } ?: continue
                        add(Entry(id, name, rows.getString(2).orEmpty(), rows.getLong(3), rows.getLong(4)))
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            AppLog.w("LocalLibrary", "Unable to query a selected document (${e.javaClass.simpleName})")
            null
        }
    }

    private fun readSong(uri: Uri, key: String, document: MusicDocument): Song {
        val path = document.path
        val name = path.substringAfterLast('/')
        val suffix = name.substringAfterLast('.', "").lowercase()
        val id = "local-doc-" + sha256Hex(key)
        val dir = path.substringBeforeLast('/')
        val base = Song(id, name.substringBeforeLast('.'), "Unknown Artist", dir.substringAfterLast('/'), "", 0,
            streamUrl = uri.toString(), albumId = "local-doc-album-" + sha256Hex(dir), accentArgb = accentArgbFor(id),
            suffix = suffix, path = path, dateAddedSec = document.modified / 1000)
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
                year = tag(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0,
                trackNumber = tag(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0,
                discNumber = tag(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0)
        } catch (_: RuntimeException) { document.retryTags = true; base }
        finally { runCatching { reader.release() } }
    }

    private companion object {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
