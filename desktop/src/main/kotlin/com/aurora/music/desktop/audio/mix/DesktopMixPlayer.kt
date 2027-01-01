package com.aurora.music.desktop.audio.mix

import com.aurora.music.R
import com.aurora.music.desktop.audio.AudioOutput
import com.aurora.music.desktop.audio.MasterGain
import com.aurora.music.desktop.audio.OutputBackend
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.availableDevice
import com.aurora.music.desktop.audio.openShared
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.localization.appString
import com.aurora.music.mix.AutoMixPlanner
import com.aurora.music.mix.MixClip
import com.aurora.music.mix.MixController
import com.aurora.music.mix.MixMath
import com.aurora.music.mix.MixPlaybackState
import com.aurora.music.mix.MixProject
import com.aurora.music.mix.MixRecovery
import com.aurora.music.mix.MixTimeline
import com.aurora.music.mix.StemMode
import com.aurora.music.model.Song
import com.aurora.music.playback.loudness.gainTags
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.util.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/** Every clip of a mix decoded and summed in one stream on the computer's output, transported as a whole. */
class DesktopMixPlayer internal constructor(
    initial: MixProject,
    private val bus: MixController,
    private val resolve: (Song) -> ResolvedStream,
    private val backend: OutputBackend,
    private val device: () -> String? = { null },
    startSec: Float = 0f,
    private val sound: MixSound = MixSound(),
    private val volume: () -> Double = { 1.0 },
    private val skipped: (Song) -> Unit = {},
    // asked for by the loader threads for every clip they open
    private val resampler: () -> ResamplerQuality = { ResamplerQuality.HIGH },
) : AutoCloseable {
    private val lock = Object()
    // asked for by other threads and carried out by the mix thread: the decks, the clock and the output are its own
    private val commands = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var wanted = false
    @Volatile private var closed = false
    @Volatile private var error: String? = null
    @Volatile private var buffering = false
    @Volatile private var positionSec = 0f
    @Volatile private var timeline = MixTimeline(initial.normalized())
    private val clock = MixClock(startSec.toDouble().coerceIn(0.0, timeline.durationSec.toDouble()), DEFAULT_RATE)
    private val recovery = MixRecovery()
    private val tracks = ConcurrentHashMap<String, Track>()
    private val loader = Executors.newFixedThreadPool(2, daemon("aurora-mix-deck"))
    private val keeper: ExecutorService = Executors.newSingleThreadExecutor(daemon("aurora-mix-awake"))
    private val master = MasterGain()
    private val soundDeadline = System.nanoTime() + SOUND_WAIT_NANOS
    private var target: String? = null
    private var output: AudioOutput? = null
    private var openedAt = 0L
    private var losses = 0
    private var running = false
    private var awake = false
    private var publishedAt = 0L
    private val sum = DoubleArray(BLOCK * 2)
    private val part = DoubleArray(BLOCK * 2)
    private val heard = DoubleArray(BLOCK * 2)
    private val bytes = ByteBuffer.allocate(BLOCK * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
    private val thread = Thread(::run, "aurora-mix").apply { isDaemon = true }

    init {
        require(timeline.project.clips.isNotEmpty()) { "Add tracks to the mix first" }
        require(AutoMixPlanner.maxLayers(timeline.project) <= MixProject.MAX_LAYERS) { "At most eight tracks can overlap at once." }
        positionSec = clock.seconds.toFloat()
        bus.activeProject = timeline.project
        publish()
        commands += ::retarget
        thread.start()
    }

    val playing: Boolean get() = wanted

    fun play() {
        error = null
        wanted = true
        post {
            recovery.reset()
            master.volume = volume()
            master.endSleep()
            if (clock.position >= timeline.durationSec) moveTo(0.0)
        }
        publish()
    }

    fun pause() {
        wanted = false
        wake()
        publish()
    }

    fun toggle() = if (wanted) pause() else play()

    fun seek(seconds: Float) {
        if (!seconds.isFinite()) return
        // a read that waits for the network would hold the seek up
        giveUpReads()
        post {
            recovery.reset()
            error = null
            moveTo(seconds.toDouble())
            runCatching { output?.let { it.pause(); it.flush() } }.onFailure { closeOutput() }
            running = false
            sound.chain.flush()
        }
    }

    fun update(updated: MixProject) {
        if (updated.clips.map { it.id } != timeline.project.clips.map { it.id }) return
        val next = MixTimeline(updated.normalized())
        if (AutoMixPlanner.maxLayers(next.project) > MixProject.MAX_LAYERS) return
        bus.activeProject = next.project
        post {
            val before = timeline.project.clips.associateBy { it.id }
            timeline = next
            // only the tracks that are read from another place or at another pace are opened again
            for (clip in next.project.clips) {
                val old = before[clip.id] ?: continue
                val goesOn = clip.cueOutSec > old.cueOutSec && tracks[clip.id]?.deck?.spent == true
                if (old.readsLike(clip) && !goesOn) continue
                recovery.retry(clip.id)
                drop(clip.id)
            }
        }
    }

    /** Fades to silence over [ms] and pauses, for the sleep timer; 0 takes a fade back. */
    fun sleepFade(ms: Int) = post { if (ms > 0 && wanted) master.sleepFade(ms * clock.rate / 1000L) else master.endSleep() }

    /** The listener chose another device. */
    fun followDevice() = post(::retarget)

    /** Pauses and lets go of the device, so that the player can have it for itself. */
    fun release() {
        if (closed) return
        pause()
        val released = CountDownLatch(1)
        post { closeOutput(); released.countDown() }
        if (released.await(100, TimeUnit.MILLISECONDS)) return
        // it sits in a read that waits for the network
        giveUpReads()
        released.await(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            wanted = false
            lock.notifyAll()
        }
        giveUpReads()
        loader.shutdownNow()
        // the mix thread closes what it reads from; if it is stuck the window doesn't wait for it
        thread.join(CLOSE_WAIT_MS)
        bus.state.value = MixPlaybackState()
        bus.activeProject = null
    }

    private fun post(command: () -> Unit) {
        commands += command
        wake()
    }

    private fun wake() = synchronized(lock) { lock.notifyAll() }

    private fun giveUpReads() = tracks.values.forEach { it.stale.set(true) }

    private fun publish() = synchronized(lock) {
        if (!closed) bus.state.value = MixPlaybackState(timeline.project.id, wanted, buffering, positionSec, error)
    }

    /** A clip on its way into the mix: opened by a loader thread, then read and closed by the mix thread alone. */
    private inner class Track(val clip: MixClip, private val offsetSec: Double, private val rate: Int) {
        /** Set when it no longer fits, which also ends a read or a connection that is waiting for the network. */
        val stale = AtomicBoolean()
        @Volatile var deck: MixDeck? = null; private set
        @Volatile var failure: Throwable? = null; private set
        private var dropped = false
        private var opening: Future<*>? = null

        fun open() { opening = loader.submit(Runnable(::load)) }

        private fun load() {
            val opened = try {
                MixDeck.open(clip, sourceFor(clip), rate, offsetSec, stale, resampler())
            } catch (e: Throwable) {
                failure = e
                wake()
                return
            }
            val late = synchronized(this) { if (!dropped) deck = opened; dropped }
            if (late) opened.close() else wake()
        }

        fun close() {
            stale.set(true)
            opening?.cancel(true)
            synchronized(this) { dropped = true }
            deck?.close()
        }
    }

    private fun sourceFor(clip: MixClip): ResolvedStream =
        if (clip.stem != StemMode.FULL && clip.stemUri.isNotBlank()) ResolvedStream(clip.stemUri) else resolve(clip.song)

    private fun run() {
        val events = runCatching { backend.listen(::onDevice) }.getOrNull()
        try {
            while (!closed) {
                try {
                    while (true) (commands.poll() ?: break).invoke()
                    if (closed) break
                    if (wanted) playBlock() else rest()
                } catch (e: InterruptedException) {
                    break
                } catch (e: Throwable) {
                    if (closed) break
                    AppLog.e(TAG, "The mix stopped", e)
                    stop(appString(R.string.text_the_audio_output_could_not_be_used_2b7767))
                }
            }
        } finally {
            runCatching { events?.close() }
            tracks.keys.toList().forEach(::drop)
            closeOutput()
            keepAwake(false)
            keeper.shutdown()
        }
    }

    private fun rest() {
        if (running) { running = false; runCatching { output?.pause() }.onFailure { closeOutput() } }
        keepAwake(false)
        syncTracks()
        publish()
        await(250) { !wanted }
    }

    private fun await(ms: Long, condition: () -> Boolean) = synchronized(lock) {
        if (!closed && commands.isEmpty() && condition()) lock.wait(ms)
    }

    private fun playBlock() {
        val near = syncTracks()
        val now = clock.position
        if (now >= timeline.durationSec) return finish()
        when (val step = recovery.step(timeline, now, timeline.project.loop)) {
            is MixRecovery.Step.Skip -> { skipped(step.skipped.song); return moveTo(step.next.startSec.toDouble()) }
            is MixRecovery.Step.Stop -> return stop(appString(R.string.playback_song_failed, step.failed.song.title))
            null -> Unit
        }
        val due = timeline.between(now, now).filter { it.id !in recovery.failed }
        buffering = due.any { tracks[it.id]?.deck == null } || !sound.ready && System.nanoTime() < soundDeadline
        if (buffering) {
            publish()
            return await(20) { wanted }
        }
        if (output == null && !openOutput()) return
        keepAwake(true)
        // a block ends where a clip starts or ends, so that each comes and goes on its own frame
        val edge = (near.map { it.startSec } + due.map { it.endSec }).filter { it > now }.minOrNull() ?: timeline.durationSec
        val frames = clock.framesUntil(edge).coerceIn(1, BLOCK.toLong()).toInt()
        if (!mix(due, now, frames)) return
        due.lastOrNull()?.let { recovery.heard(it.id, frames * 1000L / clock.rate) }
        clock.advance(frames)
        positionSec = clock.seconds.toFloat()
        feed(frames)
        if (master.sleepFinished) fallAsleep()
        val time = System.nanoTime()
        if (time - publishedAt > PUBLISH_NANOS) { publishedAt = time; publish() }
    }

    // decks open off the mix thread, for whatever plays now or within the next fifteen seconds
    private fun syncTracks(): List<MixClip> {
        for ((id, track) in tracks) {
            val failure = track.failure ?: continue
            if (!track.stale.get()) {
                AppLog.w(TAG, "A track of the mix could not be opened", failure)
                recovery.fail(id)
            }
            drop(id)
        }
        val now = clock.position
        val around = timeline.between(now, now + AHEAD_SEC)
        recovery.forgetOutside(around)
        val near = around.filter { it.id !in recovery.failed }.take(MixProject.MAX_LAYERS)
        for ((id, track) in tracks) if (track.stale.get() || near.none { it.id == id }) drop(id)
        for (clip in near) {
            val track = tracks[clip.id]
            if (track != null) {
                track.deck?.let { if (it.clip !== clip) it.clip = clip }
                continue
            }
            val offset = (clock.seconds - clip.startSec).coerceIn(0.0, clip.durationSec.toDouble())
            tracks[clip.id] = Track(clip, offset, clock.rate).also { it.open() }
        }
        return near
    }

    private fun drop(id: String) { tracks.remove(id)?.close() }

    private fun moveTo(seconds: Double) {
        val before = clock.position
        val target = seconds.coerceIn(0.0, timeline.durationSec.toDouble())
        clock.set(target)
        positionSec = target.toFloat()
        // a deck that waits for a start still to come can keep waiting
        for ((id, track) in tracks) if (track.clip.startSec <= before || track.clip.startSec < target) drop(id)
    }

    /** Sums the clips into the block. Returns false when a read was given up, as everything is about to be opened again. */
    private fun mix(due: List<MixClip>, now: Float, frames: Int): Boolean {
        val levels = timeline.levels(now, recovery.failed)
        sum.fill(0.0)
        for (clip in due) {
            val track = tracks[clip.id] ?: continue
            val deck = track.deck ?: continue
            deck.bassCutDb = bassCut(clip, now)
            try {
                deck.render(part, frames)
            } catch (e: Exception) {
                if (track.stale.get()) { tracks.keys.toList().forEach(::drop); return false }
                AppLog.w(TAG, "A track of the mix broke off", e)
                recovery.fail(clip.id)
                drop(clip.id)
                continue
            }
            val gain = (levels[clip.id] ?: 0f).toDouble() * sound.level.level(clip.song.gainTags, deck.rise).linear
            for (i in 0 until frames * 2) sum[i] += part[i] * gain
        }
        return true
    }

    // bass swap pulls the low end out of a track while it fades in or out, so two basslines never stack
    private fun bassCut(c: MixClip, now: Float): Float {
        if (!c.bassSwap) return 0f
        val entrance = if (c.fadeInSec > 0) 1 - MixMath.rise(2 * (now - c.startSec) / c.fadeInSec, "SMOOTH") else 0f
        val exit = if (c.fadeOutSec > 0) MixMath.rise(1 - 2 * (c.endSec - now) / c.fadeOutSec, "SMOOTH") else 0f
        val cut = -18f * max(entrance, exit)
        return if (abs(cut) < .25f) 0f else (cut * 4).toInt() / 4f
    }

    // the sound settings work in blocks of their own, so what goes in may come out with the next ones
    private fun feed(frames: Int) {
        var fed = 0
        while (fed < frames && !closed) {
            val taken = sound.chain.queueInput(sum, fed, frames - fed)
            fed += taken
            // nothing in and nothing out: a newly chosen impulse response is still being prepared
            if (drain() == 0 && taken == 0) Thread.sleep(2)
        }
    }

    private fun drain(): Int {
        var total = 0
        while (true) {
            val frames = sound.chain.readOutput(heard, 0, BLOCK)
            if (frames == 0) return total
            total += frames
            write(frames)
        }
    }

    private fun write(frames: Int) {
        if (timeline.project.protectPeaks) for (i in 0 until frames * 2) heard[i] = heard[i].coerceIn(-PEAK, PEAK)
        val level = volume()
        sound.chain.engine.relativeVolume = level
        master.volume = level
        master.apply(heard, frames)
        bytes.clear()
        for (i in 0 until frames * 2) bytes.putFloat(heard[i].toFloat())
        val out = output ?: return
        try {
            if (!running) { out.resume(); running = true }
            var written = 0
            var movedAt = System.nanoTime()
            while (written < bytes.position() && wanted && !closed) {
                val count = out.write(bytes.array(), written, bytes.position() - written, 100)
                check(count >= 0) { "The output takes no more audio" }
                if (count > 0) movedAt = System.nanoTime()
                else check(System.nanoTime() - movedAt < STUCK_NANOS) { "The output stands still" }
                written += count
            }
        } catch (e: Exception) {
            outputLost(e)
        }
    }

    // the last tracks and what still rings after them are heard to the end
    private fun finish() {
        if (timeline.project.loop) return moveTo(0.0)
        sound.chain.queueEndOfStream()
        while (!sound.chain.isEnded && wanted && !closed && commands.isEmpty()) if (drain() == 0) Thread.sleep(2)
        val deadline = System.nanoTime() + 2 * BUFFER_MS * 1_000_000L
        while (wanted && !closed && commands.isEmpty() && System.nanoTime() < deadline &&
            runCatching { output?.status()?.framesBuffered }.getOrNull().let { it != null && it > 0 }) Thread.sleep(5)
        sound.chain.flush()
        if (wanted && commands.isNotEmpty()) return
        moveTo(timeline.durationSec.toDouble())
        wanted = false
        publish()
    }

    private fun fallAsleep() {
        wanted = false
        // what is left in the buffer has faded out and isn't played when the mix goes on
        runCatching { output?.let { it.pause(); it.flush() } }.onFailure { closeOutput() }
        running = false
        master.endSleep()
        publish()
    }

    private fun stop(message: String) {
        if (closed) return
        wanted = false
        buffering = false
        error = message
        publish()
    }

    private fun onDevice(event: DeviceEvent) = post {
        when (event) {
            is DeviceEvent.StreamInvalidated -> if (event.streamId == output?.id) { closeOutput(); retarget() }
            is DeviceEvent.DefaultChanged -> if (target == null && output?.deviceId != event.deviceId) { closeOutput(); retarget() }
            else -> retarget()
        }
    }

    // the device the listener chose while it is there, otherwise the one the system plays on
    private fun retarget() {
        val chosen = device()
        val present = backend.availableDevice(chosen)
        // headphones that were pulled out don't send the mix to the speakers
        if (chosen != null && present == null && target == chosen) wanted = false
        if (present != target) closeOutput()
        target = present
        var rate = runCatching { backend.mixRate(target) }.getOrNull() ?: DEFAULT_RATE
        // the system converts the rest, while tempo changes above this are more than one core can do
        while (rate > MAX_RATE) rate /= 2
        if (rate == clock.rate && sound.chain.format != null) return
        closeOutput()
        clock.set(clock.seconds, rate)
        tracks.keys.toList().forEach(::drop)
        sound.chain.configure(ChainFormat(rate, rate))
    }

    private fun openOutput(): Boolean {
        try {
            output = backend.openShared(target, clock.rate, BUFFER_MS) { closed || !wanted || commands.isNotEmpty() }
            openedAt = System.nanoTime()
            return true
        } catch (e: Exception) {
            if (wanted && commands.isEmpty()) {
                AppLog.w(TAG, "The mix could not open the output", e)
                stop(appString(R.string.text_the_audio_output_could_not_be_used_2b7767))
            }
            return false
        }
    }

    // unplugged or set to another format: the next block opens whatever is there then
    private fun outputLost(cause: Exception) {
        closeOutput()
        losses = if (System.nanoTime() - openedAt < STEADY_NANOS) losses + 1 else 1
        if (losses <= MAX_LOSSES) commands += ::retarget
        else {
            AppLog.w(TAG, "The mix lost its output", cause)
            losses = 0
            stop(appString(R.string.text_the_audio_output_could_not_be_used_2b7767))
        }
    }

    private fun closeOutput() {
        output?.let { runCatching { it.close() } }
        output = null
        running = false
    }

    private fun keepAwake(enabled: Boolean) {
        if (awake == enabled) return
        awake = enabled
        // asking the desktop can take a while and the sound doesn't wait for it
        keeper.execute { runCatching { backend.keepAwake(enabled, this) } }
    }

    private companion object {
        const val TAG = "AuroraMix"
        const val BLOCK = 1024
        const val DEFAULT_RATE = 48_000
        const val MAX_RATE = 96_000
        const val BUFFER_MS = 150
        const val AHEAD_SEC = 15f
        const val MAX_LOSSES = 3
        const val CLOSE_WAIT_MS = 500L
        const val PUBLISH_NANOS = 33_000_000L
        const val SOUND_WAIT_NANOS = 2_000_000_000L
        const val STUCK_NANOS = 2_000_000_000L
        const val STEADY_NANOS = 5_000_000_000L
        val PEAK = Math.pow(10.0, -0.3 / 20.0)

        fun daemon(name: String) = java.util.concurrent.ThreadFactory { Thread(it, name).apply { isDaemon = true } }
    }
}
