package com.aurora.music.playback.loudness

import com.aurora.music.data.AudioPrefs
import com.aurora.music.data.PlaybackPrefs
import com.aurora.music.model.Song
import kotlin.math.log10
import kotlin.math.pow

/** What a file or a server says about its level. null is not known. */
data class GainTags(val track: Float? = null, val album: Float? = null, val trackPeak: Float? = null, val albumPeak: Float? = null) {
    val known: Boolean get() = track != null || album != null
    /** what is missing here comes from [other], a gain and its own peak stay together. */
    fun or(other: GainTags?): GainTags = if (other == null) this else GainTags(track ?: other.track, album ?: other.album,
        if (track != null) trackPeak else other.trackPeak, if (album != null) albumPeak else other.albumPeak)

    companion object {
        fun of(track: Float, album: Float, trackPeak: Float, albumPeak: Float) = GainTags(track.known(), album.known(), trackPeak.known(), albumPeak.known())
        private fun Float.known() = takeIf { it != 0f && it.isFinite() }
    }
}

val Song.gainTags: GainTags get() = GainTags.of(replayGainTrack, replayGainAlbum, replayGainTrackPeak, replayGainAlbumPeak)
fun Song.withGain(tags: GainTags): Song = copy(replayGainTrack = tags.track ?: 0f, replayGainAlbum = tags.album ?: 0f,
    replayGainTrackPeak = tags.trackPeak ?: 0f, replayGainAlbumPeak = tags.albumPeak ?: 0f)

/** The one place that turns gain tags into a level, the same on every device and output. */
data class GainPolicy(val mode: Int = OFF, val preampDb: Float = 0f, val untaggedDb: Float = 0f) {
    /** [held] is what the peak of the song kept back, so it doesn't clip. */
    data class Level(val db: Double, val tagged: Boolean, val held: Double = 0.0) {
        val linear: Double get() = if (db == 0.0) 1.0 else 10.0.pow(db / 20)
    }

    /**
     * Peaks are those of a song's own channels: [rise] is how far folding them into stereo can lift one, which never gets past
     * full scale. [surround] plays all channels as they are, whose own peaks a scan doesn't know, so it only gets quieter.
     */
    fun level(tags: GainTags?, rise: Double = 1.0, surround: Boolean = false): Level {
        if (mode == OFF) return SAME
        val album = mode == ALBUM
        val gain = (if (album) tags?.album ?: tags?.track else tags?.track ?: tags?.album)?.takeIf(Float::isFinite)
        val peak = (if (album) tags?.albumPeak ?: tags?.trackPeak else tags?.trackPeak ?: tags?.albumPeak)?.takeIf { it.isFinite() && it > 0 }
            ?.let { if (rise > 1) minOf(1.0, it * rise) else it.toDouble() }
        val wanted = (if (gain != null) gain.toDouble() + preampDb else untaggedDb.toDouble()).coerceIn(LOWEST_DB, HIGHEST_DB)
        // without a known peak it may only get quieter
        val room = if (peak != null) -20 * log10(peak) else 0.0
        val db = (if (wanted > 0 || peak != null && peak > 1) minOf(wanted, room) else wanted).let { if (surround) minOf(it, 0.0) else it }
        return Level(db, gain != null, wanted - db)
    }

    companion object {
        const val OFF = 0
        const val TRACK = 1
        const val ALBUM = 2
        const val MAX_TRIM_DB = 15f
        private const val LOWEST_DB = -40.0
        private const val HIGHEST_DB = 24.0
        private val SAME = Level(0.0, false)
        fun of(audio: AudioPrefs, playback: PlaybackPrefs) = GainPolicy(audio.replayGain, playback.replayGainPreampDb, playback.replayGainUntaggedDb)
    }
}
