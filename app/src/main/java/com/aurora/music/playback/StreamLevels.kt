package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.GainTags

internal val MediaItem.gainTags: GainTags? get() = mediaMetadata.extras?.let {
    GainTags.of(it.getFloat("rgTrack", 0f), it.getFloat("rgAlbum", 0f), it.getFloat("rgTrackPeak", 0f), it.getFloat("rgAlbumPeak", 0f))
}?.takeIf { it.known }

/** Which song the audio of a deck belongs to, by the time it is rendered at. Lives on the playback thread. */
class StreamLevels(private val policy: () -> GainPolicy) {
    private class Stream(val startUs: Long, val song: Long?, val tags: () -> GainTags?)
    private val streams = ArrayDeque<Stream>()
    private class Cached(val policy: GainPolicy, val tags: GainTags?, val rise: Double, val surround: Boolean, val gain: Double)
    private var cached: Cached? = null

    /** One number for each time a song comes up in the queue, which a seek within it keeps. Of what [at] found last. */
    var song: Long? = null
        private set

    /** The song whose sound went out last, as the sink says. */
    var heard: Long? = null
    /** Another song than [heard] was skipped to, and its sound may take a while. */
    var onSkip: () -> Unit = {}

    fun start(startUs: Long, song: Long? = null, tags: () -> GainTags?) {
        if (song != heard) onSkip()
        streams.clear(); add(startUs, song, tags)
    }
    fun add(startUs: Long, song: Long? = null, tags: () -> GainTags?) {
        streams.addLast(Stream(startUs, song, tags))
        while (streams.size > MAX_STREAMS) streams.removeFirst()
    }

    /** null when nobody announced a song there. */
    fun at(timeUs: Long): GainTags? {
        if (timeUs != C.TIME_UNSET) while (streams.size > 1 && streams[1].startUs <= timeUs + SLACK_US) streams.removeFirst()
        val stream = if (timeUs == C.TIME_UNSET) streams.lastOrNull() else streams.firstOrNull()
        song = stream?.song
        return stream?.tags?.invoke()
    }

    fun gain(tags: GainTags?, rise: Double = 1.0, surround: Boolean = false): Double {
        val policy = policy()
        cached?.let { if (it.policy == policy && it.tags == tags && it.rise == rise && it.surround == surround) return it.gain }
        return policy.level(tags, rise, surround).linear.also { cached = Cached(policy, tags, rise, surround, it) }
    }

    private companion object {
        const val MAX_STREAMS = 16
        // rounding of the timestamps, far shorter than any song
        const val SLACK_US = 20_000L
    }
}

/** Tells [levels] which song each stream of [renderer] is, whatever kind of decoder it is. */
@UnstableApi
class LevelRenderer(private val renderer: Renderer, private val levels: StreamLevels) : Renderer {
    @Volatile private var timeline: Timeline = Timeline.EMPTY

    private fun tags(id: MediaSource.MediaPeriodId): () -> GainTags? = {
        val timeline = timeline
        val index = timeline.getIndexOfPeriod(id.periodUid)
        if (index == C.INDEX_UNSET) null
        else timeline.getWindow(timeline.getPeriod(index, Timeline.Period()).windowIndex, Timeline.Window()).mediaItem.gainTags
    }

    override fun enable(configuration: RendererConfiguration, formats: Array<Format>, stream: SampleStream, positionUs: Long, joining: Boolean,
        mayRenderStartOfStream: Boolean, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        levels.start(startPositionUs, mediaPeriodId.windowSequenceNumber, tags(mediaPeriodId))
        renderer.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }
    override fun replaceStream(formats: Array<Format>, stream: SampleStream, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        levels.add(startPositionUs, mediaPeriodId.windowSequenceNumber, tags(mediaPeriodId))
        renderer.replaceStream(formats, stream, startPositionUs, offsetUs, mediaPeriodId)
    }
    override fun setTimeline(timeline: Timeline) { this.timeline = timeline; renderer.setTimeline(timeline) }

    override fun getName() = renderer.name
    override fun getTrackType() = renderer.trackType
    override fun getCapabilities() = renderer.capabilities
    override fun init(index: Int, playerId: PlayerId, clock: Clock) = renderer.init(index, playerId, clock)
    override fun getMediaClock() = renderer.mediaClock
    override fun getState() = renderer.state
    override fun start() = renderer.start()
    override fun getStream() = renderer.stream
    override fun hasReadStreamToEnd() = renderer.hasReadStreamToEnd()
    override fun getReadingPositionUs() = renderer.readingPositionUs
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) = renderer.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
    override fun setCurrentStreamFinal() = renderer.setCurrentStreamFinal()
    override fun isCurrentStreamFinal() = renderer.isCurrentStreamFinal
    override fun maybeThrowStreamError() = renderer.maybeThrowStreamError()
    override fun resetPosition(positionUs: Long) = renderer.resetPosition(positionUs)
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) = renderer.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    override fun enableMayRenderStartOfStream() = renderer.enableMayRenderStartOfStream()
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = renderer.render(positionUs, elapsedRealtimeUs)
    override fun isReady() = renderer.isReady
    override fun isEnded() = renderer.isEnded
    override fun stop() = renderer.stop()
    override fun disable() = renderer.disable()
    override fun reset() = renderer.reset()
    override fun release() = renderer.release()
    override fun handleMessage(messageType: Int, message: Any?) = renderer.handleMessage(messageType, message)

    companion object {
        fun install(out: MutableList<Renderer>, levels: StreamLevels) {
            for (i in out.indices) if (out[i].trackType == C.TRACK_TYPE_AUDIO) out[i] = LevelRenderer(out[i], levels)
        }
    }
}
