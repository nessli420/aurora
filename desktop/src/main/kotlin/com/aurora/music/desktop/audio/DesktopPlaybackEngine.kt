package com.aurora.music.desktop.audio

import com.aurora.music.R
import com.aurora.music.data.SpokenPlayback
import com.aurora.music.data.remote.isUntrustedCertificate
import com.aurora.music.desktop.audio.decode.DecoderException
import com.aurora.music.desktop.audio.decode.DecoderInterruptedException
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.desktop.audio.decode.StreamCutException
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.audio.decode.isServerBusy
import com.aurora.music.desktop.audio.decode.openSong
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.OutputStatus
import com.aurora.music.desktop.natives.OutputException
import com.aurora.music.localization.appString
import com.aurora.music.mix.MixMath
import com.aurora.music.model.Song
import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.LostConnection
import com.aurora.music.playback.PcmConstants
import com.aurora.music.playback.PcmLevelMeter
import com.aurora.music.playback.PlaybackRecovery
import com.aurora.music.playback.VisualizerController
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.chain.DspChainReport
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.PcmOutputEncoder
import com.aurora.music.playback.chain.applySettings
import com.aurora.music.playback.chain.dspParams
import com.aurora.music.playback.loudness.gainTags
import com.aurora.music.playback.engine.AudioBlock
import com.aurora.music.playback.engine.AudioStreamFormat
import com.aurora.music.playback.engine.ChannelLayout
import com.aurora.music.playback.engine.OutputDitherMode
import com.aurora.music.playback.engine.OverlapGuard
import com.aurora.music.playback.engine.Pace
import com.aurora.music.playback.engine.PaceStage
import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.engine.RackNodeMeter
import com.aurora.music.playback.engine.SamplePrecision
import com.aurora.music.playback.proof.ProofTarget
import com.aurora.music.util.AppLog
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.EOFException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.random.Random

class DesktopPlaybackEngine(
    private val backend: OutputBackend = defaultOutputBackend(),
    private val resolver: StreamResolver = StreamResolver.Default,
    config: EngineConfig = EngineConfig(),
    random: Random = Random.Default,
    private val networkUp: () -> Boolean = ::hasNetworkRoute,
    private val times: OutputTimes = OutputTimes(),
) : PlaybackEngine {
    @Volatile override var config: EngineConfig = config
        private set
    private val mutableState = MutableStateFlow(EngineState())
    override val state: StateFlow<EngineState> = mutableState.asStateFlow()
    private val mutableEvents = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<EngineEvent> = mutableEvents.asSharedFlow()
    private val mutableOutputs = MutableStateFlow<List<AudioDevice>>(emptyList())
    override val outputs: StateFlow<List<AudioDevice>> = mutableOutputs.asStateFlow()
    override val exclusiveAvailable: Boolean get() = backend.exclusiveAvailable
    override fun reportedDevice(deviceId: String?, exclusive: Boolean): String? = outputs.value.let { found ->
        backend.reportedId(deviceId?.takeIf { id -> found.any { it.id == id } }, exclusive, found)
    }
    // the spectrum is work for every sample, so it waits until somebody looks
    override val beforeMeter = PcmLevelMeter().apply { spectrumEnabled = false }
    override val afterMeter = PcmLevelMeter().apply { spectrumEnabled = false }
    @Volatile override var visualizer: VisualizerController? = null

    private val commands = ConcurrentLinkedQueue<() -> Unit>()
    private val loader = Executors.newCachedThreadPool(daemon("aurora-audio-loader"))
    private val control = Executors.newSingleThreadExecutor(daemon("aurora-audio-control"))
    private val watch = ReadWatch()
    private val outputWatch = OutputWatch(config.silentOutputMs * 1_000_000)
    private val chains = List(2) { DspChain() }
    private val decks = Array(2) { Deck(chains[it], watch, { pace }) { this.config.replayGain } }
    private val beforeTap = FloatTap(beforeMeter)
    private val proofs = EngineProof(::deliver)
    override val proof: StateFlow<ProofTarget> get() = proofs.target
    private val encoder = PcmOutputEncoder()
    private val negotiator = OutputNegotiator(backend)
    private val queue = PlaybackQueue(random)
    private val markers = ArrayDeque<Marker>()
    private val skipped = HashSet<Long>()
    private val bytes = ByteArray(BLOCK_FRAMES * 2 * 4)
    private val bytesView = ByteBuffer.wrap(bytes)
    private val vizChunk = FloatArray(512)
    private val master = MasterGain()
    @Volatile private var hardwareDb: Double? = null
    private val hardwareVolume: HardwareVolumeDriver = HardwareVolumeDriver(
        softwareGain = { master.volume = it },
        onLevel = { db ->
            hardwareDb = db
            deliver {
                // a dac that took longer to answer than the music waited
                if (dopAtFullOnly && hardwareVolume.active) askDopAgain()
                publish()
            }
        },
        onDacChange = { gain ->
            chains.forEach { it.engine.relativeVolume = gain }
            emit(EngineEvent.HardwareVolumeChanged(gain.toFloat()))
            deliver { publish() }
        },
        next = { if (output == null || sharedBriefly) nextDeviceId() else null },
    )
    @Volatile private var wholeSongs = false
    @Volatile private var closed = false
    @Volatile private var audioThread: Thread? = null
    @Volatile private var reportChain: DspChain? = null

    private var playWhenReady = false
    private var phase = EnginePhase.IDLE
    private var error: PlaybackFailure? = null
    private var speed = 1f
    private var pitch = 0
    private var keepPitch = false
    // what the three above come to
    private var pace = Pace.NONE
    @Volatile private var requestedDevice: String? = null
    private var exclusive = false
    @Volatile private var sharedBriefly = false
    @Volatile private var deviceFallback: String? = null
    private var exclusiveBlocked: String? = null
    // when exclusive mode was refused last, 0 once it worked or another device was chosen
    private var refusedAt = 0L
    private var lastFallback: String? = null
    // the device would not take dsd as it is, or its volume is only turned down in the samples, until something about it changes
    private var dopRefused = false
    private var dopAtFullOnly = false
    // the next load asks anew whether a song that is open already goes out as dsd
    private var dopAsksAgain = false
    private var dopMarker = FIRST_MARKER
    @Volatile private var output: AudioOutput? = null
    private var negotiated: NegotiatedOutput? = null
    private var openedFor: String? = null
    private var openedBufferMs = 0
    // a song that is ready while its device is not: another program still has it, or the default one was unplugged and
    // the system has not named the next one yet
    private var held: Held? = null
    private var heldSince = 0L
    private var idleSince = 0L
    private var mixBlock = AudioBlock(AudioStreamFormat(48_000, ChannelLayout.STEREO), BLOCK_FRAMES)
    private var frameBytes = 8
    private var running = false
    private var primary: Deck? = null
    private var fading: Deck? = null
    private var crossfade: Crossfade? = null
    private var heardMarker: Marker? = null
    private var renderMarker: Marker? = null
    // the song whose loudness counts, and whether its first sound is still to come
    private var countedSong = 0L
    private var songStarts = false
    private var load: Load? = null
    private var prepared: Prefetch? = null
    private var pendingReopen: PendingStart? = null
    private var streamFrames = 0L
    // an exclusive device was just opened, and its silence, sound and fade-in begin at these frames of the stream
    private var settles = false
    private var silenceLeft = 0L
    private var soundFrom = 0L
    private var rampFrom = -1L
    private var starvedSince = 0L
    private var guard: OverlapGuard? = null
    private var pendingOffset = 0
    private var pendingLength = 0
    private var lastStatus: OutputStatus? = null
    private var statusAt = 0L
    private var silentOutputs = 0
    private var dropouts: Long? = null
    private var seenUnderruns = 0L
    private var realtimeRefused = false
    private var lastHeard = 0L
    private var lastPositionMs = 0L
    private var contentEnded = false
    private var endError: PlaybackFailure? = null
    private var stalled = false
    private var restartPending = false
    private var failures = 0
    // what was heard when the last song failed; that it goes on playing says nothing about the songs after it
    private var failedWhile = 0L
    // how often in a row a stream was asked for again since one last played on
    private var lostTries = 0
    private var broken: BrokenStream? = null
    private var pausedAt = 0L
    private var pausedVolume = 1.0
    private var blockUnity = true
    private var lastQuantized = false
    private var sleepPauseAt = -1L
    private var beforeRate = 0
    // the fades of the volume are counted in frames of this rate
    private var fadeRate = 48_000
    private var vizFill = 0
    private var publishedAt = 0L
    private var awake = false
    private var successorKey = -1L
    private var successorVersion = -1L
    private var successorSkips = -1
    private var skipVersion = 0
    private var successorValue: QueueEntry? = null
    @Volatile private var listener: AutoCloseable = AutoCloseable {}

    init {
        // enumeration can be slow, keep it off the caller's thread; close() queues behind it
        control.execute {
            mutableOutputs.value = runCatching { backend.devices() }.getOrDefault(emptyList())
            post { publish() }
            listener = runCatching { backend.listen { event -> post { onDevice(event) } } }.getOrElse { AutoCloseable {} }
        }
        audioThread = Thread(::run, "aurora-audio").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    override fun setQueue(songs: List<Song>, startIndex: Int, startPositionMs: Long, play: Boolean) {
        val copy = songs.toList()
        post {
            stopAudio()
            cancelPrefetch()
            queue.set(copy, startIndex)
            resetFailures()
            error = null
            playWhenReady = play && queue.size > 0
            if (playWhenReady) allowExclusiveAgain()
            if (queue.size > 0) restart(queue.index, startPositionMs, TransitionReason.QUEUE_CHANGED)
            else emptied()
        }
    }

    override fun insert(index: Int, songs: List<Song>) {
        val copy = songs.toList()
        edit { queue.insert(index, copy) }
    }

    override fun append(songs: List<Song>) {
        val copy = songs.toList()
        edit { queue.append(copy) }
    }

    override fun fill(songs: List<Song>) {
        val copy = songs.toList()
        edit { queue.fill(copy) }
    }

    override fun move(from: Int, to: Int) = edit { if (from in 0 until queue.size && to in 0 until queue.size) queue.move(from, to) }

    override fun remove(fromIndex: Int, toIndex: Int) = edit { queue.remove(fromIndex, toIndex) }

    override fun replace(index: Int, song: Song) = edit { if (index in 0 until queue.size) queue.replace(index, song) }

    override fun clear() = post {
        stopAudio()
        cancelPrefetch()
        queue.clear()
        emptied()
    }

    override fun seekTo(index: Int, positionMs: Long) = post {
        if (index !in 0 until queue.size) return@post
        resetFailures()
        if (playWhenReady) allowExclusiveAgain()
        seekInternal(index, positionMs)
    }

    // a seek would reuse the open stream, so the entry is renewed first; restarting it straight away, before any
    // reconcile, keeps the swap from reading as the current track being removed, and without a transition event
    // history and scrobbling see the same song carrying on
    override fun reload(index: Int) = post {
        if (index !in 0 until queue.size) return@post
        val current = heardMarker?.entry?.uid == queue[index].uid
        queue.renew(index)
        if (!current) {
            reconcile()
            publish()
            return@post
        }
        resetFailures()
        restart(index, 0, null)
    }

    // like reload, but with another song in the entry's place and the position kept
    override fun swap(index: Int, song: Song, positionMs: Long) = post {
        if (index !in 0 until queue.size) return@post
        val old = queue[index].uid
        val current = heardMarker?.entry?.uid == old
        queue.replace(index, song)
        if (queue[index].uid == old) queue.renew(index)
        if (!current) {
            reconcile()
            publish()
            return@post
        }
        resetFailures()
        restart(index, positionMs, null)
    }

    override fun seekTo(positionMs: Long) = post {
        val index = heardMarker?.let { queue.indexOf(it.entry.uid) } ?: -1
        if (index < 0) return@post
        resetFailures()
        seekInternal(index, positionMs)
    }

    override fun next() = post {
        val index = queue.next(queue.index, auto = false)
        if (index < 0) return@post
        resetFailures()
        seekInternal(index, 0)
    }

    override fun previousItem() = post {
        val index = queue.previous(queue.index)
        if (index < 0) return@post
        resetFailures()
        seekInternal(index, 0)
    }

    override fun play() = post {
        if (queue.size == 0) return@post
        val starts = !playWhenReady || phase == EnginePhase.ENDED
        // what waits in the buffer has the old volume, and a device that was let go of has to be taken again
        val fresh = starts && (allowExclusiveAgain() || output == null || streamFrames > 0 && hardwareVolume.gain != pausedVolume)
        playWhenReady = true
        resetFailures()
        val waited = pausedAt != 0L && System.nanoTime() - pausedAt > STATION_KEEPS_NANOS
        pausedAt = 0
        val track = primary?.track
        when {
            phase == EnginePhase.ENDED -> restart(queue.index, 0, TransitionReason.SEEK)
            phase == EnginePhase.IDLE && load == null && primary == null ->
                restart(queue.index.coerceAtLeast(0), heardMarker?.startMs ?: 0, null)
            // a station hangs up on a listener who stops reading, and what is left of it is old by now
            waited && track?.live == true -> {
                track.interrupt.set(true)
                restartAtHeard()
            }
            fresh && track != null -> restartAtHeard()
            else -> {
                load?.askNow()
                publish()
            }
        }
    }

    override fun pause() = post {
        pauseInternal()
        // some drivers never ask for data again when a stopped exclusive stream restarts, so resume like a seek
        if (output?.exclusive == true) restartAtHeard()
        publish()
    }

    override fun stop() = post {
        stopAudio()
        master.endSleep()
        master.cancelWake()
        playWhenReady = false
        phase = EnginePhase.IDLE
        error = null
        publish()
    }

    override fun setRepeat(mode: RepeatMode) = edit { queue.repeat = mode }

    override fun setShuffle(target: ShuffleTarget, originalOrder: List<String>?) {
        val order = originalOrder?.toList()
        edit { queue.setShuffle(target, order) }
    }

    override fun setSpeed(speed: Float, pitch: Int) = post {
        this.speed = speed.coerceIn(0.5f, 2f)
        this.pitch = pitch.coerceIn(-MAX_PITCH, MAX_PITCH)
        takePace()
    }

    override fun setKeepPitch(keep: Boolean) = post {
        keepPitch = keep
        takePace()
    }

    private fun takePace() {
        val before = pace
        pace = Pace.of(speed.toDouble(), pitch, keepPitch)
        if (pace != before && pace == Pace.NONE) offerDopAgain()
        if (pace != before && primary != null) restartAtHeard() else publish()
        prepareNextStage()
    }

    override val volume: Float get() = hardwareVolume.gain.toFloat()

    override fun setVolume(volume: Float, unmute: Boolean) {
        val value = volume.coerceIn(0f, 1f).toDouble()
        chains.forEach { it.engine.relativeVolume = value }
        hardwareVolume.setGain(value, unmute)
        // the gain is set already, a read that waits for the network may go on waiting
        deliver { publish() }
    }

    override fun calibrate(fullScaleDb: Double?) {
        val level = if (fullScaleDb == null || master.volume <= 0) Double.NaN else fullScaleDb + 20 * kotlin.math.log10(master.volume)
        chains.forEach { it.engine.fullScaleDb = level }
    }

    override fun sleepFade(fadeMs: Int) = post {
        if (fadeMs > 0 && playWhenReady && phase != EnginePhase.IDLE && phase != EnginePhase.ENDED) {
            fadeRate = outputRate()
            master.sleepFade(framesFor(fadeMs))
        }
        else {
            sleepPauseAt = -1
            master.endSleep()
        }
        publish()
    }

    override fun wakeFade(fadeMs: Int) = post {
        fadeRate = outputRate()
        master.wakeFade(if (fadeMs <= 0) 0 else framesFor(fadeMs))
        publish()
    }

    override fun playWhole(on: Boolean) { wholeSongs = on }

    override fun configure(config: EngineConfig) {
        val previous = this.config
        this.config = config
        if (previous.hardwareVolume != config.hardwareVolume) post {
            // samples already buffered carry the old gain, so the stream restarts instead of riding the switch
            val reopen = output?.exclusive == true
            if (reopen) closeOutput()
            if (!config.hardwareVolume) hardwareVolume.release()
            dopAtFullOnly = false
            if (reopen) restartAtHeard()
        }
        if (previous.dop != config.dop) post {
            askDopAgain()
            if (((primary?.track ?: held?.track)?.info?.dsdRate ?: 0) > 0) restartAtHeard()
        }
        if (previous.outputRatePolicy == config.outputRatePolicy && previous.bufferMs == config.bufferMs) return
        post {
            if (output == null) proofs.closed()
            val deck = primary
            val track = deck?.track
            val format = deck?.takeUnless { it.raw }?.chain?.format
            if (output != null && track != null && (previous.bufferMs != config.bufferMs || !compatibleOutput(track))) {
                closeOutput()
                restartAtHeard()
            } else if (format != null && listOfNotNull(deck.stage?.quality, format.policy.resampler.takeIf { format.resampling }).any { it != config.outputRatePolicy.resampler }) {
                restartAtHeard()
            } else {
                format?.let { deck.chain.continueWith(it.copy(policy = config.outputRatePolicy)) }
                publish()
            }
        }
    }

    override fun setOutput(deviceId: String?, exclusive: Boolean, briefly: Boolean) = post {
        // asked for again, as when something else shares it for a while, an unplugged device stays replaced
        if (deviceId != requestedDevice) deviceFallback = null
        requestedDevice = deviceId
        this.exclusive = exclusive
        sharedBriefly = briefly
        unblockExclusive()
        negotiator.clear()
        closeOutput()
        if (exclusive || briefly) hardwareVolume.lend(shared = briefly) else hardwareVolume.release()
        restartAtHeard()
    }

    override fun applyDsp(settings: DspChainSettings) {
        val params = settings.audio.dspParams(settings.mono)
        synchronized(chains) { chains.forEach { it.engine.applySettings(settings, params) } }
    }

    override fun setLegacyImpulse(impulse: ImpulseResponse?, makeupDb: Float) {
        synchronized(chains) { chains.forEach { it.engine.setImpulse(impulse, makeupDb) } }
    }

    override fun setRackImpulses(impulses: Map<String, ImpulseResponse>) {
        synchronized(chains) { chains.forEach { it.engine.setRackImpulses(impulses) } }
    }

    override fun setReverb(prefs: com.aurora.music.data.ReverbPrefs) {
        synchronized(chains) { chains.forEach { it.engine.reverbSettings = prefs } }
    }

    override fun dspReport(): DspChainReport? = reportChain?.report()

    override fun rackMeters(): List<RackNodeMeter> = reportChain?.engine?.rackMeters().orEmpty()

    override fun close() {
        if (closed) return
        closed = true
        audioThread?.let {
            LockSupport.unpark(it)
            it.join(2_000)
        }
        loader.shutdownNow()
        hardwareVolume.close()
        control.execute {
            runCatching { listener.close() }
            runCatching { backend.keepAwake(false) }
        }
        control.shutdown()
        control.awaitTermination(1, TimeUnit.SECONDS)
    }

    private fun post(command: () -> Unit) {
        watch.interruptIfStalled(STALLED_READ_NANOS)
        deliver(command)
    }

    private fun deliver(command: () -> Unit) {
        if (closed) return
        commands += command
        audioThread?.let(LockSupport::unpark)
    }

    private fun edit(change: () -> Unit) = post {
        change()
        reconcile()
        publish()
    }

    private fun run() {
        while (!closed) {
            try {
                while (true) (commands.poll() ?: break).invoke()
                if (restartPending) {
                    restartPending = false
                    restartAtHeard()
                }
                val now = System.nanoTime()
                refreshStatus(now)
                advanceTimeline(now)
                askAgain(now)
                openAgain(now)
                letGo(now)
                if (phase == EnginePhase.READY && primary?.takeIf { it.raw }?.track?.let(::staysRaw) == false) restartAtHeard()
                val busy = pump()
                if (playWhenReady) maybePrefetch(now)
                if (playWhenReady && phase != EnginePhase.IDLE && now - publishedAt >= PUBLISH_NANOS) publish()
                if (!busy && commands.isEmpty()) {
                    LockSupport.parkNanos(this, if (playWhenReady && phase != EnginePhase.IDLE) ACTIVE_PARK_NANOS else IDLE_PARK_NANOS)
                }
            } catch (e: Throwable) {
                AppLog.e(TAG, "Playback engine failure", e)
                runCatching { stopWithError(PlaybackFailure(PlaybackFailure.Kind.OUTPUT, e.message ?: e.javaClass.simpleName)) }
            }
        }
        runCatching {
            stopAudio()
            closeOutput()
            cancelPrefetch()
        }
    }

    private fun seekInternal(index: Int, positionMs: Long) {
        val entry = queue[index]
        val request = load
        val heard = heardMarker
        if (request != null && request.entry.uid == entry.uid && heard?.entry?.uid == entry.uid) {
            val target = positionMs.coerceAtLeast(0)
            request.positionMs = target
            request.goesOn = false
            request.askNow()
            heardMarker = heard.frozenAt(target)
            emit(EngineEvent.Discontinuity(entry, heard.startMs, target))
            publish()
            return
        }
        restart(index, positionMs, TransitionReason.SEEK)
    }

    private fun restart(index: Int, positionMs: Long, reason: TransitionReason?, afterMs: Long = 0) {
        val entry = queue.entries.getOrNull(index) ?: return
        restartPending = false
        val reuse = detachTrack(entry.uid)
        stopAudio()
        val previous = heardMarker
        val same = previous?.entry?.uid == entry.uid
        val start = positionMs.coerceAtLeast(0)
        queue.select(index)
        heardMarker = Marker(0, entry, start, 0.0, if (same) previous!!.durationMs else songDurationMs(entry.song),
            previous?.info?.takeIf { same }, previous?.decoderName?.takeIf { same }, null, proof = previous?.proof?.takeIf { same })
        if (reason != null) {
            if (same) emit(EngineEvent.Discontinuity(entry, previous!!.startMs, start))
            else emit(EngineEvent.Transition(previous?.entry, entry, reason, previous?.startMs))
        }
        error = null
        if (master.sleepFinished) {
            master.endSleep()
            playWhenReady = false
        }
        startLoad(entry, start, reuse, goesOn = reason == null, afterMs)
        publish()
    }

    private fun restartAtHeard() {
        quieten()
        val entry = heardMarker?.entry ?: return publish()
        val index = queue.indexOf(entry.uid)
        if (index < 0 || phase == EnginePhase.ENDED || phase == EnginePhase.IDLE && load == null && primary == null) return publish()
        restart(index, heardPositionMs(), null)
    }

    private fun reopenAtHeard() {
        closeOutput()
        restartAtHeard()
    }

    private fun emptied() {
        val previous = heardMarker
        heardMarker = null
        phase = EnginePhase.IDLE
        if (previous != null) emit(EngineEvent.Transition(previous.entry, null, TransitionReason.QUEUE_CHANGED, previous.startMs))
        publish()
    }

    private fun reconcile() {
        val heard = heardMarker?.entry
        if (heard == null) {
            val current = queue.current ?: return
            heardMarker = Marker(0, current, 0, 0.0, songDurationMs(current.song), null, null, null)
            emit(EngineEvent.Transition(null, current, TransitionReason.QUEUE_CHANGED, null))
            return
        }
        if (queue.indexOf(heard.uid) < 0) return currentRemoved()
        if (phase == EnginePhase.ENDED) {
            successorOf(heard)?.let { restart(queue.indexOf(it.uid), 0, TransitionReason.AUTO) }
            return
        }
        var expected: QueueEntry = heard
        for (i in 0 until markers.size) {
            val marker = markers[i]
            if (marker.reason == null && marker.entry.uid == expected.uid) continue
            if (successorOf(expected)?.uid != marker.entry.uid) return restartAtHeard()
            expected = marker.entry
        }
        val waiting = primary?.pending?.track?.entry ?: pendingReopen?.track?.entry ?: held?.takeIf { it.reason != null }?.track?.entry
        if (waiting != null && successorOf(expected)?.uid != waiting.uid) return restartAtHeard()
        val slot = prepared ?: return
        val render = primary?.track?.entry ?: return
        if (successorOf(render)?.uid != slot.entry.uid) cancelPrefetch()
    }

    private fun currentRemoved() {
        if (queue.size == 0) {
            stopAudio()
            cancelPrefetch()
            return emptied()
        }
        if (queue.removedPastEnd || phase == EnginePhase.IDLE && load == null && primary == null) {
            stopAudio()
            val previous = heardMarker
            val current = checkNotNull(queue.current)
            heardMarker = Marker(0, current, 0, 0.0, songDurationMs(current.song), null, null, null)
            emit(EngineEvent.Transition(previous?.entry, current, TransitionReason.QUEUE_CHANGED, previous?.startMs))
            if (queue.removedPastEnd && phase != EnginePhase.IDLE) {
                phase = EnginePhase.ENDED
                emit(EngineEvent.Ended)
            }
            return
        }
        restart(queue.index, 0, TransitionReason.QUEUE_CHANGED)
    }

    private fun detachTrack(uid: Long): OpenTrack? {
        for (deck in decks) {
            val track = deck.track ?: continue
            if (track.entry.uid == uid && !track.interrupt.get()) return deck.detach()
        }
        held?.takeIf { it.track.entry.uid == uid }?.let {
            held = null
            return it.track
        }
        val slot = prepared ?: return null
        if (slot.entry.uid != uid) return null
        val track = slot.result?.getOrNull() ?: return null
        prepared = null
        return track
    }

    private fun stopAudio() {
        heardMarker = heardMarker?.let { it.frozenAt(positionOf(it, lastHeard)) }
        crossfade = null
        fading = null
        setPrimary(null)
        for (deck in decks) deck.release()
        pendingReopen?.track?.close()
        pendingReopen = null
        held?.track?.close()
        held = null
        heldSince = 0
        cancelLoad()
        resetStream()
    }

    private fun resetStream() {
        // the dac's silence was cut short, so the next start plays it again
        if (output != null && lastHeard < soundFrom) settles = true
        output?.let { runCatching { it.flush() } }
        proofs.restart()
        running = false
        streamFrames = 0
        soundFrom = 0
        silenceLeft = 0
        rampFrom = -1
        starvedSince = 0
        guard = null
        pendingOffset = 0
        pendingLength = 0
        lastHeard = 0
        lastStatus = null
        markers.clear()
        renderMarker = null
        beforeMeter.jump()
        afterMeter.jump()
        contentEnded = false
        endError = null
        broken = null
        stalled = false
        sleepPauseAt = -1
        encoder.reset()
    }

    private fun startLoad(entry: QueueEntry, positionMs: Long, reuse: OpenTrack?, goesOn: Boolean, afterMs: Long) {
        cancelLoad()
        val dop = offersDop()
        val stale = if (reuse == null) false else if (reuse.raw) !goesRaw(reuse) else dopAsksAgain && dop && reuse.info.dsdRate > 0
        dopAsksAgain = false
        if (stale) reuse?.close()
        val request = Load(entry, positionMs, reuse.takeUnless { stale }, goesOn, dop, pace)
        load = request
        phase = EnginePhase.BUFFERING
        if (afterMs > 0 && request.track == null) request.askIn(afterMs) else submit(request)
    }

    private fun cancelLoad() {
        val request = load ?: return
        load = null
        request.cancel()
    }

    private fun submit(request: Load) {
        loader.execute {
            val result = runCatching { prepare(request).also { PaceStage.prepare(it.rate, request.pace, config.outputRatePolicy.resampler) } }
            val online = result.isSuccess || networkUp()
            if (closed) result.getOrNull()?.close() else deliver { onLoaded(request, online, result) }
        }
    }

    private fun askAgain(now: Long) {
        val request = load ?: return
        if (request.askAt == 0L || now - request.askAt < 0) return
        request.askAt = 0
        submit(request)
    }

    private fun prepare(request: Load): OpenTrack {
        request.track?.let { reuse ->
            try {
                // what was decoded but not heard yet is not worth a new stream
                val slack = if (request.goesOn) UNHEARD_MS else 0
                if (reuse.position(slack) { frameOf(request.positionMs, reuse.rate) }) {
                    reuse.readAhead()
                    return reuse
                }
            } catch (_: DecoderException) {
            }
            reuse.close()
        }
        while (true) {
            val track = open(request.entry, request.renewed(), request.dop)
            try {
                if (track.position { frameOf(request.positionMs, track.rate) }) {
                    // the song played there before, so this time the connection broke on the way
                    if (request.goesOn && track.fellShort) throw StreamCutException("The stream broke off")
                    track.readAhead()
                    return track
                }
            } catch (e: Exception) {
                track.close()
                throw e
            }
            track.close()
        }
    }

    private fun open(entry: QueueEntry, interrupt: AtomicBoolean, dop: Boolean): OpenTrack {
        val stream = resolver.resolve(entry.song)
        val http = HttpOptions(stream.headers, stream.userAgent, patient = false, live = entry.song.isStation())
        var target: DopTarget? = null
        val decoder = openSong(stream.url, http, interrupt) { bitRate ->
            if (dop && bitRate <= DOP_MAX_BIT_RATE) {
                val deviceId = activeDeviceId()
                target = runCatching { backend.dopEncoding(deviceId, bitRate / 16) }.getOrNull()?.let { DopTarget(deviceId, it) }
            }
            target != null
        }
        return OpenTrack(entry, decoder, interrupt, loader, target)
    }

    // whether dsd may go out as it is as far as the engine knows. The volume may turn out to be the device's own
    private fun offersDop(): Boolean = config.dop && exclusive && exclusiveBlocked == null && !dopRefused && pace == Pace.NONE && !master.fading &&
        hardwareVolume.gain.let { it == 1.0 || it > 0 && config.hardwareVolume && !dopAtFullOnly }

    private fun goesRaw(track: OpenTrack) = offersDop() && track.dop?.deviceId == activeDeviceId()

    // what is in the way of the bits is remembered, so that the song comes back as pcm
    private fun staysRaw(track: OpenTrack): Boolean {
        if (output != null && master.volume != 1.0) if (hardwareVolume.gain == 1.0) dopRefused = true else dopAtFullOnly = true
        return goesRaw(track)
    }

    private fun askDopAgain() {
        dopRefused = false
        dopAtFullOnly = false
        offerDopAgain()
    }

    private fun offerDopAgain() {
        dopAsksAgain = true
        // one that is still being opened may turn out to be dsd
        if (config.dop && prepared?.result?.getOrNull()?.info?.dsdRate != 0) cancelPrefetch()
    }

    // opened for a device that takes its bits, and now they can't go there
    private fun openAnew(track: OpenTrack, reason: TransitionReason?) {
        val index = queue.indexOf(track.entry.uid)
        val positionMs = track.startFrame * 1000 / track.rate
        track.close()
        if (index < 0) publish() else restart(index, positionMs, reason)
    }

    private fun onLoaded(request: Load, online: Boolean, result: Result<OpenTrack>) {
        if (load !== request) {
            result.getOrNull()?.close()
            return
        }
        val track = result.getOrElse {
            request.track = null
            val wait = patience(it, online, station = request.onAir)
            if (wait != null) {
                request.askIn(wait)
                if (lostTries == SAY_LOST_AT && playWhenReady) emit(EngineEvent.ConnectionLost(request.entry))
                return
            }
            load = null
            return loadFailed(request.entry, it)
        }
        request.track = track
        if (!track.isAt(frameOf(request.positionMs, track.rate))) return submit(request)
        load = null
        // dop was allowed while the song was being opened for pcm
        if (dopAsksAgain && !track.raw && track.info.dsdRate > 0 && offersDop()) return startLoad(request.entry, request.positionMs, track, request.goesOn, 0)
        begin(track, null)
    }

    // how long to wait before asking again for a stream that is only out of reach, or null when it can't be played.
    // The count runs on over the next songs, so a server that stays away holds the queue up only once
    private fun patience(error: Throwable, online: Boolean, station: Boolean = false): Long? {
        val lost = station || LostConnection.isConnectionLoss(error)
        val busy = !lost && isServerBusy(error)
        if (busy && lostTries >= BUSY_TRIES) return null
        val wait = LostConnection.retryDelayMs(error, lostTries + 1, online = !station && (online || !lost), status = if (busy) 503 else null)
        if (wait != null) lostTries++
        return wait
    }

    private fun loadFailed(entry: QueueEntry, cause: Throwable) {
        val kind = if (cause is UnsupportedStreamException) PlaybackFailure.Kind.UNSUPPORTED_SOURCE else PlaybackFailure.Kind.SOURCE_UNAVAILABLE
        val untrusted = generateSequence(cause) { it.cause }.any { it.isUntrustedCertificate() }
        val why = if (untrusted) appString(R.string.server_certificate_untrusted) else cause.message
        val failure = PlaybackFailure(kind, why ?: appString(R.string.text_the_track_could_not_be_opened_5719af))
        failed(entry, failure)
        val next = nextPlayable(queue.indexOf(entry.uid))
        val book = entry.song.spokenPart?.itemId
        val moveOn = next >= 0 && PlaybackRecovery.mayMoveOn(playWhenReady, queue.repeat == RepeatMode.ONE,
            sameBook = book != null && queue[next].song.spokenPart?.itemId == book)
        if (!moveOn || failures >= config.maxConsecutiveFailures) return stopWithError(failure)
        restart(next, 0, TransitionReason.SEEK)
    }

    private fun nextPlayable(from: Int): Int {
        var candidate = queue.next(from, auto = false)
        var guard = queue.size
        while (candidate >= 0 && queue[candidate].uid in skipped && guard-- > 0) candidate = queue.next(candidate, auto = false)
        return candidate.takeIf { it >= 0 && queue[it].uid !in skipped } ?: -1
    }

    private fun begin(track: OpenTrack, reason: TransitionReason?) {
        for (deck in decks) deck.release()
        crossfade = null
        fading = null
        if (track.raw && !goesRaw(track)) return openAnew(track, reason)
        if (!ensureOutput(track)) {
            if (track.raw && !offersDop()) return openAnew(track, reason)
            if (heldSince == 0L) return track.close()
            held = Held(track, reason, System.nanoTime() + OPEN_AGAIN_NANOS)
            phase = EnginePhase.BUFFERING
            return publish()
        }
        if (track.raw && !staysRaw(track)) return openAnew(track, reason)
        val format = if (track.raw) null else chainFormatOrNull(track)
        if (format == null && !track.raw) {
            track.close()
            return loadFailed(track.entry, UnsupportedStreamException(unsupportedRate()))
        }
        resetStream()
        val deck = decks[0]
        deck.tap = beforeTap
        deck.proof = proofs
        if (settles) {
            settles = false
            soundFrom = outputRate().toLong() * times.settleMs / 1000
            silenceLeft = soundFrom
        }
        val latency = deck.start(track, format, soundFrom)
        setPrimary(deck)
        if (format != null) {
            if (track.startsInside && times.rampMs > 0) rampFrom = soundFrom + latency
            decks[1].chain.configure(format)
        }
        addMarker(deck, latency, track, reason)
        phase = EnginePhase.READY
        publish()
    }

    private fun ensureOutput(track: OpenTrack): Boolean {
        val deviceId = activeDeviceId()
        val wanted = try { negotiate(deviceId, track) } catch (e: Exception) { negotiator.shared(deviceId, e.message) }
        val current = output
        if (current != null && openedFor == deviceId && openedBufferMs == config.bufferMs && fits(current, wanted) &&
            current.encoding.validBits >= wanted.encoding.validBits) {
            negotiated = wanted.copy(encoding = current.encoding)
            return true
        }
        // no other program is heard on an exclusive device, so it is only taken once there is something to play
        if (wanted.exclusive && !playWhenReady) {
            closeOutput()
            negotiated = wanted
            return true
        }
        return openOutput(wanted, deviceId, track)
    }

    private fun openAgain(now: Long) {
        val song = held ?: return
        if (playWhenReady && now - song.at < 0) return
        held = null
        negotiator.forget(activeDeviceId())
        begin(song.track, song.reason)
    }

    private fun letGo(now: Long) {
        val needed = playWhenReady && phase != EnginePhase.ENDED && phase != EnginePhase.IDLE
        if (needed || output?.exclusive != true) {
            // closed already, as for a song that waits for the network: other programs would play at the music's level
            if (output == null && hardwareVolume.active) hardwareVolume.lend()
            idleSince = now
            return
        }
        if (now - idleSince < times.releaseMs * 1_000_000) return
        val format = negotiated
        closeOutput(resting = true)
        negotiated = format
        hardwareVolume.lend()
        publish()
    }

    private fun negotiate(deviceId: String?, track: OpenTrack): NegotiatedOutput {
        val blocked = exclusiveBlocked
        track.dop?.let { return NegotiatedOutput(deviceId, true, track.rate, it.encoding, dop = true) }
        return if (exclusive && blocked != null) negotiator.shared(deviceId, blocked)
        else negotiator.negotiate(deviceId, exclusive, track.rate, config.outputRatePolicy, deep = track.precision == SamplePrecision.PCM_SIGNED_32)
    }

    private fun compatibleOutput(track: OpenTrack): Boolean {
        val current = output ?: return false
        return fits(current, try { negotiate(activeDeviceId(), track) } catch (e: Exception) { return false })
    }

    // an exclusive stream stays for a song of another depth, opening it again would cost a gap
    private fun fits(current: AudioOutput, wanted: NegotiatedOutput) = current.exclusive == wanted.exclusive && current.dop == wanted.dop &&
        current.sampleRate == wanted.sampleRate && (current.exclusive || current.encoding == wanted.encoding)

    private fun openOutput(wanted: NegotiatedOutput, deviceId: String?, track: OpenTrack): Boolean {
        closeOutput()
        var chosen = wanted
        val bufferMs = config.bufferMs
        fun open(format: NegotiatedOutput) = if (!format.dop) backend.open(format.deviceId, format.exclusive, format.sampleRate, format.encoding, bufferMs)
            else backend.openDop(format.deviceId, format.sampleRate, format.encoding, bufferMs).also {
                // in any other format the bits would be noise
                if (it.dop && it.sampleRate == format.sampleRate && it.encoding == format.encoding) return@also
                it.close()
                throw OutputException("The device changed the format of a DSD stream", false)
            }
        val opened = try {
            open(wanted)
        } catch (e: Exception) {
            if (deviceId != null && (e as? OutputException)?.deviceInvalidated == true && vanished(deviceId)) {
                heldSince = 0
                deviceGone(deviceId)
                return false
            }
            if (worthWaiting(e, wanted)) return false
            if (wanted.dop) {
                // in use by another program it takes nothing at all, and the song needn't wait for it a second time
                if (backend.busyMs(e) > 0) blockExclusive(e) else dopRefused = true
                return false
            }
            if (!wanted.exclusive) return outputMissing(e, wanted)
            // while another program had the device its formats were only a guess
            negotiator.forget(deviceId)
            val other = runCatching { negotiate(deviceId, track) }.getOrNull()
                ?.takeIf { it.exclusive && (it.sampleRate != wanted.sampleRate || it.encoding != wanted.encoding) }
            val second = other?.let { runCatching { open(it) }.getOrNull() }
            if (other != null && second != null) {
                chosen = other
                second
            } else {
                chosen = negotiator.shared(deviceId, blockExclusive(e))
                try { open(chosen) } catch (shared: Exception) {
                    return if (worthWaiting(shared, chosen)) false else outputMissing(shared, chosen)
                }
            }
        }
        heldSince = 0
        if (chosen.exclusive) refusedAt = 0
        chosen.fallbackReason?.takeIf { it != lastFallback }?.let { emit(EngineEvent.OutputFallback(it)) }
        lastFallback = chosen.fallbackReason
        output = opened
        settles = chosen.exclusive
        negotiated = chosen
        if (opened.sampleRate != chosen.sampleRate || opened.encoding != chosen.encoding) {
            // a device that was in use can't say what it takes, and then opens in the format that is closest to the one asked for
            negotiated = chosen.copy(sampleRate = opened.sampleRate, encoding = opened.encoding)
            negotiator.forget(deviceId)
        }
        dopMarker = FIRST_MARKER
        master.rescale(opened.sampleRate.toDouble() / fadeRate)
        fadeRate = opened.sampleRate
        openedFor = deviceId
        openedBufferMs = bufferMs
        proofs.opened(opened, bufferMs)
        frameBytes = opened.encoding.bytesPerSample * 2
        if (mixBlock.format.sampleRate != opened.sampleRate) {
            mixBlock = AudioBlock(AudioStreamFormat(opened.sampleRate, ChannelLayout.STEREO), BLOCK_FRAMES)
        }
        afterMeter.configure(opened.encoding.meterEncoding, 2, opened.sampleRate)
        running = false
        lastStatus = null
        seenUnderruns = 0
        linkHardwareVolume()
        return true
    }

    private fun worthWaiting(error: Exception, wanted: NegotiatedOutput): Boolean {
        val patienceMs = when {
            // once refused, exclusive mode gets a single try each time
            wanted.exclusive -> if (refusedAt == 0L) backend.busyMs(error) else 0
            activeDeviceId() == null -> times.defaultMs
            else -> 0
        }
        val now = System.nanoTime()
        if (heldSince == 0L) heldSince = now
        if (playWhenReady && now - heldSince < patienceMs * 1_000_000) {
            negotiated = wanted
            return true
        }
        heldSince = 0
        return false
    }

    // without anything to play the device is not missed yet, and play() looks for it again
    private fun outputMissing(error: Exception, wanted: NegotiatedOutput): Boolean {
        if (playWhenReady) return failOutput(error)
        negotiated = wanted
        return true
    }

    private fun blockExclusive(error: Exception): String {
        refusedAt = System.nanoTime()
        return appString(R.string.text_exclusive_mode_is_unavailable_0de552, error.message).also { exclusiveBlocked = it }
    }

    private fun unblockExclusive() {
        exclusiveBlocked = null
        refusedAt = 0
        askDopAgain()
    }

    // the program that had the device may be done with it. Only asked when the listener starts something, since a
    // refused try costs a gap
    private fun allowExclusiveAgain(): Boolean {
        if (exclusiveBlocked == null || System.nanoTime() - refusedAt < times.refusedMs * 1_000_000) return false
        exclusiveBlocked = null
        askDopAgain()
        return true
    }

    // exclusive streams skip the system mixer, so the dac's own control stands in for software volume
    private fun linkHardwareVolume() {
        val current = output ?: return
        val deviceId = current.deviceId
        if (current.exclusive && config.hardwareVolume && deviceId != null) {
            // the dac settles before the first block renders, so the stream never starts with both gains applied
            hardwareVolume.attach(deviceId) { backend.hardwareVolume(deviceId) }?.let { runCatching { it.get(HARDWARE_VOLUME_WAIT_MS, TimeUnit.MILLISECONDS) } }
        } else if (!sharedBriefly) {
            hardwareVolume.elsewhere(deviceId)
        }
    }

    private fun closeOutput(resting: Boolean = false) {
        quieten()
        output?.let { runCatching { it.close() } }
        output = null
        proofs.closed(resting)
        negotiated = null
        settles = false
        running = false
        lastStatus = null
    }

    private fun failOutput(cause: Exception): Boolean {
        val failure = PlaybackFailure(PlaybackFailure.Kind.OUTPUT, cause.message ?: appString(R.string.text_the_audio_output_could_not_be_used_2b7767))
        emit(EngineEvent.Failed(heardMarker?.entry, failure))
        closeOutput()
        stopWithError(failure)
        return false
    }

    private fun stopWithError(failure: PlaybackFailure) {
        stopAudio()
        master.endSleep()
        playWhenReady = false
        phase = EnginePhase.IDLE
        error = failure
        resetFailures()
        publish()
    }

    private fun pauseInternal() {
        if (playWhenReady) {
            pausedAt = System.nanoTime()
            pausedVolume = hardwareVolume.gain
        }
        playWhenReady = false
        master.cancelWake()
        master.endSleep()
        sleepPauseAt = -1
        quieten()
    }

    // the device plays on for a moment until it is silent, and that counts as heard
    private fun quieten() {
        val current = output ?: return
        if (!running) return
        runCatching { current.pause() }
        running = false
        statusAt = System.nanoTime()
        lastStatus = runCatching { current.status() }.getOrNull()?.takeUnless { it.deviceInvalidated }?.also(::countDropouts)
        heard(statusAt)
        while (markers.isNotEmpty() && markers.first().let { it.frame <= lastHeard && stillFollows(it) }) cross(markers.removeFirst())
    }

    // an edit may have put another song in its place, which reconcile is about to start
    private fun stillFollows(marker: Marker): Boolean {
        val heard = heardMarker?.entry ?: return false
        return (if (marker.reason == null) heard else successorOf(heard))?.uid == marker.entry.uid
    }

    private fun refreshStatus(now: Long) {
        val current = output ?: return
        if (lastStatus != null && now - statusAt < STATUS_NANOS) return
        val status = try { current.status() } catch (e: Exception) { return }
        lastStatus = status
        statusAt = now
        realtimeRefused = status.realtimeRefused
        countDropouts(status)
        if (status.deviceInvalidated) return streamLost()
        if (status.framesPlayed >= current.sampleRate) silentOutputs = 0
        if (!outputWatch.stopped(status, now)) return
        AppLog.w(TAG, "The output has sound waiting but plays nothing, last error ${status.lastError}")
        if (++silentOutputs > MAX_OUTPUT_RETRIES) failOutput(IllegalStateException()) else reopenAtHeard()
    }

    // at the end of the content every device runs dry
    private fun countDropouts(status: OutputStatus) {
        val underruns = status.underruns ?: return
        val more = if (running && !contentEnded) (underruns - seenUnderruns).coerceAtLeast(0) else 0
        dropouts = (dropouts ?: 0) + more
        seenUnderruns = underruns
    }

    private fun heard(now: Long): Long {
        val status = lastStatus ?: return lastHeard
        var frames = status.framesPlayed
        // an output that had run dry plays nothing new until it is asked again
        if (running && status.playing) frames += minOf((now - status.positionNanos).coerceAtLeast(0) * outputRate() / 1_000_000_000L, status.framesBuffered)
        lastHeard = maxOf(lastHeard, minOf(frames, writtenFrames()))
        return lastHeard
    }

    private fun writtenFrames() = streamFrames - pendingLength / frameBytes

    private fun heardPositionMs(): Long = heardMarker?.let { positionOf(it, lastHeard) } ?: 0

    private fun advanceTimeline(now: Long) {
        val frames = heard(now)
        while (markers.isNotEmpty() && markers.first().from <= frames) cross(markers.removeFirst())
        val marker = heardMarker
        val heardMs = if (marker != null && marker.msPerFrame > 0) positionOf(marker, frames) - marker.startMs else 0
        if (failures > 0 && heardMs >= 1_000 && marker?.entry?.uid != failedWhile) resetFailures()
        if (heardMs >= PLAYED_ON_MS && broken == null) lostTries = 0
        if (sleepPauseAt in 0..frames) {
            pauseInternal()
            restartAtHeard()
            return
        }
        if (contentEnded && pendingLength == 0 && (lastStatus?.framesPlayed ?: 0) >= streamFrames) finishContent()
    }

    private fun cross(marker: Marker) {
        val previous = heardMarker
        heardMarker = marker
        val index = queue.indexOf(marker.entry.uid)
        if (index >= 0) queue.select(index)
        if (marker.reason != null) {
            val end = previous?.let { if (marker.frame >= it.frame) positionOf(it, marker.frame) else lastPositionMs }
            emit(EngineEvent.Transition(previous?.entry, marker.entry, marker.reason, end))
        }
        publish()
    }

    private fun finishContent() {
        contentEnded = false
        val reopen = pendingReopen
        if (reopen != null) {
            pendingReopen = null
            heardMarker = heardMarker?.let { it.frozenAt(positionOf(it, lastHeard)) }
            closeOutput()
            return begin(reopen.track, reopen.reason)
        }
        broken?.let { if (reopenBroken(it)) return }
        endError?.let { return stopWithError(it) }
        val next = heardMarker?.entry?.let(::successorOf)
        if (next != null) return restart(queue.indexOf(next.uid), 0, TransitionReason.AUTO)
        output?.let { runCatching { it.pause() } }
        running = false
        master.endSleep()
        phase = EnginePhase.ENDED
        emit(EngineEvent.Ended)
        publish()
    }

    private fun reopenBroken(stream: BrokenStream): Boolean {
        broken = null
        val index = queue.indexOf(stream.entry.uid)
        if (index < 0) return false
        val heard = heardMarker?.entry?.uid == stream.entry.uid
        // what was decoded has been heard by now, anything beyond it is only the effects ringing out
        val position = if (heard) minOf(heardPositionMs(), stream.positionMs) else stream.positionMs
        restart(index, position, if (heard) null else TransitionReason.AUTO, stream.afterMs)
        load?.let {
            it.goesOn = true
            it.onAir = stream.station
        }
        return true
    }

    private fun pump(): Boolean {
        val current = output ?: return false
        if (!playWhenReady || phase == EnginePhase.IDLE || phase == EnginePhase.ENDED) return false
        if (!running && (writtenFrames() >= current.sampleRate / 10 || (contentEnded || stalled || pendingLength > 0) && writtenFrames() > 0)) {
            try {
                current.resume()
                running = true
                lastStatus = null
            } catch (e: OutputException) {
                if (e.deviceInvalidated) streamLost() else failOutput(e)
                return false
            } catch (e: Exception) {
                return failOutput(e)
            }
        }
        if (pendingLength > 0) return write(current)
        if (contentEnded || primary == null) return false
        if (silenceLeft > 0) {
            queueSilence()
            return write(current)
        }
        val frames = render()
        if (frames == 0 || output !== current) return false
        encode(frames)
        return write(current)
    }

    private fun queueSilence() {
        val frames = minOf(silenceLeft, BLOCK_FRAMES.toLong()).toInt()
        pendingOffset = 0
        pendingLength = frames * frameBytes
        if (negotiated?.dop == true) for (frame in 0 until frames) putBits(frame, IDLE_WORD, IDLE_WORD)
        else bytes.fill(0, 0, pendingLength)
        proofs.silent(streamFrames, frames)
        streamFrames += frames
        silenceLeft -= frames
    }

    private fun write(current: AudioOutput): Boolean {
        val written = try {
            current.write(bytes, pendingOffset, pendingLength, WRITE_TIMEOUT_MS)
        } catch (e: OutputException) {
            if (e.deviceInvalidated) streamLost() else failOutput(e)
            return false
        } catch (e: Exception) {
            return failOutput(e)
        }
        proofs.wrote(written / frameBytes)
        pendingOffset += written
        pendingLength -= written
        return true
    }

    private fun render(): Int {
        primary?.let { if (crossfade == null) maybeBeginCrossfade(it) }
        val lead = primary ?: return 0
        service(lead)
        val tail = fading
        if (tail != null) service(tail)
        if (restartPending) return 0
        val ended = lead.finished && (tail == null || tail.finished)
        var known = when {
            tail == null -> lead.fill
            lead.finished && tail.finished -> maxOf(lead.fill, tail.fill)
            lead.finished -> tail.fill
            tail.finished -> lead.fill
            else -> minOf(lead.fill, tail.fill)
        }
        val fade = crossfade
        if (fade != null) known = minOf(known.toLong(), fade.frames - fade.elapsed).toInt()
        // the guard sees a little of what follows, up to where the overlap ends
        val frames = if (fade == null || !fade.headroom || ended || fade.elapsed + known == fade.frames) known
            else maxOf(0, known - OverlapGuard.AHEAD) / OverlapGuard.STEP * OverlapGuard.STEP
        stalled = frames == 0 && (lead.decoderEnded || starvedLong())
        if (frames == 0) {
            if (lead.finished && lead.fill == 0 && (tail == null || tail.finished && tail.fill == 0)) contentEnded = true
            return 0
        }
        starvedSince = 0
        if (lead.raw) carry(lead, frames) else mix(frames, known)
        return frames
    }

    // the network or effects that are still being prepared
    private fun starvedLong(): Boolean {
        val now = System.nanoTime()
        if (starvedSince == 0L) starvedSince = now
        return now - starvedSince > STARVED_NANOS
    }

    private fun service(deck: Deck) {
        repeat(SERVICE_ROUNDS) {
            val from = deck.streamStart + deck.produced
            deck.fill()
            val added = deck.takeDelay()
            if (added != 0 && deck === primary) {
                delayMarkers(deck, added)
                // some of what was just filled may be late already
                proofs.delayed(from, added, BLOCK_FRAMES + deck.chain.engine.rackLatencyFrames + outputRate() / GRAPH_FADES_PER_SECOND)
            }
            deck.failure?.let {
                deck.failure = null
                readFailed(deck, it)
            }
            if (restartPending || deck.fill == BLOCK_FRAMES) return
            if (deck.draining) {
                val next = deck.pending
                if (next == null || !deck.chain.isEnded) return
                addMarker(deck, deck.restartAfterDrain(gapFrames(next.track.rate)), next.track, next.reason)
                return@repeat
            }
            if (!deck.decoderEnded || !advance(deck)) return
        }
    }

    private fun readFailed(deck: Deck, cause: Exception) {
        if (cause is DecoderInterruptedException) {
            restartPending = true
            return
        }
        if (cause is StreamCutException && deck.track?.let(::isOver) == true || breaksOff(deck, cause)) return
        failed(deck.track?.entry, PlaybackFailure(PlaybackFailure.Kind.DECODE, cause.message ?: appString(R.string.text_the_track_could_not_be_decoded_3a23e8)))
    }

    // a stream that stops at the same place a second time simply ends there
    private fun isOver(track: OpenTrack) = lostTries > 0 && track.decodedMs < 1_000

    // a stream that broke off is opened again where it stopped, once everything decoded so far has played out
    private fun breaksOff(deck: Deck, cause: Exception): Boolean {
        val track = deck.track ?: return false
        if (deck === fading) return LostConnection.isConnectionLoss(cause)
        // anything else gets one more try with a fresh link, as long as the song played on since the last one
        val wait = patience(cause, online = true, station = track.live)
            ?: if (track.decoder.overHttp && track.decodedMs >= PLAYED_ON_MS) 0 else return false
        // the first time it may only be the link that has run out, so a fresh one is asked for without a wait
        broken = BrokenStream(track.entry, if (track.live) 0 else track.positionMs, if (lostTries <= 1) 0 else wait, track.live)
        track.interrupt.set(true)
        deck.endInput()
        return true
    }

    private fun failed(entry: QueueEntry?, failure: PlaybackFailure) {
        failures++
        failedWhile = heardMarker?.entry?.uid ?: 0
        if (entry != null) skipped += entry.uid
        skipVersion++
        if (failures >= config.maxConsecutiveFailures) endError = failure
        emit(EngineEvent.Failed(entry, failure))
    }

    private fun advance(deck: Deck): Boolean {
        val track = deck.track ?: return false
        // a station never ends by itself, its server only closed the connection
        if (track.live && breaksOff(deck, EOFException())) return true
        if (track.cutShort && deck !== fading && !isOver(track) && breaksOff(deck, StreamCutException("The stream broke off"))) return true
        val next = if (deck === fading || endError != null) null else successorOf(track.entry)
        if (next == null) {
            deck.endInput()
            return true
        }
        val slot = prepared
        if (slot == null || slot.entry.uid != next.uid) {
            prefetch(next)
            return false
        }
        val result = slot.result ?: return false
        prepared = null
        val incoming = result.getOrElse {
            if (LostConnection.isConnectionLoss(it)) {
                // this song plays out and the next one takes over as the one that waits for its connection
                deck.endInput()
                return true
            }
            failed(next, PlaybackFailure(if (it is UnsupportedStreamException) PlaybackFailure.Kind.UNSUPPORTED_SOURCE
                else PlaybackFailure.Kind.SOURCE_UNAVAILABLE, it.message ?: appString(R.string.text_the_track_could_not_be_opened_5719af)))
            return true
        }
        if (incoming.raw && !goesRaw(incoming)) {
            incoming.close()
            prefetch(next)
            return false
        }
        val format = if (incoming.raw) null else chainFormatOrNull(incoming)
        if (format == null && !incoming.raw) {
            incoming.close()
            failed(next, PlaybackFailure(PlaybackFailure.Kind.UNSUPPORTED_SOURCE, unsupportedRate()))
            return true
        }
        val reason = if (next.uid == track.entry.uid) TransitionReason.REPEAT else TransitionReason.AUTO
        when {
            !compatibleOutput(incoming) -> {
                pendingReopen = PendingStart(incoming, reason, format)
                deck.endInput()
            }
            format == null -> addMarker(deck, deck.switchRaw(incoming, gapFrames(incoming.rate)), incoming, reason)
            deck.canSwitchTo(incoming, format) -> addMarker(deck, deck.switchTo(incoming, format, gapFrames(incoming.rate)), incoming, reason)
            else -> {
                deck.pending = PendingStart(incoming, reason, format)
                deck.endInput()
            }
        }
        return true
    }

    private fun maybeBeginCrossfade(lead: Deck) {
        val settings = config
        if (settings.crossfadeMs <= 0 || wholeSongs || lead.raw || lead.draining || lead.decoderEnded || pendingReopen != null) return
        val track = lead.track ?: return
        val remaining = lead.remainingFrames ?: return
        val fade = minOf(framesFor(settings.crossfadeMs), lead.outputFrames(track.durationFrames) / 2)
        if (remaining > fade || remaining < framesFor(MIN_CROSSFADE_MS)) return
        val next = successorOf(track.entry) ?: return
        if (listOf(track.entry.song, next.song).any { SpokenPlayback.alone(it.id, it.spokenPart != null) }) return
        // gapless albums play straight through, crossfade only bridges different albums
        if (settings.gapless && track.entry.song.albumId.isNotBlank() && track.entry.song.albumId == next.song.albumId) return
        val slot = prepared?.takeIf { it.entry.uid == next.uid } ?: return
        val incomingTrack = slot.result?.getOrNull() ?: return
        if (!compatibleOutput(incomingTrack)) return
        val format = chainFormatOrNull(incomingTrack) ?: return
        prepared = null
        val incoming = if (decks[0] === lead) decks[1] else decks[0]
        incoming.release()
        val latency = incoming.start(incomingTrack, format, streamFrames)
        lead.tap = null
        lead.proof = null
        incoming.tap = beforeTap
        incoming.proof = proofs
        fading = lead
        setPrimary(incoming)
        crossfade = Crossfade(remaining, settings.crossfadeCurve, settings.crossfadeHeadroom)
        guard = if (settings.crossfadeHeadroom) OverlapGuard(outputRate(), BLOCK_FRAMES) else null
        addMarker(incoming, latency, incomingTrack, if (next.uid == track.entry.uid) TransitionReason.REPEAT else TransitionReason.AUTO)
    }

    private fun carry(deck: Deck, frames: Int) {
        for (frame in 0 until frames) putBits(frame, deck.out[frame * 2].toInt(), deck.out[frame * 2 + 1].toInt())
        deck.consume(frames)
        blockUnity = true
        lastQuantized = false
        pendingLength = frames * frameBytes
        pendingOffset = 0
    }

    // a frame of dop has a marker on top that changes with every frame, and the oldest bits come next
    private fun putBits(frame: Int, left: Int, right: Int) {
        val size = frameBytes / 2
        for (channel in 0..1) {
            val word = if (channel == 0) left else right
            val end = frame * frameBytes + (channel + 1) * size
            bytes[end - 1] = dopMarker.toByte()
            bytes[end - 2] = (word shr 8).toByte()
            bytes[end - 3] = word.toByte()
            if (size == 4) bytes[end - 4] = 0
        }
        dopMarker = dopMarker xor 0xff
    }

    // what lies between frames and known is only looked at
    private fun mix(frames: Int, known: Int) {
        val block = mixBlock
        block.begin(frames)
        val target = block.samples
        target.fill(0.0, 0, known * 2)
        val lead = checkNotNull(primary)
        val tail = fading
        val fade = crossfade
        var unity = fade == null
        if (fade == null) add(lead, target, 0, frames, 1.0, 1.0) else {
            overlap(fade, lead, tail, target, 0, frames)
            if (known > frames) overlap(fade, lead, tail, target, frames, known)
        }
        lead.consume(frames)
        tail?.consume(frames)
        guard?.let {
            if (fade == null && it.idle) guard = null
            else {
                it.process(target, known, frames)
                unity = false
            }
        }
        if (fade != null || guard != null || rampFrom >= 0 || proofs.blending(streamFrames)) proofs.leftOut(streamFrames, frames)
        tapVisualizer(target, frames)
        if (streamFrames == soundFrom) master.settle()
        if (!master.apply(target, frames)) unity = false
        if (rampFrom >= 0) {
            fadeIn(target, frames)
            unity = false
        }
        if (master.sleepFinished && sleepPauseAt < 0) sleepPauseAt = streamFrames + frames
        blockUnity = unity
        if (fade != null) {
            fade.elapsed += frames
            if (fade.elapsed >= fade.frames) {
                crossfade = null
                tail?.release()
                fading = null
            }
        }
    }

    // songs that have nothing in common keep their loudness this way, and the guard turns down what would not fit
    private fun overlap(fade: Crossfade, lead: Deck, tail: Deck?, target: DoubleArray, first: Int, end: Int) {
        val from = MixMath.crossfade((fade.elapsed + first).toFloat() / fade.frames, fade.curve, protected = false)
        val to = MixMath.crossfade((fade.elapsed + end).toFloat() / fade.frames, fade.curve, protected = false)
        add(lead, target, first, end, from.second.toDouble(), to.second.toDouble())
        if (tail != null) add(tail, target, first, end, from.first.toDouble(), to.first.toDouble())
    }

    private fun add(deck: Deck, target: DoubleArray, first: Int, end: Int, from: Double, to: Double) {
        val source = deck.out
        val available = minOf(deck.fill, end)
        val step = (to - from) / (end - first)
        var i = first
        while (i < available) {
            val gain = from + step * (i - first)
            target[i * 2] += source[i * 2] * gain
            target[i * 2 + 1] += source[i * 2 + 1] * gain
            i++
        }
    }

    private fun fadeIn(samples: DoubleArray, frames: Int) {
        val length = maxOf(1L, outputRate().toLong() * times.rampMs / 1000)
        val at = streamFrames - rampFrom
        for (i in 0 until frames) {
            val rise = ((at + i).toDouble() / length).coerceIn(0.0, 1.0)
            if (rise == 1.0) break
            val gain = rise * rise * (3 - 2 * rise)
            samples[i * 2] *= gain
            samples[i * 2 + 1] *= gain
        }
        if (at + frames >= length) rampFrom = -1
    }

    private fun tapVisualizer(samples: DoubleArray, frames: Int) {
        val target = visualizer ?: return
        if (!target.active) return
        val rate = outputRate()
        for (i in 0 until frames * 2) {
            vizChunk[vizFill++] = samples[i].toFloat()
            if (vizFill == vizChunk.size) {
                target.pushFloat(vizChunk, 2, rate)
                vizFill = 0
            }
        }
    }

    private fun encode(frames: Int) {
        if (primary?.raw == true) {
            streamFrames += frames
            return
        }
        val format = checkNotNull(negotiated)
        val quantize = !blockUnity || fading != null || primary?.chain?.needsQuantization() == true
        lastQuantized = quantize
        val mode = if (quantize) config.outputRatePolicy.ditherMode(format.encoding.pcm) else OutputDitherMode.OFF
        pendingLength = encoder.encode(mixBlock, format.encoding.pcm, format.encoding.bytesPerSample, mode, bytes)
        pendingOffset = 0
        renderMarker?.takeIf { songStarts && it.frame < streamFrames + frames }?.let {
            songStarts = false
            afterMeter.songStarts(it.frame - streamFrames)
        }
        afterMeter.observe(bytesView, 0, pendingLength, renderTimeUs())
        streamFrames += frames
    }

    private fun renderTimeUs(): Long {
        val marker = renderMarker ?: return PcmConstants.TIME_UNSET
        return ((marker.startMs + maxOf(0L, streamFrames - marker.frame) * marker.msPerFrame) * 1000).toLong()
    }

    private fun gapFrames(sourceRate: Int): Int = if (config.gapless) 0 else GAP_MS * sourceRate / 1000

    private fun maybePrefetch(now: Long) {
        val deck = primary ?: return
        val track = deck.track ?: return
        if (deck.draining || load != null) return
        val next = successorOf(track.entry) ?: return
        val slot = prepared
        if (slot?.entry?.uid == next.uid) {
            if (!deck.decoderEnded && slot.worthAnotherTry(now)) prefetch(next, slot.tries + 1)
            return
        }
        if (!deck.decoderEnded) {
            val remaining = deck.remainingFrames ?: return
            if (remaining > framesFor(maxOf(PREFETCH_MS, config.crossfadeMs + CROSSFADE_PREFETCH_MS))) return
        }
        prefetch(next)
    }

    private fun prefetch(entry: QueueEntry, tries: Int = 1) {
        cancelPrefetch()
        val slot = Prefetch(entry, tries)
        prepared = slot
        val dop = offersDop()
        val pace = pace
        loader.execute {
            val result = runCatching { open(entry, slot.interrupt, dop).apply { readAhead() }.also { PaceStage.prepare(it.rate, pace, config.outputRatePolicy.resampler) } }
            if (closed) result.getOrNull()?.close()
            else deliver {
                if (prepared === slot) slot.finish(result) else result.getOrNull()?.close()
                if (this.pace != pace) prepareNextStage()
            }
        }
    }

    private fun prepareNextStage() {
        val next = prepared?.result?.getOrNull() ?: return
        val pace = pace
        loader.execute { PaceStage.prepare(next.rate, pace, config.outputRatePolicy.resampler) }
    }

    private fun cancelPrefetch() {
        val slot = prepared ?: return
        prepared = null
        slot.interrupt.set(true)
        slot.result?.getOrNull()?.close()
    }

    private fun successorOf(entry: QueueEntry): QueueEntry? {
        if (successorKey == entry.uid && successorVersion == queue.version && successorSkips == skipVersion) return successorValue
        val index = queue.indexOf(entry.uid)
        var candidate = if (index < 0) -1 else queue.next(index, auto = true)
        var guard = queue.size
        while (queue.repeat != RepeatMode.ONE && candidate >= 0 && queue[candidate].uid in skipped && guard-- > 0) candidate = queue.next(candidate, auto = false)
        successorKey = entry.uid
        successorVersion = queue.version
        successorSkips = skipVersion
        successorValue = if (candidate >= 0 && queue[candidate].uid !in skipped) queue[candidate] else null
        return successorValue
    }

    private fun addMarker(deck: Deck, deckFrame: Long, track: OpenTrack, reason: TransitionReason?) {
        val goesOn = heardMarker?.takeIf { reason != TransitionReason.REPEAT && it.entry.uid == track.entry.uid }?.proof
        val proof = proofs.number(track, deck, goesOn)
        val marker = Marker(deck.streamStart + deckFrame, track.entry, track.startFrame * 1000 / track.rate,
            1000.0 * deck.pace.speed / outputRate(), track.durationMs, track.info, track.decoder.decoderName, reason, proof = proof)
        markers.addLast(marker)
        if (deck !== primary) return
        proofs.join(marker.frame, proof)
        renderMarker = marker
        if (beforeRate != track.rate && !track.raw) {
            beforeRate = track.rate
            beforeMeter.configure(PcmConstants.ENCODING_PCM_FLOAT, 2, track.rate)
        }
        if (countedSong == track.entry.uid && reason != TransitionReason.REPEAT) return
        countedSong = track.entry.uid
        songStarts = true
        beforeMeter.songStarts()
        // after a skip nothing of the old song is still to come, and in a pause nothing of this one either
        if (streamFrames == 0L) { beforeMeter.songOver(); afterMeter.songOver() }
    }

    // what comes out of the deck from here on is that much older, so the position waits until the sound is there again
    private fun delayMarkers(deck: Deck, added: Int) {
        val from = deck.streamStart + deck.produced
        val next = markers.indexOfFirst { it.from > from }.let { if (it < 0) markers.size else it }
        for (i in next until markers.size) markers[i] = markers[i].later(added)
        val playing = if (next > 0) markers[next - 1] else heardMarker
        if (playing != null && playing.msPerFrame > 0) markers.add(next, playing.heldAt(from, added, positionOf(playing, from)))
        renderMarker = renderMarker?.later(added)
    }

    private fun onDevice(event: DeviceEvent) {
        control.execute {
            runCatching { backend.devices() }.onSuccess {
                mutableOutputs.value = it
                deliver {
                    // what is shared goes along to another device
                    if (sharedBriefly) hardwareVolume.lend(shared = true)
                    // in a longer pause no device is open, and the next one is the new default
                    if (output == null) publish()
                }
            }
        }
        held?.let { it.at = System.nanoTime() }
        val current = output
        val defaultDevice = current?.deviceId?.takeIf { activeDeviceId() == null }
        when (event) {
            is DeviceEvent.StreamInvalidated -> if (current != null && event.streamId == current.id) streamLost()
            is DeviceEvent.DefaultChanged -> {
                if (defaultDevice == null || defaultDevice != event.deviceId) negotiator.forget(null)
                if (activeDeviceId() == null && current?.deviceId != event.deviceId) {
                    unblockExclusive()
                    if (current != null) reopenAtHeard()
                }
            }
            is DeviceEvent.Removed -> {
                forgetDevice(event.deviceId, defaultDevice)
                deviceGone(event.deviceId)
            }
            is DeviceEvent.StateChanged -> {
                forgetDevice(event.deviceId, defaultDevice)
                if ((event.state and DEVICE_STATE_ACTIVE) == 0) deviceGone(event.deviceId) else deviceBack(event.deviceId)
            }
            is DeviceEvent.Added -> {
                forgetDevice(event.deviceId, defaultDevice)
                deviceBack(event.deviceId)
            }
        }
    }

    private fun forgetDevice(deviceId: String, defaultDevice: String?) {
        negotiator.forget(deviceId)
        if (defaultDevice == null || defaultDevice == deviceId) negotiator.forget(null)
    }

    // the device is gone or takes another format now, so what was known about it no longer counts
    private fun streamLost() {
        negotiator.clear()
        val chosen = activeDeviceId()
        if (chosen != null && backend.isGone(chosen)) deviceGone(chosen) else reopenAtHeard()
    }

    // a device that was just unplugged can stay on the system's list for a moment
    private fun vanished(deviceId: String): Boolean {
        repeat(GONE_LOOKS) {
            if (backend.isGone(deviceId)) return true
            Thread.sleep(GONE_WAIT_MS)
        }
        return false
    }

    private fun deviceGone(deviceId: String) {
        if (deviceId != requestedDevice || deviceFallback != null) return
        val reason = appString(R.string.text_the_selected_output_device_was_disconnected_00e44e)
        deviceFallback = reason
        unblockExclusive()
        emit(EngineEvent.OutputFallback(reason))
        pauseInternal()
        reopenAtHeard()
    }

    private fun deviceBack(deviceId: String) {
        hardwareVolume.returned(deviceId)
        if (deviceId != requestedDevice || deviceFallback == null) return
        deviceFallback = null
        unblockExclusive()
        reopenAtHeard()
    }

    private fun activeDeviceId(): String? = if (deviceFallback != null) null else requestedDevice

    private fun nextDeviceId(): String? = activeDeviceId() ?: mutableOutputs.value.firstOrNull { it.isDefault }?.id

    private fun setPrimary(deck: Deck?) {
        primary = deck
        reportChain = deck?.takeUnless { it.raw }?.chain
    }

    private fun resetFailures() {
        failures = 0
        lostTries = 0
        skipped.clear()
        skipVersion++
        silentOutputs = 0
    }

    private fun chainFormat(track: OpenTrack): ChainFormat {
        val format = checkNotNull(negotiated)
        return ChainFormat(pace.rateOf(track.rate), format.sampleRate, format.encoding.pcm, if (pace != Pace.NONE) SamplePrecision.FLOAT_64 else track.precision,
            config.outputRatePolicy)
    }

    private fun chainFormatOrNull(track: OpenTrack): ChainFormat? =
        try { chainFormat(track) } catch (e: IllegalArgumentException) { null }

    private fun unsupportedRate() = appString(R.string.text_the_track_s_sample_rate_is_not_supported_5c8629)

    private fun outputRate() = negotiated?.sampleRate ?: 48_000

    private fun framesFor(ms: Int) = maxOf(1L, ms.toLong() * outputRate() / 1000)

    private fun frameOf(ms: Long, rate: Int) = ms * rate / 1000

    private fun positionOf(marker: Marker, frames: Long): Long {
        val position = maxOf(marker.leastMs, marker.startMs + (maxOf(0L, frames - marker.frame) * marker.msPerFrame).toLong())
        return if (marker.durationMs > 0) minOf(position, marker.durationMs) else position
    }

    private fun songDurationMs(song: Song) = (song.durationSec * 1000L).takeIf { it > 0 } ?: -1

    private fun emit(event: EngineEvent) {
        mutableEvents.tryEmit(event)
    }

    private fun publish() {
        publishedAt = System.nanoTime()
        val marker = heardMarker
        val position = marker?.let { positionOf(it, lastHeard) } ?: 0
        lastPositionMs = position
        val format = negotiated
        // a device that is let go of during a pause still is the one that plays next; one without a name stays nameless,
        // since presets and profiles are bound to it as the system output
        val current = output
        val deviceId = if (current != null) current.deviceId else format?.let { backend.reportedId(activeDeviceId(), it.exclusive, mutableOutputs.value) }
        val raw = primary?.raw == true
        val report = primary?.takeUnless { raw }?.chain?.report()
        val integer = format != null && format.encoding != OutputEncoding.F32
        val waiting = playWhenReady && phase == EnginePhase.READY && stalled && !contentEnded &&
            pendingLength == 0 && (lastStatus?.framesBuffered ?: 0L) == 0L
        val policy = config.outputRatePolicy
        mutableState.value = EngineState(
            entries = queue.entries,
            index = queue.index,
            positionMs = position,
            durationMs = marker?.durationMs ?: -1,
            playWhenReady = playWhenReady,
            phase = if (waiting) EnginePhase.BUFFERING else phase,
            live = marker != null && marker.durationMs <= 0,
            streamTitle = primary?.track?.takeIf { it.entry.uid == marker?.entry?.uid }?.streamTitle,
            shuffle = queue.shuffle,
            shuffleRestoreIds = queue.restoreIds,
            repeat = queue.repeat,
            speed = pace.speed.toFloat(),
            pitch = pitch,
            keepPitch = keepPitch,
            volume = volume,
            crossfading = crossfade != null,
            source = marker?.info,
            decoderName = marker?.decoderName,
            output = if (format == null) null else OutputInfo(deviceId,
                mutableOutputs.value.firstOrNull { it.id == deviceId }?.name, format.exclusive, format.sampleRate,
                format.encoding, activeDeviceId() == null, deviceFallback ?: format.fallbackReason,
                hardwareVolumeDb = hardwareDb?.takeIf { format.exclusive }, realtimeRefused = realtimeRefused && output != null, dop = format.dop),
            processing = ProcessingFacts(
                dspActive = report?.processingChangesSamples == true,
                dspDescription = listOfNotNull(report?.correction, report?.description).joinToString(" → "),
                preparation = report?.preparation ?: ConvolutionPreparationState.IDLE,
                resampling = report?.resampling == true,
                stage = primary?.takeUnless { raw }?.stage?.let { StageFacts(it.outputRate, it.quality, it.lookaheadFrames) },
                gainApplied = !blockUnity,
                level = marker?.takeUnless { raw }?.let { m -> primary?.track?.takeIf { it.entry.uid == m.entry.uid }?.level(config.replayGain) ?: config.replayGain.level(m.entry.song.gainTags, m.info?.downmix?.rise ?: 1.0) },
                quantized = integer && lastQuantized,
                ditherLabel = if (integer && lastQuantized) policy.ditherLabel(format!!.encoding.pcm, format.sampleRate) else null,
                bitPerfect = integer && format!!.exclusive && !lastQuantized && (raw || report?.bitExact == true),
                rateFallbackReason = format?.rateFallbackReason,
            ),
            dropouts = dropouts,
            error = error,
        )
        // behind the silence for the dac the song is not heard yet
        proofs.tell(phase == EnginePhase.IDLE, !playWhenReady, marker?.proof ?: markers.firstOrNull()?.proof)
        val playing = playWhenReady && (phase == EnginePhase.READY || phase == EnginePhase.BUFFERING)
        if (playing != awake) {
            awake = playing
            control.execute { runCatching { backend.keepAwake(playing) } }
        }
    }

    private class Marker(
        val frame: Long,
        val entry: QueueEntry,
        val startMs: Long,
        val msPerFrame: Double,
        val durationMs: Long,
        val info: StreamInfo?,
        val decoderName: String?,
        val reason: TransitionReason?,
        // it counts from here on, and says no less than this
        val from: Long = frame,
        val leastMs: Long = 0,
        val proof: ProofTrack? = null,
    ) {
        fun frozenAt(positionMs: Long) = Marker(0, entry, positionMs, 0.0, durationMs, info, decoderName, null, proof = proof)
        fun later(frames: Int) = Marker(frame + frames, entry, startMs, msPerFrame, durationMs, info, decoderName, reason, from + frames, leastMs, proof)
        fun heldAt(from: Long, frames: Int, positionMs: Long) =
            Marker(frame + frames, entry, startMs, msPerFrame, durationMs, info, decoderName, null, from, positionMs, proof)
    }

    private class Load(val entry: QueueEntry, @Volatile var positionMs: Long, @Volatile var track: OpenTrack?, @Volatile var goesOn: Boolean,
        // the device may get its bits as they are
        val dop: Boolean, val pace: Pace) {
        @Volatile private var interrupt = AtomicBoolean()
        @Volatile private var cancelled = false
        // when a stream out of reach is asked for again, 0 while the loader works on it
        var askAt = 0L
        // a station that was playing until now: whatever its server answers at the moment, it is waited for
        var onAir = false

        // every try gets a switch of its own, a stream that is given up on turns only its own off
        fun renewed(): AtomicBoolean {
            val fresh = AtomicBoolean()
            interrupt = fresh
            if (cancelled) throw DecoderInterruptedException()
            return fresh
        }

        fun cancel() {
            cancelled = true
            interrupt.set(true)
            track?.interrupt?.set(true)
        }

        fun askIn(ms: Long) { askAt = System.nanoTime() + ms * 1_000_000 }
        fun askNow() { if (askAt != 0L) askIn(0) }
    }

    private class Prefetch(val entry: QueueEntry, val tries: Int) {
        val interrupt = AtomicBoolean()
        var result: Result<OpenTrack>? = null
            private set
        private var finishedAt = 0L

        fun finish(value: Result<OpenTrack>) {
            result = value
            finishedAt = System.nanoTime()
        }

        fun worthAnotherTry(now: Long): Boolean {
            val cause = result?.exceptionOrNull() ?: return false
            return cause !is UnsupportedStreamException && tries < PREFETCH_TRIES && now - finishedAt >= PREFETCH_RETRY_NANOS
        }
    }

    private class Held(val track: OpenTrack, val reason: TransitionReason?, var at: Long)

    private class BrokenStream(val entry: QueueEntry, val positionMs: Long, val afterMs: Long, val station: Boolean)

    private class Crossfade(val frames: Long, val curve: String, val headroom: Boolean) {
        var elapsed = 0L
    }

    private companion object {
        const val TAG = "AuroraEngine"
        const val GAP_MS = 1000
        // as in the rack, which takes 20 ms from one graph to the next
        const val GRAPH_FADES_PER_SECOND = 50
        const val WRITE_TIMEOUT_MS = 10
        const val HARDWARE_VOLUME_WAIT_MS = 1_000L
        const val MAX_OUTPUT_RETRIES = 2
        const val GONE_LOOKS = 10
        const val GONE_WAIT_MS = 50L
        const val STATUS_NANOS = 20_000_000L
        const val OPEN_AGAIN_NANOS = 250_000_000L
        const val PUBLISH_NANOS = 100_000_000L
        const val ACTIVE_PARK_NANOS = 2_000_000L
        const val IDLE_PARK_NANOS = 50_000_000L
        const val STALLED_READ_NANOS = 300_000_000L
        const val STARVED_NANOS = 250_000_000L
        const val UNHEARD_MS = 2_000
        const val PREFETCH_MS = 20_000
        const val PREFETCH_TRIES = 3
        const val PREFETCH_RETRY_NANOS = 3_000_000_000L
        // a server that answers with an error is not waited for as long as one that is gone
        const val BUSY_TRIES = 3
        const val SAY_LOST_AT = 2
        const val PLAYED_ON_MS = 5_000
        const val STATION_KEEPS_NANOS = 5_000_000_000L
        const val CROSSFADE_PREFETCH_MS = 15_000
        const val MIN_CROSSFADE_MS = 150
        const val SERVICE_ROUNDS = 8
        const val DEVICE_STATE_ACTIVE = 1
        const val FIRST_MARKER = 0x05
        // dsd256, which takes 705.6 khz
        const val DOP_MAX_BIT_RATE = 11_289_600

        fun daemon(name: String) = ThreadFactory { task -> Thread(task, name).apply { isDaemon = true } }

        val OutputEncoding.pcm: PcmEncoding get() = when (this) {
            OutputEncoding.S16 -> PcmEncoding.SIGNED_16_LE
            OutputEncoding.S24, OutputEncoding.S24_IN_32 -> PcmEncoding.SIGNED_24_LE
            OutputEncoding.S32 -> PcmEncoding.SIGNED_32_LE
            OutputEncoding.F32 -> PcmEncoding.FLOAT_32_LE
        }

        val OutputEncoding.meterEncoding: Int get() = when (this) {
            OutputEncoding.S16 -> PcmConstants.ENCODING_PCM_16BIT
            OutputEncoding.S24 -> PcmConstants.ENCODING_PCM_24BIT
            OutputEncoding.S24_IN_32, OutputEncoding.S32 -> PcmConstants.ENCODING_PCM_32BIT
            OutputEncoding.F32 -> PcmConstants.ENCODING_PCM_FLOAT
        }
    }
}
