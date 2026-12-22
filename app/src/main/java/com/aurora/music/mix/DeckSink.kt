package com.aurora.music.mix

import android.media.AudioTrack
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** The output of one song of a mix. It tells to the sample what its track plays, and lets it run faster or slower to meet another song. */
@UnstableApi
internal class DeckSink(delegate: AudioSink, private val track: () -> AudioTrack?) : ForwardingAudioSink(delegate) {
    private var offsetUs = 0L
    private var begun: AudioTrack? = null

    /**
     * The second of the song its track began with. After a seek that is the next block of the decoder, up to a tenth of a second
     * later than asked for. Null while there is none, and once the speed changes on the way.
     */
    @Volatile var firstSec: Double? = null
        private set

    /** How many seconds of sound the track has played. They are heard a little later, by the same time for every song of the mix. */
    val playedSec: Double get() = runCatching {
        track()!!.let { (it.playbackHeadPosition.toLong() and 0xffffffffL) / it.sampleRate.toDouble() }
    }.getOrDefault(0.0)

    /** Runs up to 3% faster to make up for so many seconds, or slower where it is ahead. */
    fun catchUp(seconds: Double) {
        val pace = if (abs(seconds) < 0.002) 1.0 else 1 + (seconds * 2).coerceIn(-0.03, 0.03)
        runCatching {
            val playing = track()!!
            val rate = (playing.sampleRate * pace).roundToInt()
            if (playing.playbackRate != rate) playing.playbackRate = rate
        }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        offsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val playing = track()
        if (playing !== begun) {
            begun = playing
            firstSec = (presentationTimeUs - offsetUs) / 1e6
        }
        return handled
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        if (playbackParameters.speed != getPlaybackParameters().speed) firstSec = null
        super.setPlaybackParameters(playbackParameters)
    }

    override fun flush() {
        firstSec = null
        super.flush()
    }
}
