package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.AudioTags
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.ai.isDjSpeech
import com.aurora.music.data.isPodcast
import com.aurora.music.data.isRadio
import com.aurora.music.model.Song
import com.aurora.music.playback.PcmLevelMeter
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.GainTags
import com.aurora.music.playback.loudness.gainTags
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

internal const val BLOCK_FRAMES = 1024
internal const val DECODE_FRAMES = 1024

// r128 gains aim 5 dB lower
internal val AudioTags.gainTags: GainTags get() = GainTags(trackGainDb ?: r128TrackGainDb?.plus(5f), albumGainDb ?: r128AlbumGainDb?.plus(5f),
    trackPeak?.takeIf { it > 0 && it <= 16 }, albumPeak?.takeIf { it > 0 && it <= 16 })

// the dj's spoken lines carry the radio prefix too, but they are short files
internal fun Song.isStation() = isRadio() && !isDjSpeech()

internal class OpenTrack(val entry: QueueEntry, val decoder: FfmpegDecoder, val interrupt: AtomicBoolean) {
    val info: StreamInfo = decoder.info
    val tags: AudioTags = decoder.tags
    val rate: Int = info.sampleRate
    private val statedMs = entry.song.durationSec * 1000L
    // a guess doesn't end a song that is known to last longer. What a podcast's feed says is no better than a guess, though
    private val guessedTooShort = info.durationGuessed && !entry.song.isPodcast() && info.durationMs < statedMs - 2_000
    val durationMs: Long = info.durationMs.takeIf { it > 0 && !guessedTooShort } ?: statedMs.takeIf { it > 0 } ?: -1
    val durationFrames: Long = if (durationMs > 0) durationMs * rate / 1000 else -1
    val live: Boolean = entry.song.isStation() && durationMs <= 0
    val precision: SamplePrecision = info.sampleFormat.let { format ->
        when {
            // a downmix and a decimation both leave values between the file's steps
            info.channels > 2 || info.decimatedFrom > 0 -> SamplePrecision.FLOAT_64
            format.kind == SampleKind.INTEGER && format.bits in 1..8 -> SamplePrecision.PCM_SIGNED_8
            format.kind == SampleKind.INTEGER && format.bits in 9..16 -> SamplePrecision.PCM_SIGNED_16
            format.kind == SampleKind.INTEGER && format.bits in 17..24 -> SamplePrecision.PCM_SIGNED_24
            format.kind == SampleKind.INTEGER -> SamplePrecision.PCM_SIGNED_32
            format.kind == SampleKind.FLOAT && format.bits == 32 -> SamplePrecision.FLOAT_32
            else -> SamplePrecision.FLOAT_64
        }
    }
    var startFrame = 0L; private set
    // a live stream has no places to go to
    private val places = info.seekable || durationMs > 0
    private var target = 0L
    // a stream without a length just ends when its connection breaks, only too soon for the song. One with a length does so
    // when a part of it is refused right after it was opened
    val cutShort: Boolean get() = decoder.overHttp && !live && (!info.seekable || decodedMs < 1_000) &&
        durationMs - decoder.positionMs > maxOf(5_000L, durationMs / 50)
    // it ended on the way to the place it was meant to go to
    val fellShort: Boolean get() = decoder.overHttp && !info.seekable && startFrame < target - 2 * rate
    // how far it got since it was opened or last moved
    val decodedMs: Long get() = (decoder.positionFrames - startFrame) * 1000 / rate
    private val gainTags = entry.song.gainTags.or(tags.gainTags)
    private var leveled: Pair<GainPolicy, GainPolicy.Level>? = null

    fun level(policy: GainPolicy): GainPolicy.Level = leveled?.takeIf { it.first == policy }?.second
        ?: policy.level(gainTags).also { leveled = policy to it }

    fun isAt(frame: Long) = !places || target == frame

    /**
     * Goes to the frame that [wanted] names, which may still change on the way: a stream that can't seek is read up to it.
     * False when the frame lies more than [slackMs] behind in such a stream, then only a new one gets there.
     */
    fun position(slackMs: Int = 0, wanted: () -> Long): Boolean {
        while (places) {
            target = wanted()
            val from = decoder.positionFrames
            if (info.seekable) {
                if (from != target) decoder.seekToFrame(target)
                break
            }
            if (target < from - slackMs.toLong() * rate / 1000) return false
            if (target > from) decoder.seekToFrame(minOf(target, from + rate))
            if (decoder.positionFrames == from) break
        }
        startFrame = if (info.seekable) target else decoder.positionFrames
        return true
    }

    fun close() = decoder.close()
}

internal class PendingStart(val track: OpenTrack, val reason: TransitionReason, val format: ChainFormat)

internal class ReadWatch {
    @Volatile private var decoder: FfmpegDecoder? = null
    @Volatile private var since = 0L

    fun begin(decoder: FfmpegDecoder) {
        since = System.nanoTime()
        this.decoder = decoder
    }

    fun end() { decoder = null }

    fun interruptIfStalled(limitNanos: Long) {
        val blocked = decoder ?: return
        if (System.nanoTime() - since > limitNanos) blocked.interrupt()
    }
}

internal class FloatTap(private val meter: PcmLevelMeter) {
    private val bytes = ByteBuffer.allocate(DECODE_FRAMES * 8).order(ByteOrder.LITTLE_ENDIAN)

    fun observe(samples: DoubleArray, frames: Int, timeUs: Long) {
        for (i in 0 until frames * 2) bytes.putFloat(i * 4, samples[i].toFloat())
        meter.observe(bytes, 0, frames * 8, timeUs)
    }
}

internal class Deck(val chain: DspChain, private val watch: ReadWatch, private val policy: () -> GainPolicy) {
    val out = DoubleArray(BLOCK_FRAMES * 2)
    private val decoded = DoubleArray(DECODE_FRAMES * 2)
    private val silence = DoubleArray(DECODE_FRAMES * 2)
    private var gapLeft = 0
    private var decodedCount = 0
    private var decodedOffset = 0
    private var configuredAt = 0L
    var track: OpenTrack? = null; private set
    var pending: PendingStart? = null
    var fill = 0; private set
    var decoderEnded = false; private set
    var draining = false; private set
    var failure: Exception? = null
    var trackFed = 0L; private set
    var produced = 0L; private set
    var mixed = 0L; private set
    var streamStart = 0L; private set
    var trackStart = 0L; private set
    var tap: FloatTap? = null

    val finished: Boolean get() = draining && pending == null && chain.isEnded
    val remainingFrames: Long?
        get() = track?.takeIf { it.durationFrames > 0 }?.let { trackStart + outputFrames(it.durationFrames - it.startFrame) - mixed }

    fun start(track: OpenTrack, format: ChainFormat, streamStart: Long): Long {
        chain.configure(format)
        this.track = track
        this.streamStart = streamStart
        produced = 0
        mixed = 0
        configuredAt = 0
        fill = 0
        draining = false
        resetInput()
        startLevel(track)
        trackStart = chain.latencyFrames.toLong()
        return trackStart
    }

    fun switchTo(track: OpenTrack, format: ChainFormat, gap: Int = 0): Long {
        val boundary = configuredAt + ceilDiv((chain.inputFrames + gap) * format.outputRate, format.resampleRate.toLong()) + chain.latencyFrames
        chain.continueWith(format)
        this.track?.close()
        this.track = track
        resetInput()
        gapLeft = gap
        startLevel(track)
        trackStart = boundary
        return boundary
    }

    fun restartAfterDrain(gap: Int = 0): Long {
        val next = checkNotNull(pending)
        pending = null
        chain.configure(next.format)
        configuredAt = produced
        draining = false
        track?.close()
        track = next.track
        resetInput()
        gapLeft = gap
        val boundary = produced + ceilDiv(gap.toLong() * next.format.outputRate, next.format.resampleRate.toLong()) + chain.latencyFrames
        startLevel(next.track)
        trackStart = boundary
        return boundary
    }

    fun endInput() {
        if (draining) return
        chain.queueEndOfStream()
        draining = true
    }

    fun fill(max: Int = BLOCK_FRAMES): Boolean {
        var progress = false
        while (fill < max) {
            val count = chain.readOutput(out, fill, max - fill)
            if (count > 0) {
                fill += count
                produced += count
                progress = true
                continue
            }
            val track = track ?: break
            if (draining || decoderEnded) break
            // gapless off: silence runs through the chain so tails ring out before the next track
            if (gapLeft > 0) {
                val accepted = chain.queueInput(silence, 0, minOf(gapLeft, DECODE_FRAMES))
                if (accepted == 0) break
                gapLeft -= accepted
                progress = true
                continue
            }
            if (decodedOffset == decodedCount && !read(track)) break
            chain.engine.inputGain = track.level(policy()).linear
            val accepted = chain.queueInput(decoded, decodedOffset, decodedCount - decodedOffset)
            if (accepted == 0) break
            decodedOffset += accepted
            trackFed += accepted
            progress = true
        }
        return progress
    }

    fun outputFrames(sourceFrames: Long): Long {
        val format = chain.format ?: return 0
        return ceilDiv(sourceFrames * format.outputRate, format.resampleRate.toLong())
    }

    fun consume(frames: Int) {
        val count = minOf(frames, fill)
        if (count < fill) System.arraycopy(out, count * 2, out, 0, (fill - count) * 2)
        fill -= count
        mixed += frames
    }

    fun detach(): OpenTrack? {
        val detached = track
        track = null
        release()
        return detached
    }

    fun release() {
        track?.close()
        pending?.track?.close()
        track = null
        pending = null
        chain.flush()
        fill = 0
        draining = false
        tap = null
        resetInput()
    }

    private fun read(track: OpenTrack): Boolean {
        watch.begin(track.decoder)
        val count = try {
            track.decoder.read(decoded, DECODE_FRAMES)
        } catch (e: Exception) {
            failure = e
            -1
        } finally {
            watch.end()
        }
        if (count < 0) {
            decoderEnded = true
            return false
        }
        tap?.observe(decoded, count, (track.startFrame + trackFed) * 1_000_000L / track.rate)
        decodedCount = count
        decodedOffset = 0
        return true
    }

    // the frames of the song before it went in at theirs already
    private fun startLevel(track: OpenTrack) = chain.engine.startInputGain(track.level(policy()).linear)

    private fun resetInput() {
        gapLeft = 0
        decodedCount = 0
        decodedOffset = 0
        decoderEnded = false
        trackFed = 0
        failure = null
    }

    private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b
}
