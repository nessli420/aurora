package com.aurora.music.data

import com.aurora.music.data.remote.AudiobookshelfClient
import com.aurora.music.data.remote.array
import com.aurora.music.data.remote.obj
import com.aurora.music.data.remote.string
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.aurora.music.model.SpokenChapter
import com.aurora.music.model.SpokenPart
import com.google.gson.JsonObject
import kotlin.math.roundToLong

internal fun JsonObject.rows(key: String): List<JsonObject> = array(key).mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }
private fun JsonObject.ms(key: String): Long = string(key).toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    ?.let { (it * 1000.0).roundToLong() } ?: 0

/** With the place the server has in [saved], which is null for something never played. */
internal fun SpokenPart.at(saved: JsonObject?): SpokenPart {
    val finished = saved?.string("isFinished") == "true"
    return copy(resumeMs = saved?.let { if (finished) 0L else it.ms("currentTime") },
        resumeUpdatedAtMs = saved?.string("lastUpdate")?.toLongOrNull() ?: 0, finished = finished)
}

// The book file (inode), episode, library item and account must survive a queue restore independently.
internal data class ShelfTrackId(val account: String, val item: String, val episode: String, val file: String) {
    override fun toString() = "abs:$account:$item:$episode:$file"
    companion object {
        fun parse(id: String, account: String): ShelfTrackId? {
            val fields = id.split(':', limit = 5)
            if (fields.size != 5 || fields[0] != "abs" || fields[1] != account || fields[2].isBlank() || fields[4].isBlank()) return null
            return ShelfTrackId(account, fields[2], fields[3], fields[4])
        }
    }
}

internal class ShelfItem(private val json: JsonObject, private val client: AudiobookshelfClient) {
    val id = json.string("id")
    val isPodcast = json.string("mediaType") == "podcast"
    private val media = json.obj("media")
    private val metadata = media.obj("metadata")
    private val title = metadata.string("title")
    private val author = if (isPodcast) metadata.string("author") else metadata.string("authorName").ifBlank {
        metadata.rows("authors").joinToString(", ") { it.string("name") }
    }
    val description = metadata.string("description")
    private val type get() = if (isPodcast) "Podcast" else "Audiobook"
    private val art get() = client.mediaUrl(id)
    private val count get() = media.string(if (isPodcast) "numEpisodes" else "numTracks").toIntOrNull()
        ?: if (isPodcast) media.array("episodes").size() else media.array("tracks").size()

    fun album(): Album? {
        if (id.isEmpty() || title.isEmpty() || (!isPodcast && count == 0 && media.string("ebookFormat").isNotBlank())) return null
        return Album(id, title, author, art, metadata.string("publishedYear").toIntOrNull() ?: 0,
            count, (media.ms("duration") / 1000).toInt(), releaseType = type)
    }

    fun tracks(progress: Map<Pair<String, String>, JsonObject>): List<Song> {
        // the server keeps episodes in the order it downloaded them, so a show reads newest first like its feed
        if (isPodcast) return media.rows("episodes").sortedByDescending(::released).mapNotNull { episode(it, progress) }

        val tracks = media.rows("tracks").sortedBy { it.string("index").toIntOrNull() ?: Int.MAX_VALUE }
        val duration = media.ms("duration").takeIf { it > 0 } ?: tracks.sumOf { it.ms("duration") }
        val saved = json.get("userMediaProgress")?.takeIf { it.isJsonObject }?.asJsonObject ?: progress[id to ""]
        val chapters = chapters(media)
        return tracks.mapNotNull { track ->
            val ino = inode(track)
            if (ino.isEmpty()) return@mapNotNull null
            val start = track.ms("startOffset")
            val length = track.ms("duration")
            val file = track.obj("metadata")
            val name = if (tracks.size == 1) title else track.string("title").ifBlank { file.string("filename") }
            makeSong(ShelfTrackId(client.account, id, "", ino), name, length, start, duration,
                track.string("index").toIntOrNull() ?: 0, file, chapters.filter { it.startMs >= start && it.startMs < start + length }, saved)
        }
    }

    fun episode(episode: JsonObject, progress: Map<Pair<String, String>, JsonObject>): Song? {
        val eid = episode.string("id")
        val file = episode.obj("audioFile")
        val ino = file.string("ino").ifEmpty { inode(episode.obj("audioTrack")) }
        if (eid.isBlank() || ino.isBlank()) return null
        val duration = file.ms("duration").takeIf { it > 0 } ?: episode.ms("duration")
        return makeSong(ShelfTrackId(client.account, id, eid, ino), episode.string("title"), duration, 0, duration,
            episode.string("index").toIntOrNull() ?: 0, file.obj("metadata"), chapters(episode), progress[id to eid],
            addedSec = released(episode) / 1000)
    }

    // when the feed published the episode, or when the server got it for an episode without a date
    private fun released(episode: JsonObject): Long =
        episode.string("publishedAt").toLongOrNull()?.takeIf { it > 0 } ?: episode.string("addedAt").toLongOrNull() ?: 0

    private fun inode(track: JsonObject): String {
        val prefix = "/api/items/$id/file/"
        val url = track.string("contentUrl")
        if (!url.startsWith(prefix)) return ""
        return url.removePrefix(prefix).takeIf { it.isNotBlank() && it.none { c -> c in "/?#:" } }.orEmpty()
    }

    private fun chapters(parent: JsonObject) = parent.rows("chapters").map {
        SpokenChapter(title = it.string("title"), startMs = it.ms("start"))
    }.sortedBy { it.startMs }

    private fun makeSong(ref: ShelfTrackId, name: String, length: Long, start: Long, total: Long, index: Int,
                         file: JsonObject, chapters: List<SpokenChapter>, saved: JsonObject?,
                         addedSec: Long = (json.string("addedAt").toLongOrNull() ?: 0) / 1000): Song {
        return Song(id = ref.toString(), title = name.ifBlank { title }, artist = author, album = title, albumId = id,
            artworkUrl = art, durationSec = (length / 1000).toInt(), streamUrl = client.mediaUrl(id, ref.file),
            suffix = file.string("ext").removePrefix("."), trackNumber = index, genre = type,
            dateAddedSec = addedSec,
            spokenPart = SpokenPart(itemId = "abs:${ref.account}:$id:${ref.episode}", startMs = start, durationMs = length,
                chapters = chapters, isPodcast = isPodcast, totalDurationMs = total).at(saved))
    }
}
