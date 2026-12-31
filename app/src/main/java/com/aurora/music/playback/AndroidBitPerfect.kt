package com.aurora.music.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

/** Android's one preferred mixer. Whoever asked last owns it, and only the owner gives it back. */
class BitPerfectMixer(context: Context) {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var owner: Any? = null
    private var held: AudioDeviceInfo? = null

    fun formats(device: AudioDeviceInfo?): List<MixerFormat> =
        if (device == null || Build.VERSION.SDK_INT < 34) emptyList() else attributes(device).map { format(it) }

    @RequiresApi(34)
    private fun attributes(device: AudioDeviceInfo) = runCatching { manager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
        .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }

    @RequiresApi(34)
    private fun format(it: AudioMixerAttributes) = MixerFormat(it.format.sampleRate, it.format.encoding, it.format.channelMask)

    @Synchronized fun prefer(by: Any, device: AudioDeviceInfo, wanted: MixerFormat): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        drop()
        val attribute = attributes(device).firstOrNull { format(it) == wanted } ?: return false
        val accepted = runCatching { manager.setPreferredMixerAttributes(ExpectedOutput.mediaAttributes, device, attribute) }.getOrDefault(false)
        if (accepted) { owner = by; held = device }
        return accepted
    }

    @Synchronized fun clear(by: Any) { if (owner === by) drop() }

    @Synchronized fun clearAll() = drop()

    private fun drop() {
        val device = held
        owner = null
        held = null
        if (device != null && Build.VERSION.SDK_INT >= 34) runCatching { manager.clearPreferredMixerAttributes(ExpectedOutput.mediaAttributes, device) }
    }

    companion object {
        fun offered(context: Context, device: AudioDeviceInfo?): Boolean = BitPerfectMixer(context).formats(device).isNotEmpty()
    }
}

class AndroidBitPerfectOutput(private val context: Context, private val mixer: BitPerfectMixer, private val preferredId: () -> Int,
    private val opened: (AudioTrack) -> Unit) : BitPerfectOutput {
    override fun choose(rate: Int, channels: Int, fileEncoding: Int): MixerChoice =
        BitPerfectMixerChoice.forFile(mixer.formats(ExpectedOutput.device(context, preferredId())), rate, channels, fileEncoding)

    override fun open(format: MixerFormat): BitPerfectTrack {
        val device = checkNotNull(ExpectedOutput.device(context, preferredId()))
        check(mixer.prefer(this, device, format)) { "Android did not accept the bit-perfect mixer" }
        val frame = BitPerfectMixerChoice.integerBits(format.encoding) / 8 * Integer.bitCount(format.channelMask)
        val least = AudioTrack.getMinBufferSize(format.sampleRate, format.channelMask, format.encoding)
        check(least > 0) { "Android has no buffer for this format" }
        val bytes = (maxOf(least * 2, format.sampleRate / 4 * frame) + frame - 1) / frame * frame
        val track = AudioTrack.Builder().setAudioAttributes(ExpectedOutput.mediaAttributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(format.sampleRate).setEncoding(format.encoding)
                .setChannelMask(format.channelMask).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(bytes).build()
        if (track.state != AudioTrack.STATE_INITIALIZED) { track.release(); error("Android did not open the track") }
        // with automatic output the track has to follow the system's choice
        if (device.id == preferredId()) track.setPreferredDevice(device)
        opened(track)
        return OpenTrack(track, bytes)
    }

    override fun leave() = mixer.clear(this)

    private class OpenTrack(private val track: AudioTrack, override val bufferBytes: Int) : BitPerfectTrack {
        private val stamp = AudioTimestamp()
        private var stamped = false
        private var askedAt = 0L
        private var startedAt = 0L
        private var last = 0L
        override val underruns: Int get() = track.underrunCount

        override fun write(data: ByteBuffer): Int = track.write(data, data.remaining(), AudioTrack.WRITE_NON_BLOCKING)

        override fun play() { startedAt = System.nanoTime(); stamped = false; askedAt = 0; track.play() }
        override fun pause() { playedFrames(); startedAt = 0; track.pause() }
        override fun stop() = track.stop()
        override fun mute(muted: Boolean) { track.setVolume(if (muted) 0f else 1f) }

        override fun playedFrames(): Long {
            if (startedAt == 0L) return last
            val now = System.nanoTime()
            if (now - askedAt > ASK_NANOS) {
                askedAt = now
                // the first ones after a pause still describe the time before it
                if (track.getTimestamp(stamp) && stamp.framePosition > 0 && stamp.nanoTime >= startedAt) stamped = true
            }
            if (stamped) last = stamp.framePosition + (now - stamp.nanoTime).coerceIn(0, SECOND) / 1_000 * track.sampleRate / 1_000_000
            else if (now - startedAt > SECOND) last = track.playbackHeadPosition.toLong() and 0xffffffffL
            return last
        }

        override fun release() { runCatching { track.pause(); track.flush() }; track.release() }
    }

    private companion object {
        const val ASK_NANOS = 100_000_000L
        const val SECOND = 1_000_000_000L
    }
}
