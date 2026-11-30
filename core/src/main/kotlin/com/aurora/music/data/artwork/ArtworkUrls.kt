package com.aurora.music.data.artwork

import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.aurora.music.util.markFreeKey
import com.google.gson.Gson
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64

private val MEDIA_STORE_ART = Regex("content://media/(external|internal|external_primary)/audio/(albumart/[0-9]+|media/[0-9]+/albumart)$")

data class ArtworkRequest(
    val artist: String? = null, val album: String? = null, val title: String? = null,
    val original: String? = null, val duration: Int? = null,
) {
    val key: String get() = MessageDigest.getInstance("SHA-256").digest(
        listOf("2", artist, album, title, original, duration?.toString()).joinToString("\u0000").toByteArray()
    ).joinToString("") { "%02x".format(it) }

    val matchKey: String get() = copy(artist = artworkKey(artist.orEmpty()), album = artworkKey(album.orEmpty()),
        title = artworkKey(title.orEmpty()), original = "").key
}

/** Content URIs let the player, widgets and image loader share the same lazy cover lookup. */
object ArtworkUrls {
    const val AUTHORITY = "com.aurora.music.artwork"
    @Volatile private var prefix = "content://$AUTHORITY/v1/"

    fun useAndroidApplicationId(applicationId: String) {
        prefix = "content://$applicationId.artwork/v1/"
    }
    private val gson = Gson()
    private val unknown = setOf("", "unknown", "unknown artist", "unknown album", "<unknown>")

    fun song(song: Song): Song = song.copy(artworkUrl = cover(song.artworkUrl, song.artist, song.album, song.title, song.durationSec))
    fun album(album: Album): Album = album.copy(artworkUrl = cover(album.artworkUrl, album.artist, album.title))
    fun isArtwork(uri: String): Boolean = uri.startsWith(prefix)

    fun cover(original: String, artist: String, album: String, title: String = "", duration: Int = 0): String {
        if (original.isNotBlank() && !isMediaStoreArt(original)) return original
        return requestUrl(original, artist, album, title, duration)
    }

    internal fun subsonicCover(original: String, artist: String, album: String, title: String = "", duration: Int = 0): String =
        if (original.isBlank() || isServerArt(original)) requestUrl(original, artist, album, title, duration) else original

    private fun requestUrl(original: String, artist: String, album: String, title: String, duration: Int): String {
        if (artworkKey(artist) in unknown) return original
        val knownAlbum = album.takeUnless { artworkKey(it) in unknown }.orEmpty()
        if (knownAlbum.isBlank() && title.isBlank()) return original
        val request = ArtworkRequest(artist.trim(), knownAlbum.trim(), if (knownAlbum.isBlank()) title.trim() else "",
            original, if (knownAlbum.isBlank()) duration else 0)
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(gson.toJson(request).toByteArray(StandardCharsets.UTF_8))
    }

    fun decode(uri: String): ArtworkRequest? = runCatching {
        if (!isArtwork(uri) || uri.length > 8192) return null
        val request = gson.fromJson(String(Base64.getUrlDecoder().decode(uri.removePrefix(prefix)), StandardCharsets.UTF_8), ArtworkRequest::class.java)
        if (request.artist.isNullOrBlank() || listOf(request.artist, request.album, request.title).any { (it?.length ?: 0) > 1024 }) return null
        if (!request.original.isNullOrBlank() && !isMediaStoreArt(request.original) && !isServerArt(request.original)) return null
        if (request.album.isNullOrBlank() && request.title.isNullOrBlank()) return null
        request
    }.getOrNull()

    private fun isMediaStoreArt(uri: String): Boolean = uri.startsWith("content://media/") && MEDIA_STORE_ART.matches(uri)

    // everything before the query, from the last url the parser accepted
    @Volatile private var serverArtPrefix = ""

    internal fun isServerArt(uri: String): Boolean {
        val prefix = serverArtPrefix
        if (prefix.isNotEmpty() && uri.startsWith(prefix) && isPlainQuery(uri.substring(prefix.length))) return true
        val accepted = runCatching {
            val parsed = java.net.URI(uri)
            parsed.scheme in setOf("http", "https") && !parsed.host.isNullOrBlank() &&
                parsed.userInfo == null && parsed.path.endsWith("/rest/getCoverArt.view")
        }.getOrDefault(false)
        if (accepted) serverArtPrefix = uri.substringBefore('?') + "?"
        return accepted
    }

    // these can't change how the parser reads what precedes them; anything else gets a full parse
    private fun isPlainQuery(query: String) = query.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "&=-._+*" }
}

internal fun artworkKey(value: String): String = markFreeKey(value, Normalizer.Form.NFKD)
