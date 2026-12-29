package com.aurora.music.data

import com.aurora.music.model.Song
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.images.Artwork
import java.io.File
import java.io.IOException
import kotlin.math.abs

// a save goes on when its page is closed, and the library follows in the app's own time
suspend fun saveTags(app: CoroutineScope, write: suspend () -> Boolean, refresh: suspend () -> Unit): Boolean = withContext(NonCancellable) {
    write().also { saved ->
        if (saved) app.launch {
            try { refresh() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { AppLog.w("TagFiles", "Could not refresh the library", e) }
        }
    }
}

private val DEVICE_NAMESPACE = mergeNamespace(Session.local()) + MERGE_NAMESPACE_SEP

// a song of a merged library that no server has, so none can change its tags
fun Song.onlyOnDevice(): Boolean = id.startsWith(DEVICE_NAMESPACE)

// a scan would have to open every file for this, so it is read once somebody asks
suspend fun Song.withFileId(): Song = withContext(Dispatchers.IO) {
    val file = if (mbid.isEmpty()) FileLyrics.fileOf(this@withFileId) else null
    // downloads are all named .audio
    if (file == null) this@withFileId
    else copy(mbid = runCatching { TagFiles.recordingId(file, file.extension.takeIf { it != "audio" } ?: suffix) }.getOrDefault(""))
}

object TagFiles {
    private const val LENGTH_TOLERANCE_SEC = 0.5

    private val fields: List<Pair<FieldKey, (AudioTags) -> String>> = listOf(
        FieldKey.TITLE to AudioTags::title,
        FieldKey.ARTIST to AudioTags::artist,
        FieldKey.ALBUM to AudioTags::album,
        FieldKey.ALBUM_ARTIST to AudioTags::albumArtist,
        FieldKey.GENRE to AudioTags::genre,
        FieldKey.YEAR to AudioTags::year,
        FieldKey.TRACK to AudioTags::trackNumber,
    )

    fun read(file: File): AudioTags {
        val tag = AudioFileIO.read(file).tag ?: return AudioTags()
        return AudioTags(
            title = tag.first(FieldKey.TITLE),
            artist = tag.first(FieldKey.ARTIST),
            album = tag.first(FieldKey.ALBUM),
            albumArtist = tag.first(FieldKey.ALBUM_ARTIST),
            genre = tag.first(FieldKey.GENRE),
            year = tag.first(FieldKey.YEAR),
            trackNumber = tag.first(FieldKey.TRACK),
        )
    }

    // taggers put the recording under this name; the track of the release has a field of its own
    fun recordingId(file: File, format: String): String = AudioFileIO.readAs(file, format.lowercase()).tag?.first(FieldKey.MUSICBRAINZ_TRACK_ID).orEmpty()

    // writes only what the listener changed: the editor shows one artist and one genre, putting those back drops all others in an mp3
    fun edit(file: File, before: AudioTags, after: AudioTags, cover: Artwork? = null) {
        val audio = AudioFileIO.read(file)
        val length = audio.seconds()
        val old = audio.tag
        val tag = audio.tagOrCreateAndSetDefault
        for ((key, value) in fields) {
            if (value(after) != value(before)) tag.put(key, value(after))
            // an mp3 with only the old tag at its end gets a new one, and players stop reading the old one then
            else if (old != null && tag !== old) old.first(key).takeIf(String::isNotBlank)?.let { tag.put(key, it) }
        }
        // a picture that can't be embedded must not cost the one that is there
        if (cover != null) runCatching {
            val picture = tag.createField(cover)
            tag.deleteArtworkField()
            tag.setField(picture)
        }
        audio.commit()
        val written = AudioFileIO.read(file).seconds()
        if (length != null && (written == null || abs(written - length) > LENGTH_TOLERANCE_SEC))
            throw IOException("Audio length changed from $length to $written seconds")
    }

    private fun AudioFile.seconds(): Double? = runCatching { audioHeader.preciseTrackLength }.getOrNull()

    private fun Tag.first(key: FieldKey): String = runCatching { getFirst(key) }.getOrNull().orEmpty()

    // a blank value deletes the field so clearing actually clears the tag
    private fun Tag.put(key: FieldKey, value: String) {
        if (value == first(key)) return
        runCatching { if (value.isBlank()) deleteField(key) else setField(key, value) }
    }
}
