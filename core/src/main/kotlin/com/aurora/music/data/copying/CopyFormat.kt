package com.aurora.music.data.copying

import com.aurora.music.data.CopiedCover
import com.aurora.music.data.CoverImage
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.DevicePlaylist
import com.aurora.music.data.FollowedArtist
import com.aurora.music.data.GuestLikes
import com.aurora.music.data.HiddenSong
import com.aurora.music.data.LOCAL_PLAYLIST_PREFIX
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.MatchChoice
import com.aurora.music.data.Pin
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.ProcessingPreset
import com.aurora.music.data.ProcessingPresetCodec
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.SmartPlaylist
import com.aurora.music.data.SmartRule
import com.aurora.music.data.SongEdits
import com.aurora.music.data.toSavedTrack
import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The format of what travels. A device refuses one that is newer than the one it knows. */
const val COPY_FORMAT = 1

/** What a copy may weigh. Everything in it comes from another device, so nothing is taken without a limit. */
class CopyLimits(
    val fileBytes: Long = 128L shl 20,
    val unpackedBytes: Long = 384L shl 20,
    val line: Int = 1_000_000,
    val text: Int = 4_096,
    val plays: Int = 250_000,
    val rows: Int = 1_500_000,
    val listed: Int = 500_000,
    val collections: Int = 5_000,
    val covers: Long = 48L shl 20,
)

class CopyFile(val file: File, val size: Long, val sha256: String)

private class Head(val aurora: String? = null, val format: Int? = null, val from: String? = null, val parts: List<String>? = null, val presetsLeftOut: Int? = null)
private class End(val rows: Int? = null)
// a version that doesn't know [edited] or [cover] passes over it and only adds
private class Ids(val of: String? = null, val ids: List<String>? = null, val edited: Map<String, Long?>? = null, val cover: Cover? = null)
private class Tracks(val tracks: List<SavedTrack>? = null, val edited: Map<String, Long?>? = null, val cover: Cover? = null)
// without a picture it was taken away
private class Cover(val at: Long? = null, val jpeg: ByteArray? = null)
private class Guest(val type: String? = null, val song: SavedTrack? = null, val liked: String? = null)
private class GuestList(val type: String? = null, val playlist: DevicePlaylist? = null)
private class Artist(val name: String? = null)
private class Match(val key: String? = null, val choice: MatchChoice? = null)

/**
 * Lines of "kind json", packed. The first says what it is and the last how many there were, so a file that was cut off is
 * told from a whole one. Long lists are spread over lines, which keeps every line short enough to be read safely.
 */
internal class CopyWriter(file: File, from: String, parts: Set<CopyPart>, presetsLeftOut: Int, format: Int = COPY_FORMAT) : Closeable {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val out = BufferedOutputStream(GZIPOutputStream(BufferedOutputStream(DigestOutputStream(FileOutputStream(file), digest)))).bufferedWriter()
    private val gson: Gson = GsonBuilder().registerTypeAdapter(String::class.java, object : TypeAdapter<String>() {
        private val limit = CopyLimits().text
        override fun read(reader: JsonReader): String = reader.nextString()
        override fun write(writer: JsonWriter, value: String?) { writer.value(value?.let { if (it.length <= limit) it else if (it.startsWith("http")) "" else it.take(limit) }) }
    }).registerTypeAdapter(ByteArray::class.java, Pictures).create()
    private var rows = 0
    private var covers = 0L

    init { row("head", Head("copy", format, from.take(64), parts.map { it.key }, presetsLeftOut)) }

    private fun row(kind: String, value: Any) {
        out.append(kind).append(' ')
        gson.toJson(value, out)
        out.append('\n')
        rows++
    }

    fun song(song: CopiedSong) = row("song", song)

    fun playlist(p: LocalPlaylist, cover: CopiedCover? = null) {
        row("playlist", LocalPlaylist(p.id, p.title, p.subtitle, null, null, p.origin, named = p.named, described = p.described))
        p.trackIds.orEmpty().chunked(CHUNK).forEach { row("tracks", Ids(ids = it)) }
        p.foreign.orEmpty().map(CopyClean::track).chunked(TRACKS).forEach { row("lent", Tracks(it)) }
        chunks(p.edited) { row("tracks", Ids(edited = it)) }
        cover(cover)?.let { row("tracks", Ids(cover = it)) }
    }

    fun smartPlaylist(p: SmartPlaylist) = row("smart", p)
    fun likes(ids: List<String>) = ids.chunked(CHUNK).forEach { row("likes", Ids(ids = it)) }
    fun likedPlaylists(ids: List<String>) = ids.chunked(CHUNK).forEach { row("likedlists", Ids(ids = it)) }
    fun guestSong(type: ServerType, song: Song) = row("guestsong", Guest(type.name, song = CopyClean.track(song.toSavedTrack())))
    fun guestLike(type: ServerType, key: String) = row("guestlike", Guest(type.name, liked = key))

    // what no longer fits stays behind
    private fun cover(cover: CopiedCover?): Cover? = cover?.takeIf { covers + (it.jpeg?.size ?: 0) <= CopyLimits().covers }?.let { covers += it.jpeg?.size ?: 0; Cover(it.at, it.jpeg) }

    fun guestPlaylist(type: ServerType, p: DevicePlaylist, cover: CopiedCover? = null) {
        row("guestlist", GuestList(type.name, DevicePlaylist(p.id, p.name, p.description, null, named = p.named, described = p.described)))
        p.songs.orEmpty().map { CopyClean.track(it.toSavedTrack()) }.chunked(TRACKS).forEach { row("guesttracks", Tracks(it)) }
        chunks(p.edited) { row("guesttracks", Tracks(edited = it)) }
        cover(cover)?.let { row("guesttracks", Tracks(cover = it)) }
    }

    private fun chunks(edited: Map<String, Long>?, write: (Map<String, Long>) -> Unit) =
        edited.orEmpty().entries.chunked(CHUNK).forEach { part -> write(part.associate { it.key to it.value }) }

    fun follow(artist: FollowedArtist) = row("follow", artist.copy(imageUrl = CopyClean.cover(artist.imageUrl)))
    fun play(event: PlayEvent, own: Boolean) = row(if (own) "ownplay" else "play", CopyClean.play(event, own))
    fun detail(play: DetailedPlay, own: Boolean) = row(if (own) "owndetail" else "detail", CopyClean.detail(play, own))
    fun hiddenSong(song: HiddenSong, own: Boolean) = row(if (own) "ownhide" else "hide", song)
    fun blockedArtist(name: String) = row("block", Artist(name))
    fun hiddenIn(collection: String, ids: List<String>) = ids.chunked(CHUNK).forEach { row("hidein", Ids(collection, it)) }
    fun match(key: String, choice: MatchChoice) = row("match", Match(key, choice))

    fun preset(preset: ProcessingPreset) {
        out.append("preset ").append(ProcessingPresetCodec.encode(listOf(preset))).append('\n')
        rows++
    }

    fun pin(pin: Pin) = row("pin", pin.copy(coverUrl = CopyClean.cover(pin.coverUrl)))

    fun finish(): String {
        row("end", End(rows))
        out.close()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun close() { out.close() }

    private companion object {
        const val CHUNK = 500
        const val TRACKS = 50
    }
}

private object Pictures : TypeAdapter<ByteArray>() {
    override fun read(reader: JsonReader): ByteArray? {
        if (reader.peek() == com.google.gson.stream.JsonToken.NULL) { reader.nextNull(); return null }
        return Base64.getDecoder().decode(reader.nextString())
    }
    override fun write(writer: JsonWriter, value: ByteArray?) { writer.value(value?.let(Base64.getEncoder()::encodeToString)) }
}

internal object CopyReader {
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Reads all of it or fails with a [CopyException]; nothing is changed here either way. */
    fun read(file: File, allowed: Set<CopyPart>? = null, limits: CopyLimits = CopyLimits()): CopyPackage {
        if (file.length() > limits.fileBytes) throw CopyException(CopyException.TOO_LARGE)
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(file)), 64 * 1024).use { Reading(it, allowed, limits).all() }
        } catch (e: CopyException) { throw e }
        // whatever else goes wrong in here is about what the file says
        catch (e: Exception) { throw CopyException(CopyException.BAD_DATA, e) }
        catch (e: OutOfMemoryError) { throw CopyException(CopyException.TOO_LARGE, e) }
    }

    private fun bad(): Nothing = throw CopyException(CopyException.BAD_DATA)

    private class Reading(input: InputStream, private val allowed: Set<CopyPart>?, private val limits: CopyLimits) {
        private val lines = Lines(input, limits)
        private val pool = HashMap<String, String>()
        private val gson = GsonBuilder().registerTypeAdapter(String::class.java, object : TypeAdapter<String>() {
            // the artist of a long history is in it thousands of times
            override fun read(reader: JsonReader): String? {
                if (reader.peek() == com.google.gson.stream.JsonToken.NULL) { reader.nextNull(); return null }
                val value = reader.nextString()
                if (value.length > limits.text) bad()
                return if (pool.size < POOLED) pool.getOrPut(value) { value } else pool[value] ?: value
            }
            override fun write(writer: JsonWriter, value: String?) { writer.value(value) }
        }).registerTypeAdapter(ByteArray::class.java, Pictures).create()

        private var parts: Set<CopyPart> = emptySet()
        private var listed = 0
        private val songs = HashMap<String, CopiedSong>()
        private val playlists = ArrayList<LocalPlaylist>()
        private val smart = ArrayList<SmartPlaylist>()
        private val likes = LinkedHashSet<String>()
        private val likedPlaylists = LinkedHashSet<String>()
        private val guestSongs = HashMap<ServerType, ArrayList<Song>>()
        private val guestLikes = HashMap<ServerType, ArrayList<String>>()
        private val guestPlaylists = HashMap<ServerType, ArrayList<DevicePlaylist>>()
        private var guestType: ServerType? = null
        private val covers = HashMap<String, CopiedCover>()
        private var pictures = 0L
        private val follows = ArrayList<FollowedArtist>()
        private val plays = ArrayList<CopiedPlay>()
        private val details = ArrayList<CopiedDetail>()
        private val hidden = ArrayList<CopiedHidden>()
        private val blocked = ArrayList<String>()
        private val hiddenIn = HashMap<String, List<String>>()
        private val matches = HashMap<String, MatchChoice>()
        private val presets = ArrayList<ProcessingPreset>()
        private val pins = ArrayList<Pin>()

        private inline fun <reified T> json(text: String): T = gson.fromJson(text, T::class.java) ?: bad()
        private fun part(part: CopyPart) { if (part !in parts) bad() }
        private fun list(count: Int) { listed += count; if (listed > limits.listed) throw CopyException(CopyException.TOO_LARGE) }
        private fun <T> ArrayList<T>.put(value: T, limit: Int = limits.collections) { if (size >= limit) throw CopyException(CopyException.TOO_LARGE); add(value) }
        private fun id(value: String?): String = value?.takeIf { it.isNotBlank() } ?: bad()
        private fun ids(value: Ids): List<String> = value.ids.orEmpty().map(::id).also { list(it.size) }
        private fun edited(value: Map<String, Long?>?): Map<String, Long> = value.orEmpty().entries.associate { (id, at) -> id(id) to time(at) }.also { list(it.size) }
        // far enough from the end that a later change still has a later time
        private fun time(value: Long?): Long = value?.takeIf { it in 1..MAX_TIME } ?: bad()
        private fun cover(id: String?, cover: Cover?) {
            if (cover == null) return
            pictures += cover.jpeg?.size ?: 0
            if (pictures > limits.covers) throw CopyException(CopyException.TOO_LARGE)
            if (cover.jpeg?.let(CoverImage::fits) == false) bad()
            covers[id(id)] = CopiedCover(cover.jpeg, cover.at?.let(::time))
        }
        private fun type(name: String?): ServerType = ServerType.entries.firstOrNull { it.name == name && it.supportsGuest } ?: bad()
        private fun track(track: SavedTrack?): SavedTrack = CopyClean.track(track ?: bad()).also { id(it.id) }

        fun all(): CopyPackage {
            val (first, headJson) = lines.next() ?: bad()
            if (first != "head") bad()
            val head = json<Head>(headJson)
            if (head.aurora != "copy") bad()
            val format = head.format ?: bad()
            if (format > COPY_FORMAT) throw CopyException(CopyException.NEWER)
            if (format < 1) bad()
            parts = head.parts.orEmpty().map { CopyPart.of(it) ?: bad() }.toSet()
            // more than was agreed to
            if (allowed != null && !allowed.containsAll(parts)) bad()
            var rows = 1
            while (true) {
                val (kind, text) = lines.next() ?: bad()
                if (kind == "end") {
                    if (json<End>(text).rows != rows || lines.next() != null) bad()
                    break
                }
                if (++rows > limits.rows) throw CopyException(CopyException.TOO_LARGE)
                row(kind, text)
            }
            return CopyPackage(head.from.orEmpty().filterNot(Char::isISOControl).trim().take(64), parts, songs, playlists, smart, likes.toList(), guestSongs, guestLikes,
                guestPlaylists, likedPlaylists.toList(), follows, plays, details, hidden, blocked, hiddenIn, matches, presets, (head.presetsLeftOut ?: 0).coerceIn(0, 1_000), pins, covers)
        }

        private fun row(kind: String, text: String) {
            when (kind) {
                "song" -> json<CopiedSong>(text).let { s ->
                    list(1)
                    val id = id(s.id as String?)
                    songs[id] = CopiedSong(id, (s.title as String?).orEmpty(), (s.artist as String?).orEmpty(), (s.album as String?).orEmpty(),
                        s.durationSec.coerceAtLeast(0), (s.path as String?).orEmpty())
                }
                "playlist" -> {
                    part(CopyPart.PLAYLISTS)
                    val p = json<LocalPlaylist>(text)
                    if (!LOCAL_ID.matches((p.id as String?).orEmpty())) bad()
                    playlists.put(LocalPlaylist(p.id, p.title.orEmpty(), p.subtitle.orEmpty(), emptyList(), null, p.origin, named = p.named?.let(::time), described = p.described?.let(::time)))
                }
                "tracks" -> json<Ids>(text).let { row ->
                    val more = ids(row)
                    val edited = edited(row.edited)
                    changeLast(playlists) { it.copy(trackIds = it.trackIds.orEmpty() + more, edited = SongEdits.later(it.edited, edited).ifEmpty { null }) }
                    cover(playlists.last().id, row.cover)
                }
                "lent" -> json<Tracks>(text).tracks.orEmpty().map(::track).let { more ->
                    list(more.size)
                    changeLast(playlists) { it.copy(foreign = it.foreign.orEmpty() + more) }
                }
                "smart" -> { part(CopyPart.PLAYLISTS); smart.put(json<SmartPlaylist>(text).let { p -> id(p.id); p.copy(rules = p.rules.orEmpty().mapNotNull { it as SmartRule? }, changedAt = p.changedAt?.let(::time)) }) }
                "likes" -> { part(CopyPart.LIKES); likes += ids(json(text)) }
                "likedlists" -> { part(CopyPart.LIKES); likedPlaylists += ids(json(text)) }
                "guestsong" -> {
                    part(CopyPart.LIKES); list(1)
                    json<Guest>(text).let { guestSongs.getOrPut(type(it.type)) { ArrayList() }.add(track(it.song).toSong().copy(playbackSource = null)) }
                }
                "guestlike" -> {
                    part(CopyPart.LIKES); list(1)
                    json<Guest>(text).let { guestLikes.getOrPut(type(it.type)) { ArrayList() }.add(it.liked?.takeIf(LIKED::matches) ?: bad()) }
                }
                "guestlist" -> {
                    part(CopyPart.PLAYLISTS)
                    val row = json<GuestList>(text)
                    val p = row.playlist ?: bad()
                    if (!DEVICE_ID.matches((p.id as String?).orEmpty())) bad()
                    guestType = type(row.type)
                    guestPlaylists.getOrPut(guestType!!) { ArrayList() }.put(DevicePlaylist(p.id, p.name.orEmpty(), p.description.orEmpty(), emptyList(), named = p.named?.let(::time), described = p.described?.let(::time)))
                }
                "guesttracks" -> json<Tracks>(text).let { row ->
                    val more = row.tracks.orEmpty().map { track(it).toSong().copy(playbackSource = null) }
                    list(more.size)
                    val edited = edited(row.edited)
                    changeLast(guestPlaylists[guestType] ?: bad()) { it.copy(songs = it.songs.orEmpty() + more, edited = SongEdits.later(it.edited, edited).ifEmpty { null }) }
                    cover(guestPlaylists[guestType]!!.last().id, row.cover)
                }
                "follow" -> { part(CopyPart.LIKES); json<FollowedArtist>(text).let { id(it.account); id(it.id); follows.put(it.copy(imageUrl = CopyClean.cover(it.imageUrl)), limits.listed) } }
                "play", "ownplay" -> {
                    part(CopyPart.HISTORY)
                    val own = kind == "ownplay"
                    val play = CopyClean.play(json(text), own)
                    if (play.songId.isBlank() || play.timestamp <= 0) bad()
                    plays.put(CopiedPlay(play, own), limits.plays)
                }
                "detail", "owndetail" -> {
                    part(CopyPart.DETAILS)
                    val own = kind == "owndetail"
                    val play = CopyClean.detail(json(text), own)
                    if (!DETAIL_ID.matches(play.id) || play.track.songId.isBlank() || play.startedAt <= 0) bad()
                    details.put(CopiedDetail(play, own), limits.plays)
                }
                "hide", "ownhide" -> { part(CopyPart.HIDDEN); json<HiddenSong>(text).let { id(it.id); hidden.put(CopiedHidden(it, kind == "ownhide"), limits.listed) } }
                "block" -> { part(CopyPart.HIDDEN); blocked.put(id(json<Artist>(text).name), limits.listed) }
                "hidein" -> { part(CopyPart.HIDDEN); json<Ids>(text).let { row -> hiddenIn[id(row.of)] = hiddenIn[row.of].orEmpty() + ids(row) } }
                "match" -> {
                    part(CopyPart.MATCHES); list(1)
                    val row = json<Match>(text)
                    val c = row.choice ?: bad()
                    matches[id(row.key)] = MatchChoice((c.videoId as String?).orEmpty(), (c.title as String?).orEmpty(), (c.artist as String?).orEmpty(),
                        c.durationSec.coerceAtLeast(0), (c.soundcloudId as String?).orEmpty())
                }
                "preset" -> {
                    part(CopyPart.PRESETS)
                    val library = ProcessingPresetCodec.decode(text)
                    if (library.error != null || library.presets.size != 1) bad()
                    presets.put(library.presets.single().takeIf { it.travels } ?: bad(), ProcessingPresetCodec.MAX_PRESETS)
                }
                "pin" -> {
                    part(CopyPart.PINS)
                    val p = json<Pin>(text)
                    pins.put(Pin(id(p.id as String?), id(p.kind as String?), (p.title as String?).orEmpty(), (p.subtitle as String?).orEmpty(),
                        CopyClean.cover(p.coverUrl as String?), (p.serverId as String?).orEmpty()))
                }
                else -> bad()
            }
        }

        private fun <T> changeLast(list: ArrayList<T>, change: (T) -> T) { if (list.isEmpty()) bad(); list[list.lastIndex] = change(list.last()) }
    }

    /** One line at a time, and never more of it in memory than a line may be long. */
    private class Lines(private val input: InputStream, private val limits: CopyLimits) {
        private val buffer = ByteArray(64 * 1024)
        private var at = 0
        private var end = 0
        private var total = 0L

        fun next(): Pair<String, String>? {
            val line = java.io.ByteArrayOutputStream(512)
            while (true) {
                if (at == end) {
                    end = input.read(buffer); at = 0
                    if (end <= 0) { end = 0; return if (line.size() == 0) null else bad() }
                    total += end
                    if (total > limits.unpackedBytes) throw CopyException(CopyException.TOO_LARGE)
                }
                var i = at
                while (i < end && buffer[i] != '\n'.code.toByte()) i++
                line.write(buffer, at, i - at)
                if (line.size() > limits.line) bad()
                val whole = i < end
                at = if (whole) i + 1 else end
                if (whole) {
                    val text = line.toString("UTF-8")
                    val space = text.indexOf(' ')
                    if (space !in 1..16) bad()
                    return text.substring(0, space) to text.substring(space + 1)
                }
            }
        }
    }

    private const val POOLED = 200_000
    private const val MAX_TIME = 1L shl 52
    private val LOCAL_ID = Regex(Regex.escape(LOCAL_PLAYLIST_PREFIX) + "[0-9A-Za-z-]{1,64}")
    private val DEVICE_ID = Regex(Regex.escape(GuestLikes.DEVICE_PLAYLIST) + "[0-9A-Za-z-]{1,64}")
    private val DETAIL_ID = Regex("[0-9A-Za-z-]{8,64}")
    private val LIKED = Regex("(album|artist|playlist):.+")
}

/** A preset that sounds the same without a file that stays on the device it was made on. */
internal val ProcessingPreset.travels: Boolean get() = audio.dspConvIrPath.isBlank() && irSha256.isBlank() && rackImpulseAssets.isEmpty() &&
    rack.nodes.none { it.impulseId != null }
