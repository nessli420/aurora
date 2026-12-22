package com.aurora.music.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Two silent songs with different sample rates through a real player and AudioTrack. */
class GaplessFormatChangeDeviceTest {
    private val target: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun theTimeOfTheSecondSongRunsFromItsStart() {
        val songs = listOf(44_100, 48_000).map { rate -> File(target.cacheDir, "format-change-$rate.wav").apply { writeBytes(silence(rate)) } }
        val thread = HandlerThread("format-change").apply { start() }
        val handler = Handler(thread.looper)
        val done = CountDownLatch(1)
        var player: ExoPlayer? = null
        var failure: PlaybackException? = null
        var startedAt = 0L
        var tookMs = 0L
        try {
            handler.post {
                val factory = object : DefaultRenderersFactory(target) {
                    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener,
                        out: ArrayList<Renderer>) {
                        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
                        GaplessAudioRenderer.install(out, context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink)
                    }
                    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                        GaplessAudioSink(DefaultAudioSink.Builder(context).build(), { 0 })
                }
                player = ExoPlayer.Builder(target, factory).setLooper(thread.looper)
                    .setAudioAttributes(AudioAttributes.DEFAULT, false).build().apply {
                        addListener(object : Player.Listener {
                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                if (isPlaying && startedAt == 0L) { startedAt = SystemClock.elapsedRealtime(); watch() }
                            }
                            private fun watch() {
                                if (currentMediaItemIndex == 0 || currentPosition < 1_000) { handler.postDelayed(::watch, 20); return }
                                tookMs = SystemClock.elapsedRealtime() - startedAt
                                done.countDown()
                            }
                            override fun onPlayerError(error: PlaybackException) { failure = error; done.countDown() }
                        })
                        setMediaItems(songs.map { MediaItem.fromUri(Uri.fromFile(it)) })
                        prepare()
                        play()
                    }
            }
            assertTrue("playback timed out", done.await(60, TimeUnit.SECONDS))
            failure?.let { throw AssertionError("playback failed", it) }
            // the shown time used to stand still for the length of the first song
            assertTrue("one second of the second song after $tookMs ms", tookMs < (SECONDS + 1) * 1_000 + 2_500)
        } finally {
            handler.post { player?.release() }
            thread.quitSafely()
            songs.forEach(File::delete)
        }
    }

    private fun silence(rate: Int): ByteArray {
        val bytes = rate * 4 * SECONDS
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(2); putInt(rate); putInt(rate * 4); putShort(4); putShort(16)
            put("data".toByteArray()); putInt(bytes)
        }.array()
    }

    private companion object { const val SECONDS = 5 }
}
