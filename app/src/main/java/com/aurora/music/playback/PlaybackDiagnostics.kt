package com.aurora.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.aurora.music.diagnostics.DiagnosticArea
import com.aurora.music.diagnostics.DiagnosticLevel
import com.aurora.music.diagnostics.Diagnostics
import com.aurora.music.diagnostics.PrivateText
import java.io.IOException

/** Tells a running diagnostic what one of the players does. [deck] says which one, since a crossfade needs two. */
@OptIn(UnstableApi::class)
internal class PlaybackDiagnostics(private val deck: String) : AnalyticsListener {
    private fun playback(level: DiagnosticLevel = DiagnosticLevel.INFO, text: () -> String) = Diagnostics.note(DiagnosticArea.PLAYBACK, level) { "$deck: ${text()}" }
    private fun audio(level: DiagnosticLevel = DiagnosticLevel.INFO, text: () -> String) = Diagnostics.note(DiagnosticArea.AUDIO, level) { "$deck: ${text()}" }

    override fun onMediaItemTransition(eventTime: EventTime, mediaItem: MediaItem?, reason: Int) = playback {
        "${mediaItem.told()} (${when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "the one before ended"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeated"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "skipped to"
            else -> "the queue changed"
        }})"
    }

    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) = playback {
        when (state) {
            Player.STATE_IDLE -> "idle"
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> "ready"
            else -> "at the end of the queue"
        } + " at ${eventTime.currentPlaybackPositionMs} ms, ${eventTime.totalBufferedDurationMs} ms buffered"
    }

    override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) = playback {
        (if (playWhenReady) "play" else "pause") + when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> " (another app took the sound)"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> " (headphones came off)"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> " (from outside)"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> " (the song ended)"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> " (held back too long)"
            else -> ""
        }
    }

    override fun onPlaybackSuppressionReasonChanged(eventTime: EventTime, reason: Int) = playback {
        if (reason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "no longer held back" else "held back by the system (reason $reason)"
    }

    override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) = playback { if (isPlaying) "sounds" else "silent" }

    override fun onPositionDiscontinuity(eventTime: EventTime, old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_INTERNAL)
            playback { "moved from ${old.mediaItemIndex}:${old.positionMs} ms to ${new.mediaItemIndex}:${new.positionMs} ms" }
    }

    override fun onPlaybackParametersChanged(eventTime: EventTime, parameters: PlaybackParameters) =
        playback { "speed ${parameters.speed}, pitch ${parameters.pitch}" }

    override fun onRepeatModeChanged(eventTime: EventTime, repeatMode: Int) = playback { "repeat ${listOf("off", "one", "all").getOrElse(repeatMode) { "$repeatMode" }}" }

    override fun onShuffleModeChanged(eventTime: EventTime, shuffleModeEnabled: Boolean) = playback { "shuffle ${if (shuffleModeEnabled) "on" else "off"}" }

    override fun onPlayerError(eventTime: EventTime, error: PlaybackException) {
        Diagnostics.write(DiagnosticArea.PLAYBACK, DiagnosticLevel.ERROR, "$deck: stopped with ${error.errorCodeName} at ${eventTime.currentPlaybackPositionMs} ms", error)
    }

    override fun onLoadStarted(eventTime: EventTime, info: LoadEventInfo, data: MediaLoadData) =
        playback { "load ${address(info)} from ${info.dataSpec.position}" }

    override fun onLoadCompleted(eventTime: EventTime, info: LoadEventInfo, data: MediaLoadData) =
        playback { "loaded ${info.bytesLoaded / 1024} KB in ${info.loadDurationMs} ms" }

    override fun onLoadError(eventTime: EventTime, info: LoadEventInfo, data: MediaLoadData, error: IOException, wasCanceled: Boolean) = playback(DiagnosticLevel.WARN) {
        val status = generateSequence<Throwable>(error) { it.cause }.take(8).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        "load ${address(info)} failed after ${info.bytesLoaded / 1024} KB and ${info.loadDurationMs} ms: ${status?.let { "HTTP $it, " }.orEmpty()}$error"
    }

    override fun onAudioDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        audio { "decoder $decoderName, ready in $initializationDurationMs ms" }

    override fun onAudioInputFormatChanged(eventTime: EventTime, format: Format, evaluation: DecoderReuseEvaluation?) = audio {
        "source ${format.sampleMimeType}, ${format.sampleRate} Hz, ${format.channelCount} channels, ${if (format.bitrate > 0) "${format.bitrate / 1000} kbps" else "bitrate unknown"}"
    }

    override fun onAudioTrackInitialized(eventTime: EventTime, config: AudioSink.AudioTrackConfig) = audio {
        "output opened at ${config.sampleRate} Hz, encoding ${config.encoding}, buffer ${config.bufferSize} bytes${if (config.offload) ", offloaded" else ""}"
    }

    override fun onAudioTrackReleased(eventTime: EventTime, config: AudioSink.AudioTrackConfig) = audio { "output closed" }

    override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        audio(DiagnosticLevel.WARN) { "the output ran dry, last fed $elapsedSinceLastFeedMs ms ago, its buffer holds $bufferSizeMs ms" }

    override fun onAudioSinkError(eventTime: EventTime, error: Exception) = Diagnostics.write(DiagnosticArea.AUDIO, DiagnosticLevel.ERROR, "$deck: output error", error)

    override fun onAudioCodecError(eventTime: EventTime, error: Exception) = Diagnostics.write(DiagnosticArea.AUDIO, DiagnosticLevel.ERROR, "$deck: decoder error", error)

    override fun onAudioAttributesChanged(eventTime: EventTime, attributes: AudioAttributes) = audio { "plays as usage ${attributes.usage}" }

    override fun onAudioSessionIdChanged(eventTime: EventTime, audioSessionId: Int) = audio { "audio session $audioSessionId" }

    // the host and what kind of address it is, or only where a file comes from
    private fun address(info: LoadEventInfo) = PrivateText.address(info.uri.toString())
}

internal fun MediaItem?.told(): String {
    if (this == null) return "nothing"
    val scheme = localConfiguration?.uri?.scheme ?: "unknown source"
    return Diagnostics.song(mediaId, mediaMetadata.title?.toString(), mediaMetadata.artist?.toString()) + " from $scheme"
}
