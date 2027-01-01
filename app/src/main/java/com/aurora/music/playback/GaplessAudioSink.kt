package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.extractor.OpusUtil
import com.aurora.music.playback.engine.FoldLimiter
import com.aurora.music.playback.engine.StereoDownmix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Outermost sink: presents consecutive same-format tracks to the inner sinks as one continuous stream,
 * so DSP state, resamplers, USB transports and the AudioTrack carry across joins. It trims encoder
 * delay/padding for every path (Media3 only trims on PCM16), cuts a track that overruns its timeline end
 * (untrimmed Opus or AAC padding), runs [GaplessTrimmer] silence trimming, inserts the gapless-off pause,
 * and maps the continuous inner clock back to media time. More than two channels are folded into stereo in front of all that,
 * unless [keepsSurround] says that the output takes them as they are.
 * [inert] keeps the direct bit-perfect USB driver on its own per-track handling; [relay] is the one behind it, for Android.
 */
@UnstableApi
class GaplessAudioSink(
    delegate: AudioSink,
    private val gapMs: () -> Int,
    private val inert: Boolean = false,
    private val relay: GaplessAudioSink? = null,
    private val levels: StreamLevels? = null,
    private val keepsSurround: (channels: Int) -> Boolean = { false },
    // whether the depth of a file makes a new format, which decoders that give float for all of them hide
    private val depthCounts: () -> Boolean = { false },
    // true while the samples of the file reach the output as they are
    private val untouched: () -> Boolean = { false },
    // the format before a downmix, its encoding in the file where the decoder tells, and the downmix, right before the sinks below hear of it
    private val onSource: (format: Format, fileEncoding: Int, downmix: StereoDownmix?) -> Unit = { _, _, _ -> },
    // right before the first audio of another song, and not after a seek within one
    private val onSong: () -> Unit = {},
    // the level of the audio that follows, with true where a song starts
    private val onLevel: (gain: Double, start: Boolean) -> Unit = { _, _ -> },
) : ForwardingAudioSink(delegate) {
    private class Pending(val format: Format, val bufferSize: Int, val channels: IntArray?, val delay: Int, val padding: Int, val lead: Int,
        val fileEncoding: Int)

    /** Frames the decoder dropped that the timeline still counts, set by [GaplessAudioRenderer] before configure. */
    var timelineLead = 0
        set(value) { field = value; relay?.timelineLead = value }
    /** Exact end padding of the track now ending (WebM DiscardPadding), set by [GaplessAudioRenderer]. */
    var discardPadding = 0
        set(value) { field = value; relay?.discardPadding = value }
    /** How the file stores its samples, whatever the decoder makes of them. Set by [GaplessAudioRenderer] before configure. */
    var fileEncoding = Format.NO_VALUE
        set(value) { field = value; relay?.fileEncoding = value }

    private var trimmer: GaplessTrimmer? = null
    private var forwarded: Format? = null
    private var forwardedChannels: IntArray? = null
    private var forwardedBuffer = 0
    private var forwardedEncoding = Format.NO_VALUE
    private var downmix: StereoDownmix? = null
    // in front of the trimmer, so what it holds back never shows in the timeline
    private var limiter: FoldLimiter? = null
    private var folded = DoubleArray(0)
    private var outputChannels = 0
    private var outputEncoding = C.ENCODING_INVALID
    private var pending: Pending? = null
    private var boundaryPending = false
    private var nextStream: IntArray? = null
    private var streamLead = 0
    private var skip = false
    private var referenceDb = -20.0
    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var rate = 0
    private var sampleBytes = 0
    private var block = DoubleArray(0)
    private var staging: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var stagingTimeUs = 0L
    // PrecisionAudioSink can say no after it has read all of [staging], and takes what follows for the same buffer until it is asked again
    private var refused = false
    private var source = 0L
    private var streamDelay = 0
    private val anchors = ArrayDeque<LongArray>()
    private var anchorPending = true
    private var baseUs = C.TIME_UNSET
    private var written = 0L
    private var nextSource = NONE
    private var holdUs = 0L
    // a block that spans the end of a song is passed on in two parts, each at its own level
    private var blockAt = 0
    private var blockLeft = 0
    private var blockSource = 0L
    private class Song(val from: Long, val tags: com.aurora.music.playback.loudness.GainTags?, val id: Long?)
    private var songId: Long? = null
    private val songs = ArrayDeque<Song>()
    private var playing: Song? = null
    private var level = 1.0
    private val segments = ArrayDeque<LongArray>()

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (inert) { anchorPending = true; return super.configure(inputFormat, specifiedBufferSize, outputChannels) }
        val fileEncoding = fileEncoding
        // a decoder that says nothing must not inherit it
        this.fileEncoding = Format.NO_VALUE
        val stripped = inputFormat.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build()
        val delay = inputFormat.encoderDelay.coerceAtLeast(0)
        val padding = inputFormat.encoderPadding.coerceAtLeast(0)
        // a format change without a discontinuity still ends the previous stream
        boundaryPending = true
        anchorPending = true
        streamDelay = delay
        val current = forwarded
        val t = trimmer
        if (t != null && pending == null && current != null && current.pcmEncoding == stripped.pcmEncoding &&
            current.channelCount == stripped.channelCount && current.sampleRate == stripped.sampleRate &&
            forwardedChannels.contentEquals(outputChannels) && (!depthCounts() || forwardedEncoding == fileEncoding)) {
            nextStream = intArrayOf(delay, padding, timelineLead)
            // the join stays hidden, but an output that is chosen during this song has to know its depth
            if (forwardedEncoding != fileEncoding) { forwardedEncoding = fileEncoding; onSource(current, fileEncoding, downmix) }
            return
        }
        nextStream = null
        pending = Pending(stripped, specifiedBufferSize, outputChannels?.copyOf(), delay, padding, timelineLead, fileEncoding)
        if (t?.holding != true && limiter?.holding != true && blockLeft == 0 && !staging.hasRemaining() && !refused) applyPending()
    }

    private fun applyPending() {
        val next = pending ?: return
        pending = null
        forwarded = next.format
        forwardedChannels = next.channels
        forwardedBuffer = next.bufferSize
        forwardedEncoding = next.fileEncoding
        forward()
        if (baseUs != C.TIME_UNSET && rate > 0) { baseUs += written * 1_000_000L / rate; written = 0 }
        trimmer?.let { referenceDb = it.referenceDb }
        // the new trimmer counts its frames from zero again
        source = 0; anchors.clear(); songs.clear(); blockLeft = 0; nextSource = NONE
        val bytes = sampleBytes(next.format.pcmEncoding)
        val format = next.format
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW || bytes == 0 || format.channelCount <= 0 || format.sampleRate <= 0) {
            trimmer = null
            return
        }
        encoding = format.pcmEncoding
        channels = format.channelCount
        rate = format.sampleRate
        sampleBytes = bytes
        trimmer = GaplessTrimmer(outputChannels, rate, referenceDb).also {
            it.skipSilence = skip && !untouched()
            it.tailHold = rate * END_TRIM_MS / 1000
            it.startStream(next.delay, next.padding)
        }
        streamLead = next.lead
        block = DoubleArray(BLOCK_FRAMES * channels)
        staging = newStaging()
    }

    private fun newStaging(): ByteBuffer = ByteBuffer.allocateDirect(BLOCK_FRAMES * outputChannels * sampleBytes(outputEncoding))
        .order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }

    private fun folds(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW && format.channelCount > 2 &&
        sampleBytes(format.pcmEncoding) > 0 && !keeps(format.channelCount, format.sampleRate)

    // android opens no track above that, and only stereo is converted
    private fun keeps(channels: Int, rate: Int) = rate <= ExpectedOutput.MAX_TRACK_RATE && keepsSurround(channels)

    /** Gives the sinks below the current format, or the stereo it is folded into. */
    private fun forward() {
        val format = checkNotNull(forwarded)
        val mix = if (folds(format)) StereoDownmix(format.channelCount, forwardedChannels) else null
        onSource(format, forwardedEncoding, mix)
        downmix = mix
        outputChannels = if (mix != null) 2 else format.channelCount
        outputEncoding = if (mix != null) C.ENCODING_PCM_FLOAT else format.pcmEncoding
        limiter = if (mix != null) FoldLimiter(format.sampleRate) else null
        folded = DoubleArray(maxOf(BLOCK_FRAMES, limiter?.delayFrames ?: 0) * 2)
        try { super.configure(if (mix != null) stereo(format) else format, forwardedBuffer, if (mix != null) null else forwardedChannels) }
        catch (failure: AudioSink.ConfigurationException) { forwarded = null; throw failure }
    }

    private fun stereo(format: Format): Format = format.buildUpon().setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_FLOAT).build()

    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    // the sinks below only ever see the stereo of a surround file
    override fun getFormatSupport(format: Format): Int {
        if (inert || format.channelCount <= 2 || format.sampleMimeType != MimeTypes.AUDIO_RAW) return super.getFormatSupport(format)
        return if (sampleBytes(format.pcmEncoding) > 0) super.getFormatSupport(stereo(format)) else AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    // the sinks below open the next format, or a dac after a seek, while they play. renderers expect a
    // ConfigurationException only from configure: from anywhere else it ends the app instead of the song
    private inline fun <T> orWriteFailure(block: () -> T): T = try { block() } catch (failure: AudioSink.ConfigurationException) {
        throw AudioSink.WriteException(-1, failure.format, false).apply { initCause(failure) }
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean =
        orWriteFailure { feed(buffer, presentationTimeUs, encodedAccessUnitCount) }

    override fun playToEndOfStream() = orWriteFailure { finish() }

    private fun feed(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (inert) return untrimmed(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pending != null) {
            finishBoundary(presentationTimeUs)
            if (!drain()) return false
            applyPending()
        }
        val t = trimmer ?: return untrimmed(buffer, presentationTimeUs, encodedAccessUnitCount)
        val begins = anchorPending && buffer.hasRemaining()
        // the join reads into the next song, over what is still to be passed on
        if (boundaryPending && !drain()) return false
        finishBoundary(presentationTimeUs, buffer)
        if (begins) {
            // media3 keeps trimmed priming out of media time, so the first kept frame sits at the buffer time
            anchors.addLast(longArrayOf(source + streamDelay, presentationTimeUs, rate.toLong()))
            if (levels != null) songs.addLast(levels.at(presentationTimeUs).let { Song(source, it, levels.song) })
            anchorPending = false
            streamDelay = 0
        }
        if (!drain()) return false
        // the switch for an equalizer or another output can come in the middle of a song
        if (channels > 2 && keeps(channels, rate) != (downmix == null)) {
            endFold(t)
            t.letGo()
            if (!drain()) return false
            switchFold(t)
            return feed(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        t.skipSilence = skip && !untouched()
        val frameBytes = sampleBytes * channels
        require(buffer.remaining() % frameBytes == 0) { "Incomplete PCM frame" }
        while (buffer.hasRemaining()) {
            take(t, buffer, minOf(buffer.remaining() / frameBytes, BLOCK_FRAMES))
            // even with the whole buffer taken: only another call passes on what the inner sink had no room for
            if (!drain()) return false
        }
        return true
    }

    private fun take(t: GaplessTrimmer, buffer: ByteBuffer, frames: Int) {
        decode(buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN), buffer.position(), frames)
        buffer.position(buffer.position() + frames * sampleBytes * channels)
        val mix = downmix
        val limiter = limiter
        if (mix == null || limiter == null) { t.queue(block, 0, frames); source += frames; return }
        mix.process(block, 0, frames, folded)
        limiter.process(folded, frames)
        queueFolded(t, limiter, frames)
    }

    // the next song's first frames push out the last ones of this song, so the limiter's gain has no step between them
    private fun joinFold(t: GaplessTrimmer, next: ByteBuffer?) {
        var left = limiter?.takeIf { it.holding }?.delayFrames ?: return
        if (next == null || next.remaining() < left * sampleBytes * channels) return endFold(t)
        while (left > 0) minOf(left, BLOCK_FRAMES).let { take(t, next, it); left -= it }
    }

    // the limiter's last frames, which belong to the song that ends here
    private fun endFold(t: GaplessTrimmer) {
        val limiter = limiter?.takeIf { it.holding } ?: return
        limiter.end(folded)
        queueFolded(t, limiter, limiter.delayFrames)
    }

    private fun queueFolded(t: GaplessTrimmer, limiter: FoldLimiter, frames: Int) {
        t.queue(folded, limiter.offset * 2, frames - limiter.offset)
        source += frames - limiter.offset
    }

    // the song goes on where it is with another number of channels
    private fun switchFold(t: GaplessTrimmer) {
        // a buffer that was taken in part has a time that lies before what is left of it
        val resumeUs = if (anchorPending) C.TIME_UNSET else anchors.last().let { it[1] + (source - it[0]) * 1_000_000L / it[2] }
        val waiting = songs.lastOrNull()
        pending = Pending(checkNotNull(forwarded), forwardedBuffer, forwardedChannels, t.delayLeft, t.paddingLeft, streamLead, forwardedEncoding)
        applyPending()
        if (resumeUs != C.TIME_UNSET) anchors.addLast(longArrayOf(0, resumeUs, rate.toLong()))
        waiting?.let { songs.addLast(Song(0, it.tags, it.id)) }
    }

    // audio that passes as it is still tells the engines how loud its song should be
    private fun untrimmed(buffer: ByteBuffer, timeUs: Long, units: Int): Boolean {
        if (levels != null && buffer.hasRemaining()) {
            val start = anchorPending
            if (start) { playing = levels.at(timeUs).let { Song(0, it, levels.song) }; anchorPending = false; announce() }
            val gain = levels.gain(playing?.tags)
            // the relay knows whether it folds the song, and its level is the one that counts
            if (relay == null && (start || gain != level)) { level = gain; onLevel(gain, start) }
        }
        return super.handleBuffer(buffer, timeUs, units)
    }

    // the next track's first timestamp is where this one ends on the timeline; audio past it is codec padding
    private fun finishBoundary(nextUs: Long, next: ByteBuffer? = null) {
        if (!boundaryPending) return
        boundaryPending = false
        val t = trimmer ?: return
        joinFold(t, next)
        val anchor = anchors.lastOrNull()
        val overrun = if (discardPadding > 0) discardPadding.toLong() else if (nextUs == C.TIME_UNSET || anchor == null) 0L
            else t.streamEnd - anchor[0] - Math.round((nextUs - anchor[1]) * anchor[2] / 1e6) + streamLead
        discardPadding = 0
        t.boundary(gapFrames(), if (overrun >= 2) overrun.toInt() else 0)
        nextStream?.let { t.startStream(it[0], it[1]); streamLead = it[2] }
        nextStream = null
    }

    private fun drain(): Boolean {
        while (true) {
            if (staging.hasRemaining() || refused) {
                refused = !super.handleBuffer(staging, stagingTimeUs, 1)
                if (refused) return false
            }
            val t = trimmer ?: return true
            if (blockLeft == 0) {
                blockAt = 0
                blockLeft = t.read(block, 0, BLOCK_FRAMES)
                if (blockLeft == 0) return true
                blockSource = t.readSource
            }
            val from = if (blockSource == GaplessTrimmer.GAP) blockSource else blockSource + blockAt
            val frames = playable(from)
            if (baseUs == C.TIME_UNSET) baseUs = if (from == GaplessTrimmer.GAP) 0 else mediaUs(from).also { nextSource = from }
            val now = baseUs + written * 1_000_000L / rate
            if (from == GaplessTrimmer.GAP) {
                if (nextSource != NONE) holdUs = mediaUs(nextSource)
                segments.addLast(longArrayOf(now, holdUs, now + frames * 1_000_000L / rate))
                nextSource = NONE
            } else {
                if (from != nextSource) segments.addLast(longArrayOf(now, mediaUs(from), now))
                nextSource = from + frames
            }
            encode(blockAt, frames)
            blockAt += frames; blockLeft -= frames
            stagingTimeUs = now
            written += frames
        }
    }

    // sets the level for the frame at [from] and says how many follow before the next song
    private fun playable(from: Long): Int {
        val levels = levels ?: return blockLeft
        var start = false
        if (from != GaplessTrimmer.GAP) while (songs.isNotEmpty() && songs.first().from <= from) { playing = songs.removeFirst(); start = true }
        if (start) announce()
        val gain = levels.gain(playing?.tags, downmix?.rise ?: 1.0, outputChannels > 2)
        if (start || gain != level) { level = gain; onLevel(gain, start) }
        val next = songs.firstOrNull()?.from
        return if (next == null || from == GaplessTrimmer.GAP) blockLeft else minOf(blockLeft.toLong(), next - from).toInt()
    }

    private fun announce() {
        val id = playing?.id ?: return
        if (id != songId) { songId = id; levels?.heard = id; onSong() }
    }

    private fun mediaUs(at: Long): Long {
        while (anchors.size > 1 && anchors[1][0] <= at) anchors.removeFirst()
        val anchor = anchors.firstOrNull() ?: return at * 1_000_000L / rate
        return anchor[1] + (at - anchor[0]) * 1_000_000L / anchor[2]
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        var position = super.getCurrentPositionUs(sourceEnded)
        if (inert || position == AudioSink.CURRENT_POSITION_NOT_SET) return position
        // reverb and echoes play on after the last frame, which must not count as the next track's time
        if (trimmer != null && baseUs != C.TIME_UNSET) position = minOf(position, baseUs + written * 1_000_000L / rate)
        if (segments.isEmpty()) return position
        while (segments.size > 1 && segments[1][0] <= position) segments.removeFirst()
        val segment = segments.first()
        if (segment[0] > position) return position
        return segment[1] + maxOf(0L, position - segment[2])
    }

    override fun handleDiscontinuity() {
        anchorPending = true
        if (inert || trimmer == null) return super.handleDiscontinuity()
        boundaryPending = true
    }

    private fun finish() {
        if (inert) return super.playToEndOfStream()
        finishBoundary(C.TIME_UNSET)
        if (pending != null) {
            if (!drain()) return
            applyPending()
        }
        trimmer?.let { endFold(it); it.boundary(overrun = discardPadding) }
        discardPadding = 0
        if (!drain()) return
        super.playToEndOfStream()
    }

    override fun isEnded(): Boolean = if (inert) super.isEnded()
        else pending == null && !staging.hasRemaining() && blockLeft == 0 && trimmer?.holding != true && limiter?.holding != true && super.isEnded()

    // the tail held back for the next join or by the limiter doesn't count: it only plays once more audio or the end comes, and a player
    // told otherwise would stay on "playing" in silence when a stream dries up, and never report why
    override fun hasPendingData(): Boolean = if (inert) super.hasPendingData()
        else staging.hasRemaining() || blockLeft > 0 || (trimmer?.available ?: 0) > 0 || super.hasPendingData()

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        if (inert) return super.setSkipSilenceEnabled(skipSilenceEnabled)
        skip = skipSilenceEnabled
        trimmer?.skipSilence = skipSilenceEnabled && !untouched()
        super.setSkipSilenceEnabled(false)
    }

    override fun getSkipSilenceEnabled(): Boolean = if (inert) super.getSkipSilenceEnabled() else skip

    override fun flush() {
        super.flush()
        anchorPending = true
        if (inert) return
        trimmer?.flush()
        // a song whose start was not reached yet still has all of its delay to drop
        if (pending == null && nextStream == null) streamDelay = trimmer?.delayLeft ?: 0
        limiter?.reset()
        clearTimeline()
    }

    override fun reset() {
        super.reset()
        if (inert) return
        trimmer?.let { referenceDb = it.referenceDb }
        trimmer = null
        forwarded = null
        forwardedChannels = null
        forwardedEncoding = Format.NO_VALUE
        downmix = null
        limiter = null
        pending = null
        boundaryPending = false
        nextStream = null
        streamLead = 0
        streamDelay = 0
        clearTimeline()
    }

    private fun clearTimeline() {
        discardPadding = 0
        staging.limit(0)
        refused = false
        source = 0
        blockLeft = 0
        songs.clear()
        anchors.clear()
        anchorPending = true
        baseUs = C.TIME_UNSET
        written = 0
        nextSource = NONE
        segments.clear()
    }

    private fun gapFrames(): Int = if (rate > 0) (gapMs().toLong() * rate / 1000).toInt() else 0

    private fun decode(view: ByteBuffer, start: Int, frames: Int) {
        var at = start
        for (i in 0 until frames * channels) {
            block[i] = when (encoding) {
                C.ENCODING_PCM_16BIT -> view.getShort(at) / 32768.0
                C.ENCODING_PCM_24BIT -> ((view.get(at).toInt() and 0xff) or ((view.get(at + 1).toInt() and 0xff) shl 8) or
                    (view.get(at + 2).toInt() shl 16)) / 8388608.0
                C.ENCODING_PCM_32BIT -> view.getInt(at) / 2147483648.0
                else -> view.getFloat(at).toDouble()
            }
            at += sampleBytes
        }
    }

    private fun encode(first: Int, frames: Int) {
        staging.clear()
        val start = first * outputChannels
        // the processors behind this only take stereo
        val gain = if (outputChannels > 2) level else 1.0
        for (i in start until start + frames * outputChannels) {
            val v = block[i] * gain
            when (outputEncoding) {
                C.ENCODING_PCM_16BIT -> staging.putShort((v * 32768.0).roundToLong().coerceIn(-32768L, 32767L).toInt().toShort())
                C.ENCODING_PCM_24BIT -> (v * 8388608.0).roundToLong().coerceIn(-8388608L, 8388607L).toInt()
                    .let { staging.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
                C.ENCODING_PCM_32BIT -> staging.putInt((v * 2147483648.0).roundToLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
                else -> staging.putFloat(v.toFloat())
            }
        }
        staging.flip()
    }

    companion object {
        const val GAP_MS = 1000
        private const val END_TRIM_MS = 50
        // what the engine takes at once, so a song's last frames are through before the next one's level is set
        private const val BLOCK_FRAMES = 256
        private const val NONE = -2L

        private fun sampleBytes(encoding: Int): Int = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }
}

/** Tells [GaplessAudioSink] about Opus pre-skip, which Media3's Ogg and WebM timelines count but MediaCodec drops. */
@UnstableApi
class GaplessAudioRenderer(context: android.content.Context, factory: MediaCodecAdapter.Factory, selector: MediaCodecSelector,
    fallback: Boolean, handler: android.os.Handler?, listener: AudioRendererEventListener?, private val sink: AudioSink,
) : MediaCodecAudioRenderer(context, factory, selector, fallback, handler, listener, sink) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: android.media.MediaFormat?) {
        (sink as? GaplessAudioSink)?.let {
            it.timelineLead = format.initializationData.firstOrNull()
                ?.takeIf { format.sampleMimeType == MimeTypes.AUDIO_OPUS }?.let(OpusUtil::getPreSkipSamples) ?: 0
            it.fileEncoding = format.pcmEncoding
        }
        super.onOutputFormatChanged(format, mediaFormat)
    }

    override fun handleInputBufferSupplementalData(buffer: androidx.media3.decoder.DecoderInputBuffer) {
        // media3 only attaches 8-byte audio supplemental data for matroska opus discard padding
        val data = buffer.supplementalData
        if (data != null && data.remaining() == 8) {
            val nanos = data.duplicate().order(ByteOrder.LITTLE_ENDIAN).long
            (sink as? GaplessAudioSink)?.discardPadding = Math.round(nanos * OpusUtil.SAMPLE_RATE / 1e9).toInt().coerceAtLeast(0)
        }
        super.handleInputBufferSupplementalData(buffer)
    }

    companion object {
        fun install(out: MutableList<androidx.media3.exoplayer.Renderer>, context: android.content.Context, factory: MediaCodecAdapter.Factory,
            selector: MediaCodecSelector, fallback: Boolean, handler: android.os.Handler, listener: AudioRendererEventListener, sink: AudioSink) {
            val index = out.indexOfFirst { it.javaClass == MediaCodecAudioRenderer::class.java }
            if (index >= 0) out[index] = GaplessAudioRenderer(context, factory, selector, fallback, handler, listener, sink)
        }
    }
}
