package com.aurora.music.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** Last app processor: samples after convolution, before Media3 speed/silence and player gain. */
@UnstableApi
class LevelMeterAudioProcessor(private val meter: PcmLevelMeter) : BaseAudioProcessor() {
    // another format was announced, and sound of the old one may still come
    private var changing = false

    /** A song starts with the next buffer of the sink, which comes out of the stages before this one [delayFrames] later. */
    fun songStarts(delayFrames: Int) = meter.songStarts(delayFrames.toLong(), withFormat = changing)

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        changing = true
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2)
            inputAudioFormat else AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Media3 drains the pipeline with its shared EMPTY_BUFFER; do not copy it into itself.
        if (!inputBuffer.hasRemaining()) return
        meter.observe(inputBuffer, inputBuffer.position(), inputBuffer.limit())
        val output = replaceOutputBuffer(inputBuffer.remaining())
        output.put(inputBuffer).flip()
    }

    override fun onFlush() {
        // configure() can negotiate the next track while old-format audio is still draining.
        // BaseAudioProcessor activates inputAudioFormat immediately before this callback.
        changing = false
        meter.configure(inputAudioFormat.encoding, inputAudioFormat.channelCount, inputAudioFormat.sampleRate)
    }
    override fun onReset() { meter.reset() }
}
