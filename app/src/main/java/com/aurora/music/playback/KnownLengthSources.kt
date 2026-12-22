package com.aurora.music.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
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
        val seconds = mediaItem.mediaMetadata.extras?.getInt("aurora.durationSec") ?: 0
        if (seconds <= 0) return plain.createMediaSource(mediaItem)
        return DefaultMediaSourceFactory(data, KnownLengthExtractors(extractors, seconds * C.MICROS_PER_SECOND)).apply {
            drm?.let(::setDrmSessionManagerProvider)
            errors?.let(::setLoadErrorHandlingPolicy)
        }.createMediaSource(mediaItem)
    }

    override fun getSupportedTypes(): IntArray = plain.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = apply { drm = provider; plain.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = apply { errors = policy; plain.setLoadErrorHandlingPolicy(policy) }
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
