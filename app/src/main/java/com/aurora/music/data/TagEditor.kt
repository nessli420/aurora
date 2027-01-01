package com.aurora.music.data

import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.reference.PictureTypes
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

private val AUDIO_ROW = Regex("""content://media/[^/]+/audio/media/\d+""")

// the media row to edit; a song's id can belong to a server, and android hands out write access for media rows only,
// so parts of a cue sheet, dsd files and songs from picked folders have none, and nothing here writes the tags of the last three types
fun tagFileOf(song: Song): String? = song.streamUrl.takeIf { AUDIO_ROW.matches(it) && song.suffix.lowercase() !in setOf("ape", "wv", "tta") }

// where android 10 and newer keep a file whose path column is empty or points elsewhere
@Suppress("DEPRECATION")
internal fun mediaPath(volume: String?, folder: String?, name: String?): String? {
    if (volume.isNullOrBlank() || folder == null || name == null) return null
    val root = if (volume == "external_primary") Environment.getExternalStorageDirectory().absolutePath else "/storage/$volume"
    return listOf(root, folder.trim('/'), name).filter(String::isNotEmpty).joinToString("/")
}

class TagEditor(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val rewriter = SongRewriter(File(context.noBackupFilesDir, "tag-edits"),
        read = { song -> rowOf(song)?.let(resolver::openInputStream) },
        overwrite = { song -> rowOf(song)?.let { resolver.openOutputStream(it, "wt") } })

    private val _cutOff = MutableStateFlow<List<SongAddress>>(emptyList())
    // songs a killed app left incomplete and that android only lets us finish after asking the listener
    val cutOff: StateFlow<List<SongAddress>> = _cutOff.asStateFlow()

    init {
        runCatching { Logger.getLogger("org.jaudiotagger").level = Level.OFF }
    }

    suspend fun read(path: String): AudioTags? = withContext(Dispatchers.IO) {
        runCatching { File(path).takeIf(File::exists)?.let(TagFiles::read) }.getOrNull()
    }

    // android 11+ needs one-time user consent to write a media file the app doesnt own
    @RequiresApi(30)
    fun writeConsent(uris: List<String>): IntentSender = MediaStore.createWriteRequest(resolver, uris.map(Uri::parse)).intentSender

    // before holds the tags the editor was opened with
    suspend fun write(song: SongAddress, before: AudioTags, after: AudioTags, artwork: ByteArray? = null): Boolean = withContext(Dispatchers.IO) {
        try {
            rewriter.rewrite(song) { file -> TagFiles.edit(file, before, after, artwork?.takeIf { it.isNotEmpty() }?.let(::cover)) }
        } catch (t: Throwable) {
            com.aurora.music.util.AppLog.e("TagEditor", "write(${song.path}) failed", t)
            false
        }
    }

    // returns the songs that are complete again
    suspend fun finishLeftovers(): List<SongAddress> = withContext(Dispatchers.IO) {
        val leftovers = rewriter.finishLeftovers()
        // android has to be asked for the row the song has by now
        _cutOff.value = leftovers.cutOff.map { song -> runCatching { rowOf(song) }.getOrNull()?.let { song.copy(uri = it.toString()) } ?: song }
        leftovers.finished
    }

    // the row must still be the file the tags were read from; a card that was taken out can come back with new rows
    @Suppress("DEPRECATION")
    private fun rowOf(song: SongAddress): Uri? {
        val uri = Uri.parse(song.uri)
        val modern = Build.VERSION.SDK_INT >= 29
        val columns = if (modern) arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.VOLUME_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME) else arrayOf(MediaStore.MediaColumns.DATA)
        val same = resolver.query(uri, columns, null, null, null)?.use { row ->
            row.moveToFirst() && (row.getString(0) == song.path ||
                modern && mediaPath(row.getString(1), row.getString(2), row.getString(3)) == song.path)
        }
        if (same == true) return uri
        val songs = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return resolver.query(songs, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DATA} = ?", arrayOf(song.path), null)
            ?.use { row -> if (row.moveToFirst()) ContentUris.withAppendedId(songs, row.getLong(0)) else null }
    }

    private fun cover(image: ByteArray) = AndroidArtwork().apply {
        binaryData = image
        mimeType = "image/jpeg"
        pictureType = PictureTypes.DEFAULT_ID
    }
}
