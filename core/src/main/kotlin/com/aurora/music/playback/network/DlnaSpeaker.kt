package com.aurora.music.playback.network

/** what a speaker does right now. [url] is the song it is about, which can be the one lined up behind the last. */
data class SpeakerState(
    val url: String?, val playing: Boolean, val positionMs: Long, val durationMs: Long, val end: SongEnd?,
    val playWhenReady: Boolean?, val buffering: Boolean, val volume: Int?,
)

/** one speaker, the song on it and the next one lined up behind that. calls wait for its answer. */
class DlnaSpeaker(
    private val renderer: DlnaRenderer,
    private val client: DlnaClient = DlnaClient(),
    private val memory: ReceiverMemory = ReceiverMemory.of(renderer.id),
    // also runs while the phone sleeps
    private val clock: () -> Long,
) {
    private class Loaded(val media: DlnaMedia, val song: DlnaSong)

    private var loaded: Loaded? = null
    private var next: DlnaMedia? = null
    // was lined up and taken back, though it may have been too late for that
    private var withdrawn: DlnaMedia? = null
    // the speaker may still hold on to a next song
    private var lined = false
    private var lineFaults = 0
    // it had the next song while this one still played
    private var inTime = false
    private var silences = 0
    // it has named the next song by itself once, so its word counts
    private var named = false
    // when a song ended without the next one starting by itself
    private var silentSince: Long? = null
    @Volatile private var known: ReceiverFormats? = null
    val takesNext: Boolean get() = memory.takesNext == true

    /** one that says nothing about its formats is asked again next time, and until then gets what every speaker takes. */
    fun formats(): ReceiverFormats {
        known?.let { return it }
        repeat(2) {
            try { return ReceiverFormats(client.protocols(renderer), memory).also { known = it } }
            catch (e: DlnaException) { if (e.answered) return ReceiverFormats(emptyList(), memory).also { known = it } }
        }
        return ReceiverFormats(emptyList(), memory)
    }

    /** [again]: it was here already, in another form or before a problem. */
    @Synchronized fun load(media: DlnaMedia, positionMs: Long, again: Boolean = false) {
        if (!again) memory.forgive()
        client.setUri(renderer, media)
        // not every speaker forgets the next song with the one before it
        letGo()
        withdrawn = withdrawn?.takeIf { lined && it.url != media.url }
        silentSince = null
        loaded = Loaded(media, song(media, positionMs))
    }

    @Synchronized fun playing(value: Boolean) {
        val song = loaded?.song
        if (value) {
            client.play(renderer)
            song?.played()
            seekWhenDue()
        } else if (song?.started == true) {
            client.pause(renderer)
            song.paused()
        }
    }

    @Synchronized fun seek(positionMs: Long) {
        val song = loaded?.song ?: return
        song.seekTo(positionMs)
        if (song.started) seekWhenDue()
    }

    private fun seekWhenDue() {
        val song = loaded?.song ?: return
        val position = song.seek ?: return
        song.sought(accepted = try { client.seek(renderer, position); true } catch (_: DlnaException) { false })
    }

    /** lines up what plays after this song, null takes it back. False: it has to be sent once this one is over. */
    @Synchronized fun follow(media: DlnaMedia?): Boolean {
        if (loaded == null) return false
        if (media == null) { letGo(); return true }
        if (!offersNext()) return false
        val held = lined
        // set first, as it may have arrived although the answer didn't
        next = media
        lined = true
        inTime = false
        try { client.setNextUri(renderer, media) } catch (e: DlnaException) {
            if (!e.answered) throw e
            next = null
            lined = held
            if (e.aboutFormat) throw e
            if (++lineFaults >= LINE_FAULTS) memory.takesNext = false
            return false
        }
        lineFaults = 0
        return true
    }

    /** some refuse to forget it, and then it still plays. */
    private fun letGo() {
        next?.let { withdrawn = it }
        next = null
        if (lined) try { client.setNextUri(renderer, null); lined = false } catch (_: DlnaException) {}
    }

    private fun song(media: DlnaMedia, positionMs: Long) = DlnaSong(positionMs, media.durationMs, exact = !media.audio.original, clock)

    private fun offersNext(): Boolean = memory.takesNext ?: try {
        ("SetNextAVTransportURI" in client.actions(renderer.avTransport)).also { memory.takesNext = it }
    } catch (e: DlnaException) {
        if (e.answered) memory.takesNext = false
        false
    }

    /** takes note that [audio] failed with [error], or in silence. True when a simpler form can be sent instead. */
    fun refuse(audio: SharedAudio, error: Exception? = null): Boolean {
        val fault = error as? DlnaException
        // it played, so something else went wrong
        if (error == null && synchronized(this) { loaded?.song?.heard } == true) return false
        // without an answer it says nothing about the format
        if (error != null && fault?.answered != true) return false
        return formats().refuse(audio, certain = fault?.aboutFormat == true)
    }

    @Synchronized fun status(): SpeakerState {
        val status = client.status(renderer)
        val playing = status.transportState == "PLAYING"
        wentOn(status)
        val current = loaded
        val song = current?.song
        song?.update(status)
        if (current?.song?.heard == true) memory.confirm(current.media.audio)
        if (playing && next != null && song?.end == null) inTime = true
        // stopped by itself, but the next song is lined up and may follow in a moment
        val between = song?.end == SongEnd.FINISHED && next != null && !gaveUp()
        if (playing && song?.end == null) { silentSince = null; seekWhenDue() }
        return SpeakerState(current?.media?.url, playing, song?.positionMs ?: 0,
            current?.media?.durationMs?.takeIf { it > 0 } ?: status.durationMillis,
            end = if (current == null) SongEnd.TAKEN else song?.end.takeIf { !between },
            playWhenReady = when (status.transportState) { "PLAYING" -> true; "PAUSED_PLAYBACK" -> false; else -> null },
            buffering = between || status.transportState == "TRANSITIONING" || song?.starting == true, volume = status.volume)
    }

    private fun wentOn(status: DlnaStatus) {
        val current = loaded ?: return
        if (!active(status)) return
        withdrawn?.takeIf { same(it.url, status.trackUri) }?.let { goTo(it); return }
        val following = next ?: withdrawn?.takeIf { lined } ?: return
        if (same(following.url, status.trackUri)) named = true
        else {
            if (status.transportState != "PLAYING" || !current.song.leftBehind(status.positionMillis)) return
            if (named && same(current.media.url, status.trackUri)) return
            // some go on naming the first song, a few even here
            if (!current.song.behind(status.positionMillis) &&
                !same(following.url, try { client.currentUri(renderer) } catch (_: DlnaException) { "" })) return
        }
        goTo(following)
    }

    private fun goTo(media: DlnaMedia) {
        loaded = Loaded(media, song(media, 0).also { it.played() })
        if (next === media) { next = null; silences = 0 }
        withdrawn = null
        lined = next != null
        silentSince = null
    }

    /** a speaker that takes the next song and then does nothing with it, twice, isn't given another one. */
    private fun gaveUp(): Boolean {
        val since = silentSince ?: clock().also { silentSince = it }
        if (clock() - since < SILENCE_MS) return false
        // too late for it, or stopped over there near the end, which says nothing about the speaker
        if (inTime && ++silences >= LINE_FAULTS) memory.takesNext = false
        next = null
        return true
    }

    private fun active(status: DlnaStatus) = status.transportState in setOf("PLAYING", "PAUSED_PLAYBACK", "TRANSITIONING")
    // a speaker may write the address in its own way, but not the name of the file
    private fun same(url: String?, uri: String) = url != null && uri.isNotBlank() &&
        url.substringAfterLast('/') == uri.trim().substringAfterLast('/')

    @Synchronized fun volume(value: Int) { if (renderer.renderingControl != null) client.setVolume(renderer, value) }

    @Synchronized fun stop() {
        try { client.stop(renderer) }
        catch (e: DlnaException) {
            // some refuse it when they have stopped already
            if (client.status(renderer).transportState !in setOf("STOPPED", "NO_MEDIA_PRESENT")) throw e
        }
        loaded = null
        // the next song may still be there when another one is loaded
        next?.let { withdrawn = it }
        next = null
        silentSince = null
    }

    private companion object {
        const val LINE_FAULTS = 2
        const val SILENCE_MS = 1_200L
    }
}
