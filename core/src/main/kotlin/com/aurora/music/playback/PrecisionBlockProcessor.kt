package com.aurora.music.playback

import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackCodec
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AUDIO_TIME_UNSET
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.PrecisionDspCoeffBuilder
import com.aurora.music.playback.engine.PrecisionDspCoefficients
import com.aurora.music.playback.engine.PrecisionEffectsKernel
import com.aurora.music.playback.engine.ProductionRackProcessor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** binary64 pipeline; accepted input is copied, output is take-once, eos drains the graph and the reverb tail. */
class PrecisionBlockProcessor {
    @Volatile var enabled: Boolean = false
        set(value) {
            val played = field
            if (needsGraph(enabled = value)) takeOver(effectsControl.get(), played)
            field = value
            // a configure in the meantime may have missed it
            if (needsGraph()) takeOver(effectsControl.get(), value)
            notifyRack()
        }
    @Volatile var convolutionEnabled: Boolean = false
        set(value) {
            field = value
            if (needsGraph()) takeOver(effectsControl.get(), enabled)
            notifyRack()
        }
    /** Pinned to the output, it runs in front of the equalizer or the rack whatever they are set to. */
    @Volatile var correction: HeadphoneCorrection? = null
        set(value) {
            if (field == value) return
            field = value
            if (needsGraph()) takeOver(effectsControl.get(), enabled)
            notifyRack()
        }
    /** the correction the samples go through now, null without one. */
    val correctionDescription: String? get() = if (rackManaged) rackProcessor.correction else null
    @Volatile var processingActive: Boolean = false
        private set
    @Volatile var convolutionProcessingActive: Boolean = false
        private set
    @Volatile private var makeupDb = 0f
    @Volatile private var rackRequested: ProcessingRack? = null
    @Volatile private var rackEverRequested = false
    @Volatile private var rackManaged = false
    private val rackProcessor = ProductionRackProcessor()
    private val reverb = com.aurora.music.playback.engine.ReverbKernel(concertCapable = true)
    private val room = com.aurora.music.playback.engine.ReverbRingOut(reverb)
    var reverbSettings: com.aurora.music.data.ReverbPrefs
        get() = reverb.settings
        set(value) { reverb.settings = value; requestMeasuredRoom() }
    private val roomLock = Any()
    // the room to play and the one that plays, with their rates
    private var measuredFor: Pair<ImpulseResponse, Int>? = null
    private var measuredNow: Pair<ImpulseResponse, Int>? = null
    val reverbActive: Boolean get() = reverb.active
    val measuredRoomLoaded: Boolean get() = reverb.measured != null
    /** the modelled room plays until the wanted one is ready. */
    val measuredRoomPreparing: Boolean get() = synchronized(roomLock) { measuredFor != null && measuredFor != measuredNow && measuredRoomFailure == null }
    /** why the wanted room is not the one that plays. */
    @Volatile var measuredRoomFailure: String? = null
        private set
    @Volatile private var rackImpulses: Map<String, ImpulseResponse> = emptyMap()
    var relativeVolume: Double
        get() = rackProcessor.relativeVolume
        set(value) { rackProcessor.relativeVolume = value.coerceIn(0.0, 1.0) }
    /** the same as step / maximum where that is another number, which older loudness stages go by. */
    var volumeFraction: Double
        get() = rackProcessor.volumeFraction
        set(value) { rackProcessor.volumeFraction = value }
    /** the level in dB SPL of a full scale sine at the volume of now, not a number unless a calibration knows it. */
    var fullScaleDb: Double
        get() = rackProcessor.fullScaleDb
        set(value) { rackProcessor.fullScaleDb = value }
    val rackLatencyFrames: Int get() = rackProcessor.latencyFrames
    /** how much later than the input the output runs, what a graph gives before the first real frame is left out. */
    val outputDelayFrames: Int get() = if (lead < 0 && !directPlayed) 0 else rackProcessor.latencyFrames - maxOf(lead, 0)
    val rackTailFrames: Int get() = rackProcessor.tailFrames + room.tailFrames
    fun rackMeters() = rackProcessor.meterSnapshot()
    fun setRackImpulses(impulses: Map<String, ImpulseResponse>) {
        val changed = impulses != rackImpulses
        rackImpulses = impulses.toMap()
        notifyRack()
        requestMeasuredRoom(loaded = changed)
    }

    // a measured concert room comes from the impulse library by id and is prepared off the audio thread
    private fun requestMeasuredRoom(loaded: Boolean = false): Unit = synchronized(roomLock) {
        val id = reverb.settings.concertPrefs.takeIf { it.enabled }?.roomImpulse
        val impulse = id?.let { rackImpulses[it] }
        val rate = format?.sampleRate ?: 0
        // the room before plays until the new one is there, but not at another rate, where it would be too fast or too slow
        if (id == null || impulse == null && loaded || measuredNow?.second != rate) { measuredNow = null; reverb.measured = null }
        if (impulse == null || rate <= 0) { measuredFor = null; measuredRoomFailure = null; return }
        fun Pair<ImpulseResponse, Int>?.isWanted() = this != null && first === impulse && second == rate
        if (measuredFor.isWanted()) return
        val wanted = impulse to rate
        measuredFor = wanted
        measuredRoomFailure = null
        if (measuredNow.isWanted()) return
        PREPARATION.execute {
            val prepared = runCatching { com.aurora.music.playback.engine.MeasuredRoom.prepare(impulse, rate) }
            synchronized(roomLock) {
                if (measuredFor === wanted) {
                    reverb.measured = prepared.getOrNull(); measuredNow = wanted.takeIf { prepared.isSuccess }
                    measuredRoomFailure = prepared.exceptionOrNull()?.let { it.message ?: "Impulse response could not be prepared" }
                }
            }
        }
    }
    val rackActive: Boolean get() = rackManaged && processingActive && rackProcessor.rackActive
    val processingChangesSamples: Boolean get() = gainApplied || effectsChangeSamples
    /** the same without the level of the song. */
    val effectsChangeSamples: Boolean get() = reverb.active || if (rackManaged) rackProcessor.processingChangesSamples
        else processingActive
    val rackDescription: String get() = if (rackManaged) rackProcessor.description else "Legacy processing"
    val convolutionUnavailableReason: String? get() = if (rackManaged) rackProcessor.convolutionUnavailableReason else null

    private data class EffectsControl(
        val params: DspParams = DspParams(), val rate: Int = 0,
        val coefficients: PrecisionDspCoefficients? = null,
    )
    private val effectsControl = AtomicReference(EffectsControl())
    private var effects: PrecisionEffectsKernel? = null
    private var format: AudioStreamFormat? = null
    private var output: AudioBlock? = null
    private var outputReady = false
    private var directPlayed = false
    // the direct path keeps to what it played until the graph takes over
    private class Played(val enabled: Boolean, val coefficients: PrecisionDspCoefficients?)
    @Volatile private var played: Played? = null
    @Volatile private var lead = -1 // not known before the graph gives something
    private var dropped = 0
    private var endOfStream = false
    private var ringOut = false
    private var ringTimeUs = AUDIO_TIME_UNSET
    private var ringFramePosition = AUDIO_TIME_UNSET
    /** The level of the song, in front of everything else. A change while it plays is a short ramp. */
    @Volatile var inputGain = 1.0
        set(value) { field = if (value.isFinite()) value.coerceIn(0.0, 16.0) else 1.0 }
    private var gainNow = 1.0
    private var gained: AudioBlock? = null
    @Volatile private var gainApplied = false

    private val controlLock = Any()
    @Volatile private var rawImpulse: ImpulseResponse? = null
    @Volatile private var activeRate = 0

    val preparationState: ConvolutionPreparationState get() =
        if (rackEverRequested) rackProcessor.preparationState else ConvolutionPreparationState.IDLE
    val preparationFailure: String? get() = if (rackEverRequested) rackProcessor.preparationFailure else null
    private val dryEnded: Boolean get() = if (rackManaged) rackProcessor.isEnded else endOfStream && !outputReady
    private val ringing: Boolean get() = ringOut && room.pending
    val hasPendingData: Boolean get() = ringing || if (rackManaged) rackProcessor.hasPendingData else outputReady
    val isEnded: Boolean get() = dryEnded && !ringing

    /** Disabled/null racks return to the current legacy settings through the same graph transition. */
    fun updateRack(rack: ProcessingRack?) {
        rackRequested = rack?.takeIf { it.enabled }?.let(ProcessingRackCodec::validate)
        if (needsGraph()) takeOver(effectsControl.get(), enabled)
        notifyRack()
    }

    // convolution, the limiter and a correction need the delay, the draining and the blending of the graph
    private fun needsGraph(enabled: Boolean = this.enabled, limiter: Boolean = effectsControl.get().params.limiterEnabled) =
        rackRequested != null || correction != null || convolutionEnabled && rawImpulse != null || enabled && limiter

    private fun takeOver(control: EffectsControl, playedEnabled: Boolean) = synchronized(controlLock) {
        if (rackEverRequested || activeRate == 0) return@synchronized
        played = Played(playedEnabled, control.coefficients)
        rackProcessor.takeOverFrom(control.params, playedEnabled)
        rackEverRequested = true
    }

    private fun notifyRack() {
        if (!rackEverRequested) return
        rackProcessor.update(rackRequested, effectsControl.get().params, enabled, convolutionEnabled, makeupDb, rawImpulse, rackImpulses, correction)
        val rate = activeRate
        if (rate > 0) rackProcessor.prepareRate(rate)
    }

    private fun manageRackAtBoundary() {
        if (rackManaged || !rackEverRequested || outputReady || directPlayed && !rackProcessor.canTakeOver) return
        rackProcessor.preserveInitialLegacyHistory(effects, directPlayed)
        rackManaged = true
        processingActive = false; convolutionProcessingActive = false
    }

    fun update(params: DspParams) {
        val snapshot = params.copy(graphic = params.graphic.copyOf(), graphicFreqs = params.graphicFreqs.copyOf(),
            parametric = params.parametric.toList())
        while (true) {
            val previous = effectsControl.get()
            val coefficients = if (previous.rate > 0) PrecisionDspCoeffBuilder.build(snapshot, previous.rate) else null
            if (needsGraph(limiter = snapshot.limiterEnabled)) takeOver(previous, enabled)
            if (effectsControl.compareAndSet(previous, EffectsControl(snapshot, previous.rate, coefficients))) {
                if (needsGraph()) takeOver(previous, enabled)
                notifyRack(); return
            }
        }
    }

    fun setMakeup(db: Float) {
        makeupDb = if (db.isFinite()) db else 0f
        notifyRack()
    }

    fun setImpulse(impulse: ImpulseResponse?, makeupDb: Float) {
        setMakeup(makeupDb)
        rawImpulse = impulse
        if (needsGraph()) takeOver(effectsControl.get(), enabled)
        notifyRack()
    }

    /** Configuration is a preparation boundary; the output owner must first drain the old format. */
    fun configure(sampleRate: Int) {
        require(sampleRate in 8_000..768_000)
        check(!hasPendingData) { "Drain the previous precision format before configuring a new one" }
        flush()
        val nextFormat = AudioStreamFormat(sampleRate, ChannelLayout.STEREO)
        format = nextFormat
        effects = PrecisionEffectsKernel(nextFormat)
        reverb.configure(sampleRate)
        room.configure(sampleRate)
        requestMeasuredRoom()
        output = AudioBlock(nextFormat, OUTPUT_FRAMES)
        gained = AudioBlock(nextFormat, INPUT_FRAMES)
        while (true) {
            val previous = effectsControl.get()
            val coefficients = PrecisionDspCoeffBuilder.build(previous.params, sampleRate)
            if (effectsControl.compareAndSet(previous, previous.copy(rate = sampleRate, coefficients = coefficients))) break
        }
        synchronized(controlLock) {
            activeRate = sampleRate; played = null
            if (needsGraph()) rackEverRequested = true
        }
        if (rackEverRequested) {
            notifyRack()
            rackProcessor.configure(sampleRate)
            rackManaged = true
        }
    }

    /** The next input is another song, which begins at its own level. */
    fun startInputGain(gain: Double) { inputGain = gain; gainNow = inputGain }

    fun queueInput(block: AudioBlock): Boolean {
        require(block.format == format && block.frameCount <= INPUT_FRAMES)
        if (block.frameCount == 0) return true
        val wanted = inputGain
        if (gainNow == 1.0 && wanted == 1.0) return accept(block).also { if (it) gainApplied = false }
        // a refused block comes again, so it is left as it is
        val target = checkNotNull(gained)
        target.begin(block.frameCount, block.presentationTimeUs, block.firstFramePosition)
        var gain = gainNow
        val slope = 1000.0 / (GAIN_RAMP_MS * block.format.sampleRate)
        for (i in 0 until block.frameCount) {
            if (gain != wanted) gain = if (gain < wanted) minOf(wanted, gain + slope) else maxOf(wanted, gain - slope)
            target.samples[i * 2] = block.samples[i * 2] * gain
            target.samples[i * 2 + 1] = block.samples[i * 2 + 1] * gain
        }
        return accept(target).also { if (it) { gainNow = gain; gainApplied = true } }
    }

    private fun accept(block: AudioBlock): Boolean {
        manageRackAtBoundary()
        if (rackManaged) {
            val accepted = rackProcessor.queueInput(block)
            if (accepted) {
                processingActive = rackProcessor.rackActive || enabled || rackProcessor.correction != null
                convolutionProcessingActive = rackProcessor.convolutionActive
            }
            return accepted
        }
        if (endOfStream || outputReady) return false
        val owned = checkNotNull(output)
        owned.begin(block.frameCount, block.presentationTimeUs, block.firstFramePosition)
        System.arraycopy(block.samples, 0, owned.samples, 0, block.sampleCount)
        val before = played
        processingActive = before?.enabled ?: enabled
        if (processingActive) checkNotNull(effects).process(owned, checkNotNull(before?.coefficients ?: effectsControl.get().coefficients))
        directPlayed = true
        outputReady = true
        return true
    }

    fun getOutput(): AudioBlock? {
        val block = takeOutput() ?: return if (ringOut && dryEnded) nextRingOut() else null
        reverb.process(block)
        ringTimeUs = timeAt(block.presentationTimeUs, block.frameCount)
        ringFramePosition = frameAt(block.firstFramePosition, block.frameCount)
        return block
    }

    private fun nextRingOut(): AudioBlock? = checkNotNull(output).takeIf {
        room.next(it, timeAt(ringTimeUs, room.position), frameAt(ringFramePosition, room.position))
    }

    private fun takeOutput(): AudioBlock? {
        if (rackManaged) return takeGraphOutput()
        if (!outputReady) return null
        outputReady = false
        return output
    }

    // a graph that looks ahead gives silence first, without it the tracks stay in place and the seams between them closed
    private fun takeGraphOutput(): AudioBlock? {
        while (true) {
            val block = rackProcessor.getOutput() ?: return null
            if (lead < 0) lead = if (directPlayed) 0 else rackProcessor.latencyFrames
            if (lead == 0) return block
            val skipped = minOf(lead - dropped, block.frameCount)
            dropped += skipped
            val left = block.frameCount - skipped
            if (left == 0) continue
            if (skipped > 0) System.arraycopy(block.samples, skipped * 2, block.samples, 0, left * 2)
            block.begin(left, timeAt(block.presentationTimeUs, skipped - dropped),
                frameAt(block.firstFramePosition, skipped - dropped).let { if (it == AUDIO_TIME_UNSET) it else it.coerceAtLeast(0) })
            return block
        }
    }

    /** [ringOut] adds the room of the reverb, which only belongs where the music really stops. */
    fun queueEndOfStream(drainTail: Boolean = true, ringOut: Boolean = drainTail) {
        endOfStream = true
        if (ringOut) this.ringOut = true
        if (rackManaged) rackProcessor.queueEndOfStream(drainTail)
    }

    /** Seek drops pending samples and histories but keeps the prepared format and controls. */
    fun flush() {
        effects?.reset()
        gainNow = inputGain; gainApplied = gainNow != 1.0
        directPlayed = false; lead = -1; dropped = 0
        outputReady = false; endOfStream = false
        processingActive = false; convolutionProcessingActive = false
        ringOut = false; room.reset()
        ringTimeUs = AUDIO_TIME_UNSET; ringFramePosition = AUDIO_TIME_UNSET
        rackProcessor.flush()
        reverb.reset()
    }

    fun reset() {
        flush()
        format = null; effects = null; output = null; gained = null
        while (true) {
            val previous = effectsControl.get()
            if (effectsControl.compareAndSet(previous, previous.copy(rate = 0, coefficients = null))) break
        }
        synchronized(controlLock) { activeRate = 0; played = null }
        rackProcessor.reset(); rackManaged = false
    }

    private fun timeAt(timeUs: Long, offset: Int): Long =
        if (timeUs == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else timeUs + offset * 1_000_000L / checkNotNull(format).sampleRate
    private fun frameAt(frame: Long, offset: Int): Long = if (frame == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else frame + offset

    companion object {
        const val INPUT_FRAMES = 256
        const val OUTPUT_FRAMES = 1024
        private const val GAIN_RAMP_MS = 50
        private val PREPARATION = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "Aurora-precision-IR").apply { isDaemon = true }
        }
    }
}
