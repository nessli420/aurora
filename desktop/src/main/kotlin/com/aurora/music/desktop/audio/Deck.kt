package com.aurora.music.desktop.audio

import com.aurora.music.desktop.audio.decode.AudioTags
import com.aurora.music.desktop.audio.decode.DSD_IDLE
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.audio.decode.SongDecoder
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.ai.isDjSpeech
import com.aurora.music.data.isPodcast
import com.aurora.music.data.isRadio
import com.aurora.music.model.Song
import com.aurora.music.playback.PcmLevelMeter
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.engine.PaceStage
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.GainTags
import com.aurora.music.playback.loudness.gainTags
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

internal const val BLOCK_FRAMES = 1024
internal const val DECODE_FRAMES = 1024

// r128 gains aim 5 dB lower
internal val AudioTags.gainTags: GainTags get() = GainTags(trackGainDb ?: r128TrackGainDb?.plus(5f), albumGainDb ?: r128AlbumGainDb?.plus(5f),
    trackPeak?.takeIf { it > 0 && it <= 16 }, albumPeak?.takeIf { it > 0 && it <= 16 })

// the dj's spoken lines carry the radio prefix too, but they are short files
internal fun Song.isStation() = isRadio() && !isDjSpeech()

// a frame of dsd silence, 16 bits of each channel as in the frames of a raw song
internal const val IDLE_WORD = (DSD_IDLE shl 8) or DSD_IDLE

/** The device that said it takes a raw song, and the format it takes it in. */
internal class DopTarget(val deviceId: String?, val encoding: OutputEncoding)

internal class OpenTrack(val entry: QueueEntry, val decoder: SongDecoder, val interrupt: AtomicBoolean,
    readers: Executor = Executor { Thread(it).start() }, val dop: DopTarget? = null) {
    val info: StreamInfo = decoder.info
    // its frames are bits, which nothing may touch
    val raw: Boolean get() = info.dop
    val tags: AudioTags = decoder.tags
    val rate: Int = info.sampleRate
    private val ahead = ReadAhead(decoder, rate, interrupt, readers)
    private val statedMs = entry.song.durationSec * 1000L
    // a guess doesn't end a song that is known to last longer. What a podcast's feed says is no better than a guess, though
    private val guessedTooShort = info.durationGuessed && !entry.song.isPodcast() && info.durationMs < statedMs - 2_000
    val durationMs: Long = info.durationMs.takeIf { it > 0 && !guessedTooShort } ?: statedMs.takeIf { it > 0 } ?: -1
    val durationFrames: Long = if (durationMs > 0) durationMs * rate / 1000 else -1
    val live: Boolean = entry.song.isStation() && durationMs <= 0
    val precision: SamplePrecision = info.sampleFormat.let { format ->
        when {
            // a downmix and a decimation both leave values between the file's steps
            info.channels > 2 || info.decimatedFrom > 0 || info.dsdRate > 0 -> SamplePrecision.FLOAT_64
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
        durationMs - positionMs > maxOf(5_000L, durationMs / 50)
    // it ended on the way to the place it was meant to go to
    val fellShort: Boolean get() = decoder.overHttp && !info.seekable && startFrame < target - 2 * rate
    // up to where its sound was taken, which lies behind what is decoded already
    val positionMs: Long get() = ahead.positionFrames * 1000 / rate
    // how far it got since it was opened or last moved
    val decodedMs: Long get() = (ahead.positionFrames - startFrame) * 1000 / rate
    val streamTitle: String? get() = ahead.streamTitle
    // its first sample is in the middle of a sound
    val startsInside: Boolean get() = startFrame > 0 || live || decoder.cutFromAlbum
    private val gainTags = entry.song.gainTags.or(tags.gainTags)
    private var leveled: Pair<GainPolicy, GainPolicy.Level>? = null

    fun level(policy: GainPolicy): GainPolicy.Level = leveled?.takeIf { it.first == policy }?.second
        ?: policy.level(gainTags, info.downmix?.rise ?: 1.0).also { leveled = policy to it }

    fun isAt(frame: Long) = !places || target == frame

    /**
     * Goes to the frame that [wanted] names, which may still change on the way: a stream that can't seek is read up to it.
     * False when the frame lies more than [slackMs] behind in such a stream, then only a new one gets there.
     */
    fun position(slackMs: Int = 0, wanted: () -> Long): Boolean {
        val slack = slackMs.toLong() * rate / 1000
        if (places) {
            target = wanted()
            val from = ahead.positionFrames
            val there = ahead.skipTo(target) || !info.seekable && target in from - slack..from
            if (!there && (!info.seekable && target < from || !ahead.moved { goTo(slack, wanted) })) return false
        }
        startFrame = if (info.seekable) target else ahead.positionFrames
        return true
    }

    private fun goTo(slack: Long, wanted: () -> Long): Boolean {
        while (true) {
            target = wanted()
            if (info.seekable) {
                decoder.seekToFrame(target)
                return true
            }
            val from = decoder.positionFrames
            if (target < from - slack) return false
            if (target > from) decoder.seekToFrame(minOf(target, from + rate))
            if (decoder.positionFrames == from) return true
        }
    }

    fun readAhead() = ahead.start()

    /** See [ReadAhead.read]. */
    fun read(samples: DoubleArray, max: Int): Int = ahead.read(samples, max)

    fun interruptIfStuck(limitNanos: Long) = ahead.interruptIfStuck(limitNanos)

    fun close() = ahead.close()
}

internal class PendingStart(val track: OpenTrack, val reason: TransitionReason, val format: ChainFormat?)

internal class ReadWatch {
    // the song whose next sound is not there yet
    @Volatile var waiting: OpenTrack? = null

    fun interruptIfStalled(limitNanos: Long) { waiting?.interruptIfStuck(limitNanos) }
}

internal class FloatTap(private val meter: PcmLevelMeter) {
    private val bytes = ByteBuffer.allocate(DECODE_FRAMES * 8).order(ByteOrder.LITTLE_ENDIAN)

    fun observe(samples: DoubleArray, frames: Int, timeUs: Long) {
        for (i in 0 until frames * 2) bytes.putFloat(i * 4, samples[i].toFloat())
        meter.observe(bytes, 0, frames * 8, timeUs)
    }
}

/** [wanted] is how fast and how high songs play, and counts from the next start on. */
internal class Deck(val chain: DspChain, private val watch: ReadWatch, private val wanted: () -> Pace = { Pace.NONE }, private val policy: () -> GainPolicy) {
    val out = DoubleArray(BLOCK_FRAMES * 2)
    private val decoded = DoubleArray(DECODE_FRAMES * 2)
    private val silence = DoubleArray(DECODE_FRAMES * 2)
    // changes speed and pitch before the chain, null while neither is changed
    var stage: PaceStage? = null; private set
    val pace: Pace get() = stage?.pace ?: Pace.NONE
    private var staging = false
    private var staged = DoubleArray(0)
    private var stagedCount = 0
    private var stagedOffset = 0
    // what went into the stage, and where in its output the current song begins
    private var stagedIn = 0L
    private var songAt = 0L
    private var gapLeft = 0
    private var decodedCount = 0
    private var decodedOffset = 0
    private var configuredAt = 0L
    // its song goes past the chain
    var raw = false; private set
    // the part of the chain's delay that trackStart includes
    private var delay = 0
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
    var proof: EngineProof? = null
    // a frame that goes in comes out as one
    private val frameByFrame: Boolean get() = !raw && stage == null && chain.format?.resampling == false

    val finished: Boolean get() = draining && pending == null && (raw || chain.isEnded)
    val remainingFrames: Long?
        get() = track?.takeIf { it.durationFrames > 0 }?.let { trackStart + outputFrames(it.durationFrames - it.startFrame) - mixed }

    /** Without a [format] the bits of a raw song come out as they are. */
    fun start(track: OpenTrack, format: ChainFormat?, streamStart: Long): Long {
        raw = format == null
        if (format != null) chain.configure(format)
        this.track = track
        this.streamStart = streamStart
        produced = 0
        mixed = 0
        configuredAt = 0
        fill = 0
        draining = false
        resetInput()
        if (raw) {
            dropStage()
            delay = 0
        } else {
            prepareStage(track)
            startLevel(track)
            delay = chain.latencyFrames
        }
        trackStart = delay.toLong()
        return trackStart
    }

    /** How many frames later the sound comes since the last call, as a new graph may look further ahead. */
    fun takeDelay(): Int {
        if (raw) return 0
        val added = chain.latencyFrames - delay
        delay += added
        trackStart += added
        return added
    }

    /** The next raw song at the same rate. */
    fun switchRaw(track: OpenTrack, gap: Int = 0): Long {
        this.track?.close()
        this.track = track
        resetInput()
        gapLeft = gap
        trackStart = produced + gap
        return trackStart
    }

    /** whether [next] can follow in the same stream, so that not even a filter starts over. */
    fun canSwitchTo(next: OpenTrack, format: ChainFormat): Boolean {
        val current = chain.format ?: return false
        val filter = format.policy.resampler
        return track?.rate == next.rate && pace == wanted() && current.sourceRate == format.sourceRate && current.outputRate == format.outputRate &&
            (!format.resampling || current.policy.resampler == filter) && stage?.quality.let { it == null || it == filter }
    }

    fun switchTo(track: OpenTrack, format: ChainFormat, gap: Int = 0): Long {
        songAt = stage?.takeIf { staging }?.let { it.pace.framesOf(stagedIn + gap, it.sourceRate) } ?: (chain.inputFrames + gap)
        val boundary = configuredAt + ceilDiv(songAt * format.outputRate, format.sourceRate.toLong()) + chain.latencyFrames
        chain.continueWith(format)
        this.track?.close()
        this.track = track
        resetInput()
        gapLeft = gap
        if (!staging) startLevel(track)
        trackStart = boundary
        return boundary
    }

    fun restartAfterDrain(gap: Int = 0): Long {
        val next = checkNotNull(pending)
        pending = null
        chain.configure(checkNotNull(next.format))
        configuredAt = produced
        draining = false
        track?.close()
        track = next.track
        resetInput()
        gapLeft = gap
        prepareStage(next.track)
        delay = chain.latencyFrames
        val boundary = produced + outputFrames(gap.toLong()) + delay
        startLevel(next.track)
        trackStart = boundary
        return boundary
    }

    fun endInput() {
        if (draining) return
        // what is still in the stage goes through the chain before its end
        if (staging) checkNotNull(stage).finish() else if (!raw) chain.queueEndOfStream()
        draining = true
    }

    fun fill(max: Int = BLOCK_FRAMES): Boolean {
        if (raw) return fillRaw(max)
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
            if (staging) {
                if (!repace(track)) break
                progress = true
                continue
            }
            if (draining || decoderEnded) break
            // gapless off: silence runs through the chain so tails ring out before the next track
            if (gapLeft > 0) {
                val accepted = chain.queueInput(silence, 0, minOf(gapLeft, DECODE_FRAMES))
                if (accepted == 0) break
                if (frameByFrame) proof?.silent(streamStart + trackStart - gapLeft, accepted)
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

    private fun fillRaw(max: Int): Boolean {
        val before = fill
        while (fill < max) {
            val track = track ?: break
            val count = if (gapLeft > 0) minOf(gapLeft, max - fill).also {
                out.fill(IDLE_WORD.toDouble(), fill * 2, (fill + it) * 2)
                gapLeft -= it
            } else {
                if (draining || decoderEnded || decodedOffset == decodedCount && !read(track)) break
                minOf(decodedCount - decodedOffset, max - fill).also {
                    System.arraycopy(decoded, decodedOffset * 2, out, fill * 2, it * 2)
                    decodedOffset += it
                    trackFed += it
                }
            }
            fill += count
            produced += count
        }
        return fill > before
    }

    // the same as in fill, with the sound going through the stage first
    private fun repace(track: OpenTrack): Boolean {
        val stage = checkNotNull(stage)
        if (stagedOffset == stagedCount) {
            stagedOffset = 0
            stagedCount = stage.step(staged)
        }
        if (stagedCount > 0) {
            var count = stagedCount - stagedOffset
            val before = songAt - chain.inputFrames
            if (before > 0) count = minOf(count.toLong(), before).toInt()
            else if (before == 0L) startLevel(track)
            else chain.engine.inputGain = track.level(policy()).linear
            val accepted = chain.queueInput(staged, stagedOffset, count)
            stagedOffset += accepted
            return accepted > 0
        }
        if (draining) {
            chain.queueEndOfStream()
            staging = false
            return true
        }
        if (gapLeft > 0) {
            val count = minOf(gapLeft, DECODE_FRAMES)
            stage.push(silence, count)
            stagedIn += count
            gapLeft -= count
            return true
        }
        if (decoderEnded || !read(track)) return false
        stage.push(decoded, decodedCount)
        stagedIn += decodedCount
        trackFed += decodedCount
        decodedOffset = decodedCount
        return true
    }

    private fun prepareStage(track: OpenTrack) {
        val pace = wanted()
        if (pace == Pace.NONE) return dropStage()
        val filter = checkNotNull(chain.format).policy.resampler
        val kept = stage?.takeIf { it.sourceRate == track.rate && it.pace == pace && it.quality.let { used -> used == null || used == filter } }
        clearStage()
        if (kept != null) kept.reset() else stage = PaceStage(track.rate, pace, filter).also { staged = DoubleArray(it.stepFrames * 2) }
        staging = true
    }

    private fun dropStage() {
        clearStage()
        stage = null
    }

    private fun clearStage() {
        staging = false
        stagedCount = 0
        stagedOffset = 0
        stagedIn = 0
        songAt = 0
    }

    fun outputFrames(sourceFrames: Long): Long {
        if (raw) return sourceFrames
        val format = chain.format ?: return 0
        val frames = stage?.let { it.pace.framesOf(sourceFrames, it.sourceRate) } ?: sourceFrames
        return ceilDiv(frames * format.outputRate, format.sourceRate.toLong())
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
        raw = false
        fill = 0
        draining = false
        tap = null
        proof = null
        resetInput()
    }

    private fun read(track: OpenTrack): Boolean {
        val count = try {
            track.read(decoded, DECODE_FRAMES)
        } catch (e: Exception) {
            failure = e
            -1
        }
        // the song goes on, but its next sound is not decoded yet
        val starving = count == 0
        watch.waiting = if (starving) track else null
        if (starving) return false
        if (count < 0) {
            decoderEnded = true
            return false
        }
        if (!raw) tap?.observe(decoded, count, (track.startFrame + trackFed) * 1_000_000L / track.rate)
        if (frameByFrame) proof?.decoded(decoded, count, streamStart + trackStart + trackFed)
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
        watch.waiting = null
        trackFed = 0
        failure = null
    }

    private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b
}
