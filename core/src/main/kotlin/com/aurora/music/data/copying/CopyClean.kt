package com.aurora.music.data.copying

import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.PlayedTrack
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.artwork.ArtworkUrls
import com.aurora.music.data.remote.ServerLinks

/** What may travel and what may be kept. Run on both sides, so neither has to trust the other. */
internal object CopyClean {
    // some services take a login under a name of their own
    private val secret = Regex("(?i)token|api_?key|apikey|passw|secret|auth(?!or)|signature|session|cookie|credential|jwt|bearer|access_?key|^(sig|key|pw|pwd|u|p|t|s)$")
    private val typedLogin = Regex("^(https?://)[^/?#]*@")

    /** An address on the web without anything that signs somebody in. Files and what only this app understands are left out. */
    fun cover(url: String?): String = web(ArtworkUrls.original(url.orEmpty()))

    fun stream(url: String?): String {
        val link = url.orEmpty()
        return if (link.startsWith("aurora-yt://") || link.startsWith("aurora-sc://")) link else web(link)
    }

    private fun web(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return ""
        val link = ServerLinks.withoutLogin(url).replace(typedLogin, "$1").substringBefore('#')
        val query = link.indexOf('?')
        if (query < 0) return link
        val kept = link.substring(query + 1).split('&').filterNot { secret.containsMatchIn(it.substringBefore('=')) }
        return link.substring(0, query) + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
    }

    fun track(track: SavedTrack): SavedTrack = track.copy(artworkUrl = cover(track.artworkUrl), streamUrl = stream(track.streamUrl), path = "",
        durationSec = track.durationSec.coerceAtLeast(0), replayGainTrack = gain(track.replayGainTrack), replayGainAlbum = gain(track.replayGainAlbum),
        trackPeak = peak(track.trackPeak), albumPeak = peak(track.albumPeak),
        playbackCollection = null, spokenPart = null)

    private fun peak(value: Float?) = value?.takeIf { it.isFinite() && it > 0 && it <= 16 }
    private fun gain(value: Float) = if (value.isFinite()) value.coerceIn(-60f, 60f) else 0f

    // gson leaves out what a line doesn't have, so a field can be null whatever its type says
    fun play(e: PlayEvent, own: Boolean): PlayEvent = PlayEvent((e.songId as String?).orEmpty(), (e.title as String?).orEmpty(), (e.artist as String?).orEmpty(),
        (e.album as String?).orEmpty(), if (own) "" else (e.albumId as String?).orEmpty(), if (own) "" else (e.artistId as String?).orEmpty(),
        if (own) "" else cover(e.artworkUrl as String?), e.durationSec.coerceAtLeast(0), e.timestamp, e.listenedMs?.coerceAtLeast(0), e.origin, e.shuffle, e.ending)

    /** Without where it was: neither the coordinates nor the time zone. */
    fun detail(d: DetailedPlay, own: Boolean): DetailedPlay {
        val track = d.track as PlayedTrack?
        val context = (d.context as PlayContext?) ?: PlayContext()
        return DetailedPlay((d.id as String?).orEmpty(), d.startedAt, d.endedAt.coerceAtLeast(d.startedAt), d.listenedMs.coerceAtLeast(0),
            PlayedTrack((track?.songId as String?).orEmpty(), (track?.title as String?).orEmpty(), (track?.artist as String?).orEmpty(),
                (track?.album as String?).orEmpty(), if (own) "" else (track?.albumId as String?).orEmpty(),
                if (own) "" else (track?.artistId as String?).orEmpty(), (track?.durationSec ?: 0).coerceAtLeast(0)),
            context.copy(zone = null, latitude = null, longitude = null, locationAccuracyM = null), d.ending, (d.platform as String?) ?: "android", false)
    }
}
