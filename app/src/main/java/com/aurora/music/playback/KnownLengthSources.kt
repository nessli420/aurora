package com.aurora.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.BundledExtractorsAdapter
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput

/**
 * A server that converts a song while sending it can't say how long the result is. Media3 takes a stream without a
 * length for a live one: no seek bar, no crossfade, and a dropped connection starts the song over from the beginning.
 * The library does know the song's length, so it is filled in here. A dropped read then goes on where it stopped, and
 * a seek reads from the start up to its target.
 */
@UnstableApi
class KnownLengthSources(private val data: DataSource.Factory, private val extractors: ExtractorsFactory) : MediaSource.Factory {
    private val plain = DefaultMediaSourceFactory(data, extractors)
    private var drm: DrmSessionManagerProvider? = null
    private var errors: LoadErrorHandlingPolicy? = null

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val file = checkNotNull(mediaItem.localConfiguration)
        if (Util.inferContentTypeForUriAndMimeType(file.uri, file.mimeType) != C.CONTENT_TYPE_OTHER) return plain.createMediaSource(mediaItem)
        val seconds = mediaItem.mediaMetadata.extras?.getInt("aurora.durationSec") ?: 0
        val known = if (seconds > 0) KnownLengthExtractors(extractors, seconds * C.MICROS_PER_SECOND) else extractors
        // the default factory makes the same source and the same clip, but takes no extractor that counts
        val source = ProgressiveMediaSource.Factory(data, ProgressiveMediaExtractor.Factory { CountedExtractor(BundledExtractorsAdapter(known)) }).apply {
            drm?.let(::setDrmSessionManagerProvider)
            errors?.let(::setLoadErrorHandlingPolicy)
        }.createMediaSource(mediaItem)
        val clip = mediaItem.clippingConfiguration
        return if (clip == MediaItem.ClippingConfiguration.UNSET) source else ClippingMediaSource(source, clip.startPositionUs, clip.endPositionUs,
            !clip.startsAtKeyFrame, clip.relativeToLiveWindow, clip.relativeToDefaultPosition)
    }

    override fun getSupportedTypes(): IntArray = plain.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = apply { drm = provider; plain.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = apply { errors = policy; plain.setLoadErrorHandlingPolicy(policy) }
}

/**
 * Media3 asks whether there is room for more after each mebibyte that it has read. Silence in a lossless file unpacks to
 * a thousand times its size, so half an hour of it would be in memory before the first question. Here what comes out counts too.
 */
@UnstableApi
internal class CountedExtractor(private val inner: ProgressiveMediaExtractor) : ProgressiveMediaExtractor by inner {
    private var queued = 0L
    private var queuedBefore = 0L
    private var openedAt = 0L
    // the loader looks once after each read, and once more for the place to go on from, which has to be the real one
    private var looking = false

    override fun init(reader: DataReader, uri: Uri, headers: Map<String, List<String>>, position: Long, length: Long, output: ExtractorOutput) =
        inner.init(reader, uri, headers, position, length, opened(position, output))

    internal fun opened(position: Long, output: ExtractorOutput): ExtractorOutput {
        openedAt = position
        queuedBefore = queued
        looking = false
        return object : ExtractorOutput by output {
            override fun track(id: Int, type: Int): TrackOutput = Counted(output.track(id, type))
        }
    }

    override fun read(position: PositionHolder): Int = inner.read(position).also { looking = true }

    override fun getCurrentInputPosition(): Long {
        val at = inner.currentInputPosition
        if (!looking || at == C.INDEX_UNSET.toLong()) return at
        looking = false
        return maxOf(at, openedAt + queued - queuedBefore)
    }

    private inner class Counted(output: TrackOutput) : ForwardingTrackOutput(output) {
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            queued += size
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }
}

@UnstableApi
private class KnownLengthExtractors(private val inner: ExtractorsFactory, private val durationUs: Long) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = wrap(inner.createExtractors())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(inner.createExtractors(uri, responseHeaders))

    private fun wrap(all: Array<Extractor>) = Array<Extractor>(all.size) { KnownLengthExtractor(all[it], durationUs) }
}

@UnstableApi
internal class KnownLengthExtractor(private val inner: Extractor, private val durationUs: Long) : Extractor {
    private var output: ExtractorOutput? = null
    private var filledIn = false
    private var newestUs = -1L
    private var spacingUs = 0L

    override fun sniff(input: ExtractorInput) = inner.sniff(input)
    override fun getSniffFailureDetails() = inner.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
    // raw aac counts from the time it is told, which here is the start of the song and not the target
    override fun seek(position: Long, timeUs: Long) = inner.seek(position, if (filledIn && position == 0L) 0L else timeUs)
    override fun release() = inner.release()

    override fun init(output: ExtractorOutput) {
        this.output = output
        inner.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = Newest(output.track(id, type))
            override fun endTracks() = output.endTracks()
            override fun seekMap(seekMap: SeekMap) {
                filledIn = !seekMap.isSeekable
                output.seekMap(if (filledIn) FromTheStart(seekMap.durationUs.takeIf { it != C.TIME_UNSET } ?: durationUs) else seekMap)
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val result = inner.read(input, seekPosition)
        // the library's length is in whole seconds: too long holds the finished song in silence, too short cuts it off
        if (result == Extractor.RESULT_END_OF_INPUT && filledIn && newestUs > 0) output?.seekMap(FromTheStart(newestUs + spacingUs))
        return result
    }

    private inner class Newest(output: TrackOutput) : ForwardingTrackOutput(output) {
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            if (timeUs > newestUs) {
                if (newestUs >= 0) spacingUs = (timeUs - newestUs).coerceAtMost(MAX_SPACING_US)
                newestUs = timeUs
            }
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }

    // every extractor can read again from the first byte; the player drops what comes before the target
    private class FromTheStart(private val durationUs: Long) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = durationUs
        override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint.START)
    }

    private companion object { const val MAX_SPACING_US = 100_000L }
}
