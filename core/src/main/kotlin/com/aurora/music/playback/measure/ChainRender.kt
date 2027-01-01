package com.aurora.music.playback.measure

import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.PrecisionBlockProcessor
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.chain.DspChainReport
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.applySettings
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.SamplePrecision

/** The chain gave no sign of life for too long. */
class ChainStalled(message: String) : IllegalStateException(message)

/** plays stereo samples through the same chain as the players, up to the point where they become pcm. */
class ChainRender(private val settings: DspChainSettings, private val sourceRate: Int, private val outputRate: Int = sourceRate,
    private val impulse: ImpulseResponse? = null, private val policy: OutputRatePolicy = OutputRatePolicy(),
    private val encoding: PcmEncoding = PcmEncoding.FLOAT_64_LE, private val sourcePrecision: SamplePrecision = SamplePrecision.FLOAT_64,
    private val prepare: PrecisionBlockProcessor.() -> Unit = {}, private val alive: () -> Unit = {}, private val stallSeconds: Double = 60.0) {
    private var chain: DspChain? = null
    val latencyFrames: Int get() = report?.latencyFrames ?: 0
    val bitExact: Boolean get() = report?.bitExact == true
    var report: DspChainReport? = null; private set
    /** the reverb is on and heard. */
    val reverbActive: Boolean get() = chain?.engine?.reverbActive == true
    /** a measured room is wanted, but the modelled one plays. */
    val measuredRoomMissing: Boolean get() = chain?.engine?.let { engine ->
        engine.reverbSettings.let { it.enabled && it.concertPrefs.enabled && it.concertPrefs.roomImpulse != null } && !engine.measuredRoomLoaded } == true
    /** how many frames of the input the last run has taken so far. */
    @Volatile var position = 0; private set
    /** how much of the sound the chain keeps back while it plays. */
    var heldSeconds = 0.0; private set
    /** what a second of sound took to work out in the last run. */
    var load = 0.0; private set

    fun needsQuantization(gain: Double): Boolean = chain?.needsQuantization(gain) == true

    /** builds the chain and waits until all of it plays. */
    fun open(): DspChain {
        chain?.let { return it }
        val chain = DspChain()
        chain.engine.prepare()
        chain.engine.applySettings(settings)
        impulse?.let { chain.engine.setImpulse(it, settings.audio.dspConvMakeupDb) }
        chain.configure(ChainFormat(sourceRate, outputRate, encoding, sourcePrecision, policy))
        val deadline = deadline()
        while (chain.engine.preparationState == ConvolutionPreparationState.PREPARING || chain.engine.measuredRoomPreparing) {
            alive(); if (System.nanoTime() >= deadline) throw ChainStalled("The chain is never ready"); Thread.sleep(1)
        }
        check(chain.engine.preparationState != ConvolutionPreparationState.FAILED) { chain.engine.preparationFailure ?: "" }
        this.chain = chain
        return chain
    }

    /** every run starts from silence. Without [tail] it ends with the input. */
    fun render(input: DoubleArray, inputBlock: Int = 256, outputBlock: Int = 1024, tail: Boolean = true): DoubleArray {
        val used = chain != null
        val chain = open()
        if (used) chain.flush()
        var deadline = deadline()
        val frames = input.size / 2
        var output = DoubleArray(((frames.toLong() * outputRate / sourceRate).toInt() + 8_192) * 2); var size = 0
        val part = DoubleArray(outputBlock * 2)
        position = 0
        var held = Double.MAX_VALUE
        fun drain() {
            while (true) {
                val count = chain.readOutput(part, 0, outputBlock)
                if (count == 0) return
                if (size + count * 2 > output.size) output = output.copyOf(output.size * 2)
                part.copyInto(output, size, 0, count * 2); size += count * 2
                deadline = deadline()
            }
        }
        val started = System.nanoTime()
        while (position < frames) {
            alive()
            val taken = chain.queueInput(input, position, minOf(inputBlock, frames - position))
            position += taken
            if (taken > 0) deadline = deadline()
            drain()
            if (position > frames / 2) held = minOf(held, position / sourceRate.toDouble() - size / 2 / outputRate.toDouble())
            if (System.nanoTime() >= deadline) throw ChainStalled("The chain takes no more input")
        }
        if (frames > 0) { load = (System.nanoTime() - started) / 1e9 / (frames / sourceRate.toDouble()); heldSeconds = held.coerceAtLeast(0.0) }
        report = chain.report()
        chain.queueEndOfStream(tail)
        while (!chain.isEnded) { alive(); drain(); if (System.nanoTime() >= deadline) throw ChainStalled("The chain never ends") }
        return output.copyOf(size)
    }

    // only standing still counts, a slow device may take as long as it needs
    private fun deadline() = System.nanoTime() + (stallSeconds * 1e9).toLong()
}
