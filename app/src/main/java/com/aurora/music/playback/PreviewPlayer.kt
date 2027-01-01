package com.aurora.music.playback

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.aurora.music.data.AppContainer
import com.aurora.music.data.PreviewOutput
import com.aurora.music.data.PreviewWindow
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.math.abs

/** Plays song previews on a player of their own. */
@OptIn(UnstableApi::class)
class PreviewPlayer(private val context: Context, private val container: AppContainer) : PreviewOutput {
    private val audio = context.getSystemService(AudioManager::class.java)

    override suspend fun play(song: Song, startMs: suspend (Long) -> Long, onPlaying: (Long) -> Unit) = withContext(Dispatchers.Main.immediate) {
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(context, sideRenderers(context)).setMediaSourceFactory(sideSources(context, container))
            .setAudioAttributes(attributes, false).setHandleAudioBecomingNoisy(true).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes.audioAttributesV21.audioAttributes)
            .setOnAudioFocusChangeListener { if (it < 0) player.pause() }.build()
        try {
            player.volume = 0f
            val listed = song.durationSec * 1000L
            // the stream opens while the lyrics are looked up
            player.setMediaItem(songMediaItem(song, container.repository), listed * 2 / 5)
            player.prepare()
            if (listed > 0) player.seekTo(startMs(listed))
            withTimeout(LOAD_MS) { player.ready() }
            val length = player.duration.takeIf { it > 0 } ?: listed
            if (length <= 0) error("A stream without an end has no preview.")
            // the stream can be another length than the library said
            val wanted = startMs(length)
            val start = player.currentPosition.takeIf { abs(it - wanted) < 500 } ?: wanted.also { player.seekTo(it) }
            val end = minOf(start + PreviewWindow.LENGTH_MS, length)
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return@withContext
            player.play()
            withTimeout(LOAD_MS) { while (player.playWhenReady && (!player.isPlaying || player.currentPosition <= start)) { player.check(); delay(20) } }
            onPlaying(end - player.currentPosition)
            var stalled = 0
            // headphones pulled out, a call or another app's sound ends it
            while (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.currentPosition < end) {
                player.check()
                stalled = if (player.isPlaying) 0 else stalled + 1
                if (stalled * STEP_MS > LOAD_MS) error("The preview stopped loading.")
                val left = (end - player.currentPosition).toFloat() / FADE_OUT_MS
                player.volume = minOf(1f, left.coerceAtLeast(0f), player.volume + STEP_MS.toFloat() / FADE_IN_MS)
                delay(STEP_MS)
            }
        } finally {
            withContext(NonCancellable) {
                val from = player.volume
                if (player.isPlaying) for (step in 4 downTo 0) { player.volume = from * step / 5; delay(20) }
                player.release()
                audio.abandonAudioFocusRequest(focus)
            }
        }
    }

    private fun ExoPlayer.check() { playerError?.let { throw it } }

    private suspend fun ExoPlayer.ready() { while (playbackState != Player.STATE_READY) { check(); delay(20) } }

    private companion object {
        const val LOAD_MS = 20_000L
        const val STEP_MS = 25L
        const val FADE_IN_MS = 400
        const val FADE_OUT_MS = 800
    }
}
