package com.aurora.music.data.artwork

import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.foryou.MIX_COVER_PREFIX
import com.aurora.music.model.Album
import com.aurora.music.model.Song
import com.aurora.music.util.markFreeKey
import com.google.gson.Gson
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64

// a cover from PlaylistCovers, the only files of aurora itself that other apps get
private val PLAYLIST_COVER = Regex("file:/{1,3}(?:[A-Za-z0-9_.~:-]+/)+playlist_covers/[0-9a-f]{64}\\.jpg")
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

    // nothing to look a cover up by, only the picture at [original]
    val plain: Boolean get() = artist.isNullOrBlank()
}

/** Content URIs let the player, widgets and image loader share the same lazy cover lookup. */
object ArtworkUrls {
    const val AUTHORITY = "com.aurora.music.artwork"
    @Volatile private var prefix = "content://$AUTHORITY/v1/"
    // a web cover as other apps see it, see [published]
    @Volatile private var webPrefix = "content://$AUTHORITY/v2/"

    fun useAndroidApplicationId(applicationId: String) {
        prefix = "content://$applicationId.artwork/v1/"
        webPrefix = "content://$applicationId.artwork/v2/"
    }
    private val gson = Gson()
    private val anyArtwork = Regex("(content://[^/]+\\.artwork/v([12])/)(.+)")
    private val unknown = setOf("", "unknown", "unknown artist", "unknown album", "<unknown>")

    fun song(song: Song): Song = song.copy(artworkUrl = cover(song.artworkUrl, song.artist, song.album, song.title, song.durationSec))
    fun album(album: Album): Album = album.copy(artworkUrl = cover(album.artworkUrl, album.artist, album.title))
    fun isArtwork(uri: String): Boolean = uri.startsWith(prefix) || uri.startsWith(webPrefix)

    /**
     * The address a media session or a car gets for [cover]. Every app may read it there, so covers on the web go through
     * Aurora's own provider, which only opens for apps it was granted to. [original] gives the cover back.
     */
    fun published(cover: String): String = when {
        cover.startsWith(webPrefix) -> cover
        cover.startsWith(MIX_COVER_PREFIX) -> published(cover.substringAfter('|', ""))
        cover.startsWith("http://") || cover.startsWith("https://") -> ServerLinks.withoutLogin(cover).takeIf(::isWeb)?.let { webPrefix + encode(it) }.orEmpty()
        isPlaylistCover(cover) -> webPrefix + encode(cover)
        else -> ServerLinks.withoutLogin(cover)
    }

    internal fun isPlaylistCover(uri: String): Boolean = uri.startsWith("file:") && ".." !in uri && PLAYLIST_COVER.matches(uri)

    fun original(uri: String): String =
        if (uri.startsWith(webPrefix)) decoded(uri.removePrefix(webPrefix))?.takeIf { isWeb(it) || isPlaylistCover(it) }.orEmpty() else uri

    /** Saved addresses can come from another build, so any application id counts. A [published] one goes back to its cover. */
    internal fun withoutLogin(uri: String): String {
        val (start, version, encoded) = anyArtwork.matchEntire(uri)?.destructured ?: return uri
        val text = decoded(encoded) ?: return uri
        if (version == "2") return if (isWeb(text)) ServerLinks.withoutLogin(text) else uri
        if ("getCoverArt" !in text || ServerLinks.ACCOUNT in text) return uri
        val request = runCatching { gson.fromJson(text, ArtworkRequest::class.java) }.getOrNull() ?: return uri
        val original = request.original?.let(ServerLinks::withoutLogin)
        return if (original == request.original) uri else start + encode(gson.toJson(request.copy(original = original)))
    }

    private fun isWeb(cover: String) = cover.toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true
    private fun encode(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(StandardCharsets.UTF_8))
    private fun decoded(text: String): String? = runCatching { String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8) }.getOrNull()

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
        return prefix + encode(gson.toJson(request))
    }

    fun decode(uri: String): ArtworkRequest? = runCatching {
        if (!isArtwork(uri) || uri.length > 8192) return null
        if (uri.startsWith(webPrefix)) return original(uri).takeIf { it.isNotEmpty() }?.let { ArtworkRequest(original = it) }
        val request = gson.fromJson(decoded(uri.removePrefix(prefix)), ArtworkRequest::class.java)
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
