package com.aurora.music.playback.engine

import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ProcessingRack
import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.DspParams
import com.aurora.music.playback.ImpulseResponse
import java.util.concurrent.Executors

private class RackOutputDelay(private val format: AudioStreamFormat, longest: Int) {
    // a fifth of a second is always kept, to play on from when a delay comes in
    private var capacity = roomFor(format, longest)
    private var history = DoubleArray(capacity * 2)
    private val tail = AudioBlock(format, ProductionSerialRack.OUTPUT_FRAMES)
    private var position = 0
    var frames = 0; private set
    private var previousFrames = 0
    private var changePosition = 0
    private var changeFrames = 0
    private var stored = 0
    private var seenInput = false
    private var remainingTail = -1
    private var time = AUDIO_TIME_UNSET
    private var frame = AUDIO_TIME_UNSET
    val isEnded get() = remainingTail == 0
    // once it stands still, it only gives the same samples later
    val changing get() = changeFrames > 0 && changePosition < changeFrames && frames != previousFrames
    fun setFrames(value: Int, fadeFrames: Int = 0, spare: DoubleArray? = null) {
        require(value in 0..format.sampleRate * 2)
        if (value >= capacity) moveTo(spare?.takeIf { it.size > value * 2 } ?: DoubleArray((value + 1) * 2))
        previousFrames = frames; frames = value; changeFrames = fadeFrames
        // the fade waits until there is something that old
        changePosition = if (fadeFrames == 0) 0 else -(value - stored).coerceAtLeast(0)
    }
    fun reaches(value: Int) = value <= maxOf(frames, stored)
    fun undoChange(value: Int) { frames = value; previousFrames = value; changeFrames = 0 }
    private fun moveTo(larger: DoubleArray) {
        unroll(history, position, larger)
        position = capacity; history = larger; capacity = larger.size / 2
    }
    // the oldest frame comes first
    private fun unroll(from: DoubleArray, start: Int, to: DoubleArray) {
        System.arraycopy(from, start * 2, to, 0, from.size - start * 2)
        System.arraycopy(from, 0, to, from.size - start * 2, start * 2)
    }
    private fun steady(block: AudioBlock) {
        val count = block.frameCount
        val end = minOf(count, capacity - position)
        System.arraycopy(block.samples, 0, history, position * 2, end * 2)
        System.arraycopy(block.samples, end * 2, history, 0, (count - end) * 2)
        if (frames > 0) {
            val read = (position - frames).let { if (it < 0) it + capacity else it }
            val first = minOf(count, capacity - read)
            System.arraycopy(history, read * 2, block.samples, 0, first * 2)
            System.arraycopy(history, 0, block.samples, first * 2, (count - first) * 2)
        }
        position = (position + count).let { if (it >= capacity) it - capacity else it }
    }
    fun process(block: AudioBlock) {
        seenInput = seenInput || block.frameCount > 0
        if (!changing && frames + block.frameCount <= capacity) steady(block) else for (i in 0 until block.frameCount) {
            val blend = if (changeFrames == 0 || changePosition >= changeFrames) 1.0 else (++changePosition).toDouble().div(changeFrames).coerceIn(0.0, 1.0)
            val read = (position - frames + capacity) % capacity
            val oldRead = (position - previousFrames + capacity) % capacity
            for (channel in 0..1) {
                history[position * 2 + channel] = block.samples[i * 2 + channel]
                block.samples[i * 2 + channel] = history[oldRead * 2 + channel] * (1 - blend) + history[read * 2 + channel] * blend
            }
            if (++position == capacity) position = 0
        }
        stored = minOf(stored + block.frameCount, capacity)
        time = if (block.presentationTimeUs == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else block.presentationTimeUs + block.frameCount * 1_000_000L / format.sampleRate
        frame = if (block.firstFramePosition == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else block.firstFramePosition + block.frameCount
    }
    fun finish() { if (remainingTail < 0) remainingTail = if (seenInput) frames else 0 }
    fun getTail(): AudioBlock? {
        finish()
        if (remainingTail == 0) return null
        val count = minOf(remainingTail, tail.capacityFrames)
        tail.begin(count, time, frame); tail.samples.fill(0.0); process(tail); remainingTail -= count
        return tail
    }
    fun reset() {
        history.fill(0.0); position = 0; previousFrames = frames; changeFrames = 0; changePosition = 0; stored = 0
        seenInput = false; remainingTail = -1; time = AUDIO_TIME_UNSET; frame = AUDIO_TIME_UNSET
    }
    fun copyStateFrom(previous: RackOutputDelay): Boolean {
        if (frames != previous.frames || format != previous.format) return false
        if (capacity < previous.capacity) { capacity = previous.capacity; history = DoubleArray(capacity * 2) }
        java.util.Arrays.fill(history, previous.capacity * 2, history.size, 0.0)
        unroll(previous.history, previous.position, history)
        position = previous.capacity % capacity; previousFrames = frames; changeFrames = 0
        stored = previous.stored; seenInput = previous.seenInput; time = previous.time; frame = previous.frame
        return true
    }
    companion object {
        fun roomFor(format: AudioStreamFormat, frames: Int) = maxOf(format.sampleRate / 5, frames) + ProductionSerialRack.OUTPUT_FRAMES
    }
}

// - swap graphs at natural block boundaries
// - align crossfade output by source frame
class ProductionRackProcessor {
    private data class Request(val rate: Int, val rack: ProcessingRack?, val legacy: DspParams,
        val effects: Boolean, val convolution: Boolean, val makeupDb: Float, val impulse: ImpulseResponse?, val legacyKey: List<Any>, val impulseMap: Map<String, ImpulseResponse>,
        val correction: HeadphoneCorrection?)
    private data class Prepared(val request: Request, val graph: ProductionSerialRack?, val failure: String?, val replaces: Boolean = true, val longest: Int = 0,
        val mixOutput: AudioBlock? = graph?.let { AudioBlock(it.format, ProductionSerialRack.OUTPUT_FRAMES) },
        val input: AudioBlock? = graph?.let { AudioBlock(it.format, ProductionSerialRack.INPUT_FRAMES) },
        val inputSlice: AudioBlock? = graph?.let { AudioBlock(it.format, ProductionSerialRack.INPUT_FRAMES) },
        val fadingSlice: AudioBlock? = graph?.let { AudioBlock(it.format, ProductionSerialRack.INPUT_FRAMES) },
        val outputDelay: RackOutputDelay? = graph?.let { RackOutputDelay(it.format, longest) },
        // the delay of the graph before this one may have to grow to match it
        val spareDelay: DoubleArray? = graph?.takeIf { it.latencyFrames >= it.format.sampleRate / 5 }
            ?.let { DoubleArray(RackOutputDelay.roomFor(it.format, it.latencyFrames) * 2) })
    private val lock = Any()
    private var rate = 0
    private var desiredRack: ProcessingRack? = null
    private var legacy = DspParams()
    private var effects = false
    private var convolution = false
    private var makeupDb = 0f
    private var impulse: ImpulseResponse? = null
    private var impulseMap: Map<String, ImpulseResponse> = emptyMap()
    private var desiredCorrection: HeadphoneCorrection? = null
    @Volatile private var requested: Request? = null
    @Volatile private var completed: Prepared? = null
    private var workerRunning = false
    // the most that any graph so far has looked ahead
    private var longestLatency = 0
    private var active: Prepared? = null
    private var fading: ProductionSerialRack? = null
    private var fadingPrepared: Prepared? = null
    private var output: AudioBlock? = null
    private var input: AudioBlock? = null
    private var inputSlice: AudioBlock? = null
    private var fadingSlice: AudioBlock? = null
    private var inputPosition = 0
    private var inputCount = 0
    private val oldOutput = SampleFifo(4096)
    private val newOutput = SampleFifo(4096)
    private var blendPosition = 0L
    private var blendFrames = 0L
    private var preserveTail = false
    private var fadeInputPosition = 0L
    private var handoverFrames = 0L
    private var directFrames = 0L
    private var releaseFrame = -1L
    private var releaseFrames = 1L
    private var outputFrames = 0L
    private var anchorTimeUs = AUDIO_TIME_UNSET
    private var anchorFrame = AUDIO_TIME_UNSET
    private var anchorSet = false
    private var ended = false
    private var drainTailOnEnd = true
    private var initialLegacyHistory: PrecisionEffectsKernel? = null
    // what the direct path played before this took over, so the first graph can be blended in
    private var direct: Pair<DspParams, Boolean>? = null
    @Volatile private var bridge: Prepared? = null
    private var bridged = false
    private var blendWait = 0
    private var fed = false
    private var fadingDelay = 0
    @Volatile var relativeVolume: Double = 1.0
    @Volatile var volumeFraction: Double = Double.NaN
    @Volatile var fullScaleDb: Double = Double.NaN
    val latencyFrames: Int get() = (active?.graph?.latencyFrames ?: 0) + (active?.outputDelay?.frames ?: 0)
    val tailFrames: Int get() = (active?.graph?.tailFrames ?: 0) + (active?.outputDelay?.frames ?: 0)
    val processingChangesSamples: Boolean get() = active?.graph?.processingChangesSamples == true || fading != null ||
        active?.outputDelay?.changing == true
    fun meterSnapshot(): List<RackNodeMeter> = active?.graph?.meterSnapshot() ?: emptyList()
    @Volatile var rackActive = false; private set
    @Volatile var description = "Preparing processing rack"; private set
    @Volatile var convolutionUnavailableReason: String? = null; private set
    /** the correction that plays in front, null without one. */
    @Volatile var correction: String? = null; private set
    val convolutionActive: Boolean get() = active?.graph?.convolutionActive == true
    val preparationState: ConvolutionPreparationState get() {
        val request = requested ?: return ConvolutionPreparationState.IDLE
        val result = completed
        return if (result?.request !== request) ConvolutionPreparationState.PREPARING
            else if (result.failure == null && result.graph != null) ConvolutionPreparationState.READY else ConvolutionPreparationState.FAILED
    }
    val preparationFailure: String? get() = completed?.takeIf { it.request === requested }?.failure
    val hasPendingData: Boolean get() = inputPosition < inputCount || oldOutput.frames > 0 || newOutput.frames > 0 ||
        active?.graph?.hasPendingData == true || fading?.hasPendingData == true ||
        ended && (active?.let { !fullyEnded(it) } == true || fadingPrepared?.let { !fullyEnded(it) } == true)
    val isEnded: Boolean get() = ended && !hasPendingData

    fun update(rack: ProcessingRack?, params: DspParams, enabled: Boolean, conv: Boolean, makeup: Float, ir: ImpulseResponse?, impulseMap: Map<String, ImpulseResponse> = emptyMap(),
        correction: HeadphoneCorrection? = null) {
        synchronized(lock) {
            desiredRack = rack?.takeIf { it.enabled }
            legacy = params
            effects = enabled; convolution = conv; makeupDb = makeup; impulse = ir; this.impulseMap = impulseMap.toMap()
            desiredCorrection = correction
            requestLocked()
        }
    }

    fun configure(sampleRate: Int) {
        check(!hasPendingData)
        flush()
        output = null; input = null; inputSlice = null
        active = null
        synchronized(lock) { direct = null; bridge = null }
        prepareRate(sampleRate)
    }

    fun takeOverFrom(params: DspParams, enabled: Boolean) { synchronized(lock) { direct = params.copy(limiterEnabled = false) to enabled } }

    // - prepare without replacing the active audio graph
    fun prepareRate(sampleRate: Int) { synchronized(lock) { rate = sampleRate; requestLocked() } }

    /** the direct path can go on until this is true. */
    val canTakeOver: Boolean get() = bridge != null || completed.let { it != null && it.request === requested }

    fun preserveInitialLegacyHistory(kernel: PrecisionEffectsKernel?, blend: Boolean = false) { initialLegacyHistory = kernel; bridged = blend }

    fun queueInput(block: AudioBlock): Boolean {
        if (ended || inputPosition < inputCount) return false
        applyPrepared()
        val graph = active?.graph ?: return false
        graph.relativeVolume = relativeVolume; fading?.relativeVolume = relativeVolume
        graph.volumeFraction = volumeFraction; fading?.volumeFraction = volumeFraction
        graph.fullScaleDb = fullScaleDb; fading?.fullScaleDb = fullScaleDb
        require(block.format == graph.format && block.frameCount <= ProductionSerialRack.INPUT_FRAMES)
        val owned = checkNotNull(input)
        owned.begin(block.frameCount, block.presentationTimeUs, block.firstFramePosition)
        System.arraycopy(block.samples, 0, owned.samples, 0, block.sampleCount)
        inputPosition = 0; inputCount = block.frameCount
        feedInput()
        return true
    }

    fun getOutput(): AudioBlock? {
        var iteration = 0
        while (iteration++ < 4) {
            applyPrepared()
            if (active == null) return null
            if (ended && inputPosition == inputCount) endGraphs()
            if (fading == null) {
                outputOf(checkNotNull(active))?.let { return it }
            } else {
                blendOutput()?.let { return it }
            }
            // - apply edits after convolution reaches a boundary
            applyPrepared()
            if (!feedInput()) return null
        }
        return null
    }

    private fun feedInput(): Boolean {
        if (inputPosition == inputCount) return false
        val graph = active?.graph ?: return false
        val previous = fading
        if (!graph.canAcceptInput || previous?.canAcceptInput == false) return false
        if (oldOutput.frames > 2816 || newOutput.frames > 2816) return false
        val count = minOf(inputCount - inputPosition, graph.framesUntilBoundary,
            previous?.framesUntilBoundary ?: ProductionSerialRack.INPUT_FRAMES)
        val owned = checkNotNull(input); val slice = checkNotNull(inputSlice)
        val time = if (owned.presentationTimeUs == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else
            owned.presentationTimeUs + inputPosition * 1_000_000L / graph.format.sampleRate
        val frame = if (owned.firstFramePosition == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else owned.firstFramePosition + inputPosition
        slice.begin(count, time, frame)
        System.arraycopy(owned.samples, inputPosition * 2, slice.samples, 0, count * 2)
        if (previous != null && preserveTail) {
            val oldSlice = checkNotNull(fadingSlice)
            oldSlice.begin(count, time, frame)
            for (i in 0 until count) {
                val gain = ((fadeInputPosition + i + 1).toDouble() / blendFrames).coerceIn(0.0, 1.0)
                oldSlice.samples[i * 2] = slice.samples[i * 2] * (1 - gain)
                oldSlice.samples[i * 2 + 1] = slice.samples[i * 2 + 1] * (1 - gain)
                slice.samples[i * 2] *= gain; slice.samples[i * 2 + 1] *= gain
            }
            fadeInputPosition += count
            check(previous.queueInput(oldSlice))
        } else if (previous != null) check(previous.queueInput(slice))
        check(graph.queueInput(slice))
        if (previous != null && !anchorSet) {
            anchorTimeUs = time; anchorFrame = frame; anchorSet = true
        }
        inputPosition += count; fed = true
        return true
    }

    private fun blendOutput(): AudioBlock? {
        val graph = checkNotNull(active?.graph)
        val previous = checkNotNull(fading)
        drainToFifo(previous, oldOutput)
        drainToFifo(graph, newOutput)
        if (ended && fullyEnded(checkNotNull(fadingPrepared)) && oldOutput.frames == 0 && newOutput.frames > 0) oldOutput.pushSilence(newOutput.frames)
        if (ended && fullyEnded(checkNotNull(active)) && newOutput.frames == 0 && oldOutput.frames > 0) {
            if (preserveTail) newOutput.pushSilence(oldOutput.frames) else { oldOutput.reset(); fading = null; fadingPrepared = null; return null }
        }
        if (ended && fullyEnded(checkNotNull(active)) && fullyEnded(checkNotNull(fadingPrepared)) && oldOutput.frames == 0 && newOutput.frames == 0) { fading = null; fadingPrepared = null; return null }
        val count = minOf(oldOutput.frames, newOutput.frames, ProductionSerialRack.OUTPUT_FRAMES)
        if (count == 0) return null
        val result = checkNotNull(output)
        result.begin(count, if (anchorTimeUs == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else anchorTimeUs + outputFrames * 1_000_000L / graph.format.sampleRate,
            if (anchorFrame == AUDIO_TIME_UNSET) AUDIO_TIME_UNSET else anchorFrame + outputFrames)
        var i = 0
        while (i < count) {
            val wet = ((blendPosition + 1 - blendWait).toDouble() / blendFrames).coerceIn(0.0, 1.0)
            val ringing = if (releaseFrame < 0) 1.0 else (1.0 - (blendPosition - releaseFrame + 1).toDouble() / releaseFrames).coerceIn(0.0, 1.0)
            val oldL = oldOutput.takeLeft() * ringing; val oldR = oldOutput.takeRight() * ringing
            val newL = newOutput.takeLeft(); val newR = newOutput.takeRight()
            result.samples[i * 2] = if (preserveTail) oldL + newL else oldL * (1.0 - wet) + newL * wet
            result.samples[i * 2 + 1] = if (preserveTail) oldR + newR else oldR * (1.0 - wet) + newR * wet
            blendPosition++; i++
        }
        outputFrames += count
        if (blendPosition >= handoverFrames && newOutput.frames == 0) {
            fading = null; fadingPrepared = null; oldOutput.reset()
        }
        return result
    }

    private fun drainToFifo(graph: ProductionSerialRack, fifo: SampleFifo) {
        val prepared = if (active?.graph === graph) checkNotNull(active) else checkNotNull(fadingPrepared)
        var i = 0
        while (i++ < 4 && fifo.frames <= 3072) {
            val block = outputOf(prepared) ?: return
            fifo.push(block.samples, 0, block.frameCount)
        }
    }

    private fun outputOf(prepared: Prepared): AudioBlock? {
        val graph = checkNotNull(prepared.graph); val delay = checkNotNull(prepared.outputDelay)
        val block = graph.getOutput()
        if (block != null) { delay.process(block); return block }
        return if (graph.isEnded) delay.getTail() else null
    }
    private fun fullyEnded(prepared: Prepared): Boolean {
        if (prepared.graph?.isEnded != true) return false
        prepared.outputDelay?.finish()
        return prepared.outputDelay?.isEnded == true
    }

    private fun applyPrepared() {
        if (bridged) {
            bridge?.takeIf { active == null }?.let {
                checkNotNull(it.graph).copyLegacyHistoryFrom(checkNotNull(initialLegacyHistory))
                initialLegacyHistory = null; active = it; fed = true
                input = it.input; inputSlice = it.inputSlice
                description = it.graph.description
            }
            bridged = false; bridge = null
        }
        val candidate = completed ?: return
        if (candidate.request !== requested || candidate.graph == null || candidate === active || ended) return
        if (!candidate.replaces && active != null) return
        if (fading != null) { releaseOldTail(); return }
        // before the first input there is nothing to blend with
        val oldPrepared = active?.takeIf { fed }
        val old = oldPrepared?.graph
        if (old?.hasPendingData == true) return
        val commonLatency = maxOf((old?.latencyFrames ?: 0) + (oldPrepared?.outputDelay?.frames ?: 0), candidate.graph.latencyFrames)
        // a delay longer than what has played so far needs the old graph at full level until it is filled
        val inputTailHandover = old != null && old.supportsInputTailHandover && candidate.graph.supportsInputTailHandover &&
            (old.tailFrames > 0 || candidate.graph.tailFrames > 0 || (oldPrepared.outputDelay?.frames ?: 0) > 0) &&
            oldPrepared.outputDelay?.reaches(commonLatency - old.latencyFrames) == true
        candidate.graph.reset()
        if (old != null && !inputTailHandover) candidate.graph.copyNodeHistoriesFrom(old)
        else initialLegacyHistory?.let { candidate.graph.copyLegacyHistoryFrom(it) }
        initialLegacyHistory = null
        active = candidate
        output = candidate.mixOutput
        fadingSlice = candidate.fadingSlice
        if (input == null || input?.format != candidate.graph.format) {
            check(inputPosition == inputCount)
            input = candidate.input; inputSlice = candidate.inputSlice
        }
        rackActive = candidate.graph.explicitRack
        description = candidate.graph.description
        convolutionUnavailableReason = candidate.graph.convolutionUnavailableReason
        correction = candidate.graph.correction
        if (old != null) {
            fadingPrepared = oldPrepared
            fading = old; blendPosition = 0; blendFrames = (candidate.graph.format.sampleRate / 50).coerceAtLeast(1).toLong()
            val oldDelay = checkNotNull(oldPrepared?.outputDelay)
            val newDelay = checkNotNull(candidate.outputDelay)
            fadingDelay = oldDelay.frames
            oldDelay.setFrames(commonLatency - old.latencyFrames, blendFrames.toInt(), candidate.spareDelay)
            newDelay.setFrames(commonLatency - candidate.graph.latencyFrames)
            // - feed full level input to nonlinear stages
            preserveTail = inputTailHandover
            val delayFilled = !preserveTail && newDelay.copyStateFrom(oldDelay)
            fadeInputPosition = 0
            // an empty delay and a graph that looks ahead have nothing to give at first, and a long filter that starts cold has little
            blendWait = if (preserveTail) 0 else (if (delayFilled) minOf(commonLatency, blendFrames.toInt()) else commonLatency) + candidate.graph.warmupFrames
            handoverFrames = blendFrames + if (preserveTail) old.tailFrames + old.ringFrames + oldDelay.frames else blendWait
            directFrames = blendFrames + commonLatency
            releaseFrame = -1; releaseFrames = (candidate.graph.format.sampleRate / 20).coerceAtLeast(1).toLong()
            outputFrames = 0; anchorTimeUs = AUDIO_TIME_UNSET; anchorFrame = AUDIO_TIME_UNSET
            anchorSet = false
            oldOutput.reset(); newOutput.reset()
        }
    }

    // a graph may ring on for many seconds, a newer edit doesn't wait for that: once only the tail is left, it fades out quickly
    private fun releaseOldTail() {
        if (!preserveTail || releaseFrame >= 0 || blendPosition < directFrames) return
        releaseFrame = blendPosition
        handoverFrames = minOf(handoverFrames, releaseFrame + releaseFrames)
    }

    fun queueEndOfStream(drainTail: Boolean = true) {
        if (!ended) drainTailOnEnd = drainTail
        ended = true
        if (inputPosition == inputCount) {
            endGraphs()
        }
    }

    private fun endGraphs() {
        // a graph that came after the last input has nothing to give, the one before it still does
        fadingPrepared?.takeIf { !anchorSet }?.let {
            it.outputDelay?.undoChange(fadingDelay)
            active = it; fading = null; fadingPrepared = null
        }
        active?.graph?.queueEndOfStream(drainTailOnEnd); fading?.queueEndOfStream(drainTailOnEnd)
    }
    fun flush() {
        active?.graph?.reset(); active?.outputDelay?.setFrames(0); active?.outputDelay?.reset(); fading = null; fadingPrepared = null
        oldOutput.reset(); newOutput.reset(); ended = false; drainTailOnEnd = true; releaseFrame = -1
        inputPosition = 0; inputCount = 0
        anchorTimeUs = AUDIO_TIME_UNSET; anchorFrame = AUDIO_TIME_UNSET; outputFrames = 0
        anchorSet = false; fed = false
        initialLegacyHistory = null; bridged = false
    }
    fun reset() {
        flush(); active = null; output = null; input = null; inputSlice = null; rackActive = false
        convolutionUnavailableReason = null; correction = null
        synchronized(lock) { rate = 0; longestLatency = 0; requested = null; completed = null; direct = null; bridge = null }
    }

    private fun requestLocked() {
        if (rate == 0) return
        val p = legacy
        val key = listOf<Any>(p.graphic.toList(), p.graphicFreqs.toList(), p.parametric,
            p.graphicQ, p.preampDb, p.balance, p.width, p.crossfeed, p.saturation,
            p.delayLeftMs, p.delayRightMs, p.trimLeftDb, p.trimRightDb, p.limiterEnabled, p.limiterCeilingDb,
            p.compEnabled, p.compThreshDb, p.compRatio, p.curve, p.crossfeedModel, effects, convolution, makeupDb)
        val previous = requested
        if (previous != null && previous.rate == rate && previous.rack == desiredRack && previous.impulse === impulse && previous.impulseMap == impulseMap &&
            previous.correction == desiredCorrection &&
            (desiredRack != null || previous.legacyKey == key)) return
        requested = Request(rate, desiredRack, legacy, effects, convolution, makeupDb, impulse, key, impulseMap, desiredCorrection)
        completed = null
        if (!workerRunning) { workerRunning = true; PREPARATION.execute { prepare() } }
    }

    private fun prepared(request: Request, graph: ProductionSerialRack, failure: String?, replaces: Boolean = true): Prepared = Prepared(request, graph, failure, replaces,
        synchronized(lock) { longestLatency = maxOf(longestLatency, graph.latencyFrames); longestLatency })

    private fun prepare() {
        while (true) {
            var from: Pair<DspParams, Boolean>? = null
            val request = synchronized(lock) { from = direct; requested ?: run { workerRunning = false; return } }
            from?.let {
                val first = runCatching { Prepared(request, ProductionSerialRack.compileLegacy(request.rate, it.first, it.second, false, 0f, null), null) }.getOrNull()
                synchronized(lock) { if (direct === it && rate == request.rate) { bridge = first; direct = null } }
            }
            val result = try {
                prepared(request, if (request.rack != null) ProductionSerialRack.compile(request.rack, request.rate, request.impulse, request.impulseMap, correction = request.correction)
                    else ProductionSerialRack.compileLegacy(request.rate, request.legacy, request.effects, request.convolution,
                        request.makeupDb, request.impulse, request.correction), null)
            } catch (failure: Exception) {
                // - use dry convolution for the impulse whose preparation fails
                var replaces = request.rack == null
                val fallback = runCatching {
                    if (request.rack == null) ProductionSerialRack.compileLegacy(request.rate, request.legacy, request.effects, false, 0f, null, request.correction)
                    else runCatching { ProductionSerialRack.compile(request.rack, request.rate, null, request.impulseMap, correction = request.correction) }
                        .recoverCatching { ProductionSerialRack.compile(request.rack, request.rate, request.impulse, correction = request.correction) }
                        .recoverCatching { ProductionSerialRack.compile(request.rack, request.rate, null, correction = request.correction) }.getOrThrow()
                }.getOrElse {
                    replaces = false
                    ProductionSerialRack.compileLegacy(request.rate, DspParams(limiterEnabled = false), false, false, 0f, null)
                }
                prepared(request, fallback, failure.message ?: "Processing rack could not be prepared", replaces)
            }
            synchronized(lock) {
                if (requested === request) { completed = result; workerRunning = false; return }
            }
        }
    }

    companion object {
        private val PREPARATION = Executors.newSingleThreadExecutor { task -> Thread(task, "Aurora-rack-prepare").apply { isDaemon = true } }
    }
}
