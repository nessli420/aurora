package com.aurora.music.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.aurora.music.playback.BitPerfectMixerChoice.integerBits
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The part of Android a bit-perfect stream needs. */
interface BitPerfectOutput {
    fun choose(rate: Int, channels: Int, fileEncoding: Int): MixerChoice
    /** Asks for the mixer first and then opens the track. Throws where Android refuses either. */
    fun open(format: MixerFormat): BitPerfectTrack
    /** Gives the mixer back to the other apps. */
    fun leave()
}

interface BitPerfectTrack {
    val bufferBytes: Int
    val underruns: Int
    /** Takes what fits without waiting, a negative number when the track is gone. */
    fun write(data: ByteBuffer): Int
    fun play()
    fun pause()
    /** Plays what was written to its end. */
    fun stop()
    fun mute(muted: Boolean)
    fun playedFrames(): Long
    fun release()
}

/** Sends the samples of a file to Android's bit-perfect mixer as they are, or the stream to [delegate] where that isn't [wanted] or possible. */
@UnstableApi
class BitPerfectAudioSink(
    delegate: AudioSink,
    private val output: BitPerfectOutput,
    private val wanted: () -> Boolean,
    private val fileEncoding: () -> Int,
    // why this stream can't, whatever the output offers
    private val refusal: () -> String? = { null },
    private val nanos: () -> Long = System::nanoTime,
) : ForwardingAudioSink(delegate) {
    /** The track's format while samples go out untouched. */
    @Volatile var format: MixerFormat? = null
        private set
    /** Why the normal path plays although the mode is on. */
    @Volatile var reason: String? = null
        private set
    /** The bits of the file that are in the track as they were, null where the decoder made the samples up or shortened them. */
    @Volatile var carriedBits: Int? = null
        private set

    private class Stream(val input: Format, val bufferSize: Int, val channels: IntArray?, val fileEncoding: Int)
    private var current: Stream? = null
    private var pending: Stream? = null
    // nothing reached the delegate since it was configured or flushed
    private var untouched = true
    // the delegate was told to end, and only a flush lets its stopped track play again
    private var closing = false
    private var refused: MixerFormat? = null
    @Volatile private var recheck = false
    @Volatile private var reopen = false

    private var track: BitPerfectTrack? = null
    private var listener: AudioSink.Listener? = null
    private var playing = false
    private var muted = false
    private var usage = C.USAGE_MEDIA
    private var ending = false
    private var staging: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var stagedFrom = 0
    private var source: ByteBuffer? = null
    private var sourceStart = 0
    // how much of the current buffer the track had before the delegate took over
    private var shiftUs = 0L
    private var startUs = C.TIME_UNSET
    private var writtenBytes = 0L
    private var played = 0L
    private var stoppedAt = NOT_STOPPED
    private var stoppedFrames = 0L
    private var underruns = 0
    private var fedAt = 0L

    private val frameBytes: Int get() = format?.let { integerBits(it.encoding) / 8 * Integer.bitCount(it.channelMask) } ?: 1
    private val writtenFrames: Long get() = writtenBytes / frameBytes

    /** The mode was switched or the devices changed: the next buffer looks where it belongs. [reopen] where the mixer was lost. */
    fun renegotiate(reopen: Boolean = false) { if (reopen) this.reopen = true; recheck = true }

    // decoders shorten to 16 bits unless float is taken
    override fun getFormatSupport(format: Format): Int = if (wanted() && format.sampleMimeType == MimeTypes.AUDIO_RAW &&
        format.pcmEncoding == C.ENCODING_PCM_FLOAT && format.channelCount in 1..2) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else super.getFormatSupport(format)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val next = Stream(inputFormat, specifiedBufferSize, outputChannels?.copyOf(), fileEncoding())
        ending = false
        if (current == null) { apply(next, choose(next)); return }
        val choice = choose(next)
        if (choice.format != format || closing) { pending = next; return }
        pending = null
        if (choice.format == null) { current = next; reason = choice.reason; forward(next) }
        else { current = next; carriedBits = carried(next) }
    }

    private fun forward(stream: Stream) = super.configure(stream.input, stream.bufferSize, stream.channels)

    private fun choose(stream: Stream): MixerChoice {
        val input = stream.input
        if (!wanted()) return MixerChoice(null)
        refusal()?.let { return MixerChoice(null, it) }
        if (usage != C.USAGE_MEDIA) return MixerChoice(null, "Only music goes to the bit-perfect mixer")
        if (input.sampleMimeType != MimeTypes.AUDIO_RAW || integerBits(input.pcmEncoding) == 0 && input.pcmEncoding != C.ENCODING_PCM_FLOAT ||
            stream.channels?.contentEquals(IntArray(input.channelCount) { it }) == false)
            return MixerChoice(null, "The decoder's samples can't be sent as they are")
        val choice = output.choose(input.sampleRate, input.channelCount, depth(stream))
        return if (choice.format != null && choice.format == refused) MixerChoice(null, "Android did not open a bit-perfect track") else choice
    }

    private fun depth(stream: Stream): Int = stream.fileEncoding.takeIf { integerBits(it) > 0 }
        ?: stream.input.pcmEncoding.takeIf { integerBits(it) > 0 } ?: Format.NO_VALUE

    // float32 holds 24 bits of an integer
    private fun carried(stream: Stream): Int? = integerBits(depth(stream)).takeIf { it > 0 }
        ?.takeIf { it <= if (stream.input.pcmEncoding == C.ENCODING_PCM_FLOAT) 24 else integerBits(stream.input.pcmEncoding) }

    private fun apply(stream: Stream, choice: MixerChoice) {
        val before = format
        val first = current == null
        pending = null
        current = stream
        closeTrack()
        ending = false
        reason = choice.reason
        format = choice.format
        if (choice.format != null) {
            // its track has to be gone before the mixer can change
            if (before == null && !first) { super.reset(); if (playing) super.play() }
            carriedBits = carried(stream)
            staging = ByteBuffer.allocateDirect(CHUNK_FRAMES * frameBytes).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
        } else {
            carriedBits = null
            if (before != null) output.leave()
            shiftUs = if (before != null || closing) sourceUs(stream) else 0
            if (closing) super.flush()
            untouched = true
            forward(stream)
        }
        closing = false
    }

    /** True once everything of the stream before [pending] was heard. */
    private fun finishCurrent(): Boolean {
        if (format == null) {
            if (untouched) return true
            closing = true
            super.playToEndOfStream()
            return super.isEnded()
        }
        ending = true
        finishTrack()
        return ended()
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        look()
        pending?.let { if (!finishCurrent()) return false; apply(it, choose(it)) }
        if (source !== buffer) { source = buffer; sourceStart = buffer.position(); shiftUs = 0 }
        if (format == null) return passOn(buffer, presentationTimeUs, encodedAccessUnitCount)
        ending = false
        return write(buffer, presentationTimeUs, encodedAccessUnitCount).also { if (it) source = null }
    }

    private fun look() {
        if (!recheck) return
        recheck = false
        val again = reopen
        reopen = false
        refused = null
        val old = current ?: return
        if (pending != null) return
        // songs of another depth join without a configure while the mode is off
        val now = Stream(old.input, old.bufferSize, old.channels, fileEncoding())
        current = now
        val choice = choose(now)
        if (choice.format != format || again && track != null) pending = now else reason = choice.reason
    }

    private fun passOn(buffer: ByteBuffer, timeUs: Long, count: Int): Boolean {
        untouched = false
        return super.handleBuffer(buffer, if (timeUs == C.TIME_UNSET) timeUs else timeUs + shiftUs, count).also { if (it) source = null }
    }

    private fun write(buffer: ByteBuffer, timeUs: Long, count: Int): Boolean {
        if (stoppedAt != NOT_STOPPED) {
            if (!ended()) return false
            closeTrack()
        }
        val stream = checkNotNull(current)
        val stride = sampleBytes(stream.input.pcmEncoding) * stream.input.channelCount
        require(buffer.remaining() % stride == 0) { "Incomplete PCM frame" }
        val open = track ?: openTrack() ?: return fallBack(buffer, timeUs, count)
        if (startUs == C.TIME_UNSET) startUs = if (timeUs == C.TIME_UNSET) 0L else maxOf(0L, timeUs + sourceUs(stream))
        while (true) {
            if (staging.hasRemaining()) {
                val taken = open.write(staging)
                if (taken < 0) return lost(buffer, timeUs, count)
                writtenBytes += taken
                watchUnderruns(open)
                if (staging.hasRemaining()) return false
            }
            if (!buffer.hasRemaining()) return true
            fill(buffer, stream.input)
        }
    }

    private fun sourceUs(stream: Stream): Long = source?.let {
        (it.position() - sourceStart) / (sampleBytes(stream.input.pcmEncoding) * stream.input.channelCount).coerceAtLeast(1) *
            1_000_000L / stream.input.sampleRate
    } ?: 0L

    private fun openTrack(): BitPerfectTrack? {
        val wanted = checkNotNull(format)
        return runCatching { output.open(wanted) }.onFailure { refused = wanted }.getOrNull()?.also {
            track = it
            underruns = 0
            fedAt = nanos()
            it.mute(muted)
            if (playing) it.play()
            listener?.onAudioTrackInitialized(describe(wanted, it))
        }
    }

    private fun fallBack(buffer: ByteBuffer, timeUs: Long, count: Int): Boolean {
        apply(checkNotNull(current), MixerChoice(null, "Android did not open a bit-perfect track"))
        return passOn(buffer, timeUs, count)
    }

    // the mixer can be taken away, which one new track survives. a second loss before a sound is the output's own
    private fun lost(buffer: ByteBuffer, timeUs: Long, count: Int): Boolean {
        val silent = writtenBytes == 0L
        closeTrack()
        buffer.position(stagedFrom)
        if (silent) refused = format
        return if (silent) fallBack(buffer, timeUs, count) else write(buffer, timeUs, count)
    }

    private fun fill(buffer: ByteBuffer, input: Format) {
        val target = checkNotNull(format)
        val bits = integerBits(target.encoding)
        val scale = (1L shl (bits - 1)).toDouble()
        val bytes = sampleBytes(input.pcmEncoding)
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frames = minOf(CHUNK_FRAMES, buffer.remaining() / (bytes * input.channelCount))
        staging.clear()
        stagedFrom = buffer.position()
        var at = stagedFrom
        for (i in 0 until frames * input.channelCount) {
            val sample = when (input.pcmEncoding) {
                C.ENCODING_PCM_16BIT -> view.getShort(at).toInt() shl 16 shr (32 - bits)
                C.ENCODING_PCM_24BIT -> (((view.get(at).toInt() and 255) shl 8) or ((view.get(at + 1).toInt() and 255) shl 16) or
                    (view.get(at + 2).toInt() shl 24)) shr (32 - bits)
                C.ENCODING_PCM_32BIT -> view.getInt(at) shr (32 - bits)
                else -> view.getFloat(at).let { if (it.isFinite()) Math.round(it * scale).coerceIn(-scale.toLong(), scale.toLong() - 1).toInt() else 0 }
            }
            when (bits) {
                16 -> staging.putShort(sample.toShort())
                24 -> { staging.put(sample.toByte()); staging.put((sample shr 8).toByte()); staging.put((sample shr 16).toByte()) }
                else -> staging.putInt(sample)
            }
            at += bytes
        }
        staging.flip()
        buffer.position(at)
    }

    private fun watchUnderruns(open: BitPerfectTrack) {
        val now = nanos()
        val count = open.underruns
        if (count > underruns) listener?.onUnderrun(open.bufferBytes,
            open.bufferBytes / frameBytes * 1000L / checkNotNull(format).sampleRate, (now - fedAt) / 1_000_000)
        underruns = count
        fedAt = now
    }

    // a paused track keeps what it has, so it only ends once it plays
    private fun finishTrack() {
        val open = track ?: return
        if (stoppedAt != NOT_STOPPED || !playing) return
        if (staging.hasRemaining()) {
            val taken = open.write(staging)
            if (taken < 0) { closeTrack(); return }
            writtenBytes += taken
            if (staging.hasRemaining()) return
        }
        stoppedFrames = playedFrames()
        open.stop()
        stoppedAt = nanos()
    }

    private fun ended(): Boolean = track == null && !staging.hasRemaining() || stoppedAt != NOT_STOPPED && playedFrames() >= writtenFrames

    private fun playedFrames(): Long {
        val open = track ?: return 0
        val rate = checkNotNull(format).sampleRate
        // devices disagree on what a stopped track says, so its end is timed
        val now = if (stoppedAt == NOT_STOPPED) open.playedFrames() else stoppedFrames + (nanos() - stoppedAt) / 1_000 * rate / 1_000_000
        played = maxOf(played, minOf(now, writtenFrames))
        return played
    }

    private fun closeTrack() {
        track?.let { open ->
            track = null
            open.release()
            format?.let { listener?.onAudioTrackReleased(describe(it, open)) }
        }
        staging.limit(0)
        startUs = C.TIME_UNSET
        writtenBytes = 0
        played = 0
        stoppedAt = NOT_STOPPED
    }

    private fun describe(format: MixerFormat, open: BitPerfectTrack) =
        AudioSink.AudioTrackConfig(format.encoding, format.sampleRate, format.channelMask, false, false, open.bufferBytes)

    override fun playToEndOfStream() {
        look()
        pending?.let { if (!finishCurrent()) return; apply(it, choose(it)) }
        if (format == null) return super.playToEndOfStream()
        ending = true
        finishTrack()
    }

    override fun isEnded(): Boolean = pending == null && if (format == null) super.isEnded() else ending && ended()

    override fun hasPendingData(): Boolean = if (format == null) super.hasPendingData()
        else staging.hasRemaining() || track != null && playedFrames() < writtenFrames

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val rate = format?.sampleRate ?: return super.getCurrentPositionUs(sourceEnded)
        return if (startUs == C.TIME_UNSET) AudioSink.CURRENT_POSITION_NOT_SET else startUs + playedFrames() * 1_000_000L / rate
    }

    override fun play() {
        playing = true
        super.play()
        if (stoppedAt == NOT_STOPPED) track?.play()
    }

    override fun pause() {
        playing = false
        super.pause()
        if (stoppedAt == NOT_STOPPED) track?.pause()
    }

    override fun handleDiscontinuity() { if (format == null) super.handleDiscontinuity() }

    override fun flush() {
        super.flush()
        closeTrack()
        source = null
        shiftUs = 0
        ending = false
        untouched = true
        closing = false
    }

    override fun reset() {
        super.reset()
        closeTrack()
        if (format != null) output.leave()
        format = null
        reason = null
        carriedBits = null
        current = null
        pending = null
        source = null
        refused = null
        playing = false
        ending = false
        untouched = true
        closing = false
    }

    override fun release() {
        closeTrack()
        if (format != null) output.leave()
        format = null
        super.release()
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun setVolume(volume: Float) {
        super.setVolume(volume)
        muted = volume <= 0f
        track?.mute(muted)
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        if (usage != audioAttributes.usage) recheck = true
        usage = audioAttributes.usage
        super.setAudioAttributes(audioAttributes)
    }

    /** The speed and pitch that were asked for, which apply again on the normal path. */
    val askedParameters: PlaybackParameters get() = super.getPlaybackParameters()

    // speed and pitch would change every sample, so the player is told that they don't apply
    override fun getPlaybackParameters(): PlaybackParameters = askedParameters.let {
        if (format == null || it == PlaybackParameters.DEFAULT) it else NOT_APPLIED
    }

    // the player hands back what it was told with every song it skips to
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        if (playbackParameters != NOT_APPLIED) super.setPlaybackParameters(playbackParameters)
    }

    private companion object {
        const val CHUNK_FRAMES = 2048
        const val NOT_STOPPED = Long.MIN_VALUE
        // 1.0 to the ear, but not equal to it: exoplayer drops a request for the speed it thinks it has
        val NOT_APPLIED = PlaybackParameters(Math.nextUp(1f))

        fun sampleBytes(encoding: Int) = if (encoding == C.ENCODING_PCM_FLOAT) 4 else integerBits(encoding) / 8
    }
}
