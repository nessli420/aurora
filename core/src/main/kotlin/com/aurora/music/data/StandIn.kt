package com.aurora.music.data

import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.remote.ServerLinks
import com.aurora.music.data.rules.RuleSource
import com.aurora.music.model.Song
import com.aurora.music.util.TrackMatch
import com.aurora.music.util.accentArgbFor
import java.net.URLEncoder

/**
 * A playlist can hold songs this device can't get at: files that only another device has, and songs of an account that
 * isn't signed in here. Those play the best match from elsewhere. The playlist itself keeps the song it was given, so
 * the song plays from its own source again as soon as that is there, and goes back unchanged when the playlist is copied.
 */
object StandIn {
    // no service has a dash in its ids
    private const val PREFIX = "aurora-yt://match-"
    // books have no copies elsewhere, and their chapters share names with songs
    private val BOOKS = Session("", "", "", "", ServerType.AUDIOBOOKSHELF).typeLabel

    fun isOne(song: Song): Boolean = song.streamUrl.startsWith(PREFIX)

    /** [song] was lent by an account this library doesn't have; one of the [accounts] signed in here can still be on its server. */
    internal fun lent(song: Song, accounts: List<Session>): Song? {
        if (listOf("aurora-yt://", "aurora-sc://").any(song.streamUrl::startsWith) || opens(song.streamUrl, accounts)) return song
        if (song.spokenPart != null || song.playbackSource?.providerLabel.orEmpty().startsWith(BOOKS)) return null
        val cover = ArtworkUrls.original(song.artworkUrl)
        return matched(Song(song.id, song.title, song.artist, song.album, song.artworkUrl.takeIf { !ServerLinks.needsLogin(cover) || opens(cover, accounts) }.orEmpty(),
            song.durationSec, explicit = song.explicit, accentArgb = song.accentArgb, genre = song.genre, mbid = song.mbid))
    }

    /** The song that waits as [id] for its [file]. */
    internal fun missing(id: String, file: LocalFile): Song? = matched(Song(id, file.title.orEmpty(),
        file.artist.orEmpty().takeUnless { it in UNKNOWN }.orEmpty(), "", "", file.durationSec, accentArgb = accentArgbFor(id)))

    // named after the song and not its id, so a match the listener picks holds in every playlist
    private fun matched(song: Song): Song? {
        if (song.title.isBlank()) return null
        val name = sha256Hex("${TrackMatch.key(song.artist, song.title)}\u0000${song.durationSec}").take(24)
        val query = URLEncoder.encode("${song.title} ${song.artist}".trim(), "UTF-8")
        return song.copy(streamUrl = "$PREFIX$name?q=$query&dur=${song.durationSec}", playbackSource = PlaybackSourceIdentity(source = RuleSource.STREAM))
    }

    private fun opens(link: String, accounts: List<Session>) = ServerLinks.needsLogin(link) && ServerLinks.accountsFor(link, accounts).isNotEmpty()

    internal val UNKNOWN = setOf("Unknown Artist", "<unknown>")
}
