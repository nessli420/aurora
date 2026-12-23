package com.aurora.music.desktop.audio

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

data class HardwareLevel(val minDb: Double, val maxDb: Double, val db: Double, val muted: Boolean)

// a dac's own volume control, the desktop counterpart of android's direct usb volume
interface HardwareVolume {
    fun read(): HardwareLevel?
    fun write(db: Double, mute: Boolean): Boolean
}

// the same attenuation software volume would apply, kept inside the dac's top 60 dB and never above 0 dB
object HardwareVolumeCurve {
    const val USABLE_DB = 60.0

    fun top(level: HardwareLevel): Double = if (level.maxDb > 0 && level.minDb < 0) 0.0 else level.maxDb
    fun floor(level: HardwareLevel): Double = maxOf(level.minDb, top(level) - USABLE_DB)

    fun dbFor(gain: Double, level: HardwareLevel): Double =
        if (gain <= 0.0) floor(level) else (20 * log10(gain) + top(level)).coerceIn(floor(level), top(level))

    fun gainFor(level: HardwareLevel): Double = if (level.muted) 0.0 else unmutedGainFor(level)

    fun unmutedGainFor(level: HardwareLevel): Double = 10.0.pow((level.db.coerceIn(floor(level), top(level)) - top(level)) / 20)
}

// while an exclusive stream plays, the app's volume moves the dac and leaves the samples untouched; turns of the
// dac's own knob come back as app volume. every dac call runs on one background thread
internal class HardwareVolumeDriver(
    private val softwareGain: (Double) -> Unit,
    private val onLevel: (Double?) -> Unit,
    private val onDacChange: (Double) -> Unit,
    // the device that plays next while no output is open, null while one is
    private val next: () -> String? = { null },
    private val pollMs: Long = 1_000,
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "aurora-dac-volume").apply { isDaemon = true }
    },
) : AutoCloseable {
    // guards the hand-over between software gain and the dac so the two never both attenuate
    private val lock = Any()
    @Volatile private var gain = 1.0
    @Volatile var active = false
        private set

    /**
     * A dac that was handed back. [own] is its own level, [left] the one it still stands at when it couldn't get that back.
     * [loudest] is how loud it last was or was set to, so it starts again no louder; null is as on first contact.
     */
    private class Resting(val control: HardwareVolume, val own: HardwareLevel, var left: HardwareLevel?, var loudest: Double?)

    // worker thread only
    private var device: String? = null
    private var control: HardwareVolume? = null
    private var original: HardwareLevel? = null
    private var written: HardwareLevel? = null
    // the volume it was heard at last, or would be without the mute, so never silence
    private var heard = 1.0
    private var requested: Pair<Double, Boolean>? = null
    private val resting = HashMap<String, Resting>()
    // something else plays for a while
    private var shared = false
    private var polling: ScheduledFuture<*>? = null

    /**
     * With [unmute] the volume from before the silence comes back. It may be another device's, so this one gets at most what
     * was last heard on it.
     */
    fun setGain(value: Double, unmute: Boolean = false) {
        synchronized(lock) {
            gain = value
            if (active) engage() else softwareGain(value)
        }
        val next = next()
        run {
            if (control != null) {
                // no longer active, it is about to be handed back and the newest volume is not meant for it
                if (!active) return@run
                if (unmute && gain == value) limit(heard)
                push()
            } else if (value > INAUDIBLE && !shared) resting[next]?.let { dac ->
                val loudest = dac.loudest ?: return@let
                if (!unmute) dac.loudest = value else if (gain == value) limit(loudest)
            }
        }
    }

    // a reopen on the same dac (a new sample rate) keeps its level; a new dac starts from the quieter of the two
    fun attach(deviceId: String, open: () -> HardwareVolume?): Future<*>? = run {
        if (deviceId != device) {
            val known = resting.remove(deviceId)
            handBack(tell = known == null)
            resting.values.forEach(::settle)
            val candidate = runCatching(open).getOrNull()
            val level = candidate?.let(::read)
            if (candidate == null || level == null) {
                if (known != null) resting[deviceId] = known.apply { loudest = null }
                softwareGain(gain)
                onLevel(null)
                return@run
            }
            val before = known?.takeIf { same(level, it.own) || it.left?.let { left -> same(level, left) } == true }
            val own = before?.own ?: level
            // a quieter dac keeps its level, so first contact never gets louder
            val loudest = before?.loudest ?: HardwareVolumeCurve.unmutedGainFor(own)
            device = deviceId
            control = candidate
            original = own
            written = level
            heard = if (gain > INAUDIBLE) minOf(gain, loudest) else loudest
            // muted by hand, it stays silent until somebody wants to hear it
            limit(if (level.muted && before?.loudest == null) 0.0 else loudest)
            push()
        } else if (control != null) {
            follow()
            push()
        }
        if (control == null) return@run
        synchronized(lock) {
            active = true
            engage()
        }
        push()
        onLevel(written?.db)
        if (polling == null) polling = worker.scheduleWithFixedDelay({ follow() }, pollMs, pollMs, TimeUnit.MILLISECONDS)
    }

    // leaving exclusive mode or turning the feature off hands the dac back as it was found; software volume returns at
    // once so nothing rendered from here on is louder than asked
    fun release() = letGo { resting.values.forEach { it.loudest = null } }

    /** Music plays on [deviceId] with software volume, so on top of the dac's own level; an output without a name may be any of them. */
    fun elsewhere(deviceId: String?) = letGo {
        if (deviceId != null) resting[deviceId]?.loudest = null
        else resting.values.forEach { dac -> dac.loudest = dac.loudest?.let { minOf(it, HardwareVolumeCurve.unmutedGainFor(dac.own)) } }
    }

    /**
     * Hands the dac back while nothing plays or, [shared], while something else plays on it at the dac's own level. Afterwards
     * the app's volume counts again, unless the dac was turned in the meantime.
     */
    fun lend(shared: Boolean = false) {
        val now = gain
        val next = next()
        // the level it plays at stays known, or every longer pause counts as a change of the output
        letGo(tell = false) {
            val ended = this.shared && !shared
            this.shared = shared
            // turned up for what was shared, the music goes on as loud as that was heard, on top of the dac's own level
            if (ended) resting[next]?.let { dac ->
                val level = read(dac.control) ?: return@let
                val loudest = maxOf(dac.loudest ?: return@let, now * HardwareVolumeCurve.gainFor(level))
                dac.loudest = loudest
                // moved again since then, the new one counts
                if (gain == now) limit(loudest)
            }
        }
    }

    /** A device is there again. */
    fun returned(deviceId: String) {
        run { resting[deviceId]?.let(::settle) }
    }

    override fun close() {
        letGo {}
        worker.shutdown()
        runCatching { worker.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private fun run(task: () -> Unit): Future<*>? = runCatching { worker.submit(task) }.getOrNull()

    private fun letGo(tell: Boolean = true, then: () -> Unit) {
        disengage()
        run {
            handBack(tell = tell)
            resting.values.forEach(::settle)
            then()
        }
    }

    private fun limit(loudest: Double) {
        synchronized(lock) {
            if (gain <= loudest) return
            gain = loudest
            if (!active) softwareGain(loudest)
        }
        onDacChange(loudest)
    }

    // still where a song left it, a dac that went away gets its own level back
    private fun settle(dac: Resting) {
        val left = dac.left ?: return
        val level = read(dac.control) ?: return
        if (!same(level, left) || write(dac.control, dac.own)) dac.left = null
    }

    private fun same(a: HardwareLevel, b: HardwareLevel) = abs(a.db - b.db) <= FOLLOW_TOLERANCE_DB && a.muted == b.muted

    // a single failed answer is no lost dac yet
    private fun read(control: HardwareVolume) = runCatching { control.read() }.getOrNull() ?: runCatching { control.read() }.getOrNull()

    private fun write(control: HardwareVolume, level: HardwareLevel) = runCatching { control.write(level.db, level.muted) }.getOrDefault(false)

    private fun push() {
        val control = control ?: return
        val level = read(control) ?: return lose()
        val gain = gain
        val db = HardwareVolumeCurve.dbFor(gain, level)
        val mute = gain <= 0.0
        if (gain > INAUDIBLE) heard = gain
        val last = written
        // a dac snaps to its own steps, so asking again for the same level is not a change
        val unchanged = last != null && abs(level.db - last.db) < STEP_EPSILON_DB && level.muted == last.muted &&
            requested?.let { (askedDb, askedMute) -> abs(askedDb - db) < STEP_EPSILON_DB && askedMute == mute } == true
        if (mute == level.muted && abs(db - level.db) < STEP_EPSILON_DB || unchanged) {
            written = level
            return
        }
        if (!runCatching { control.write(db, mute) }.getOrDefault(false)) return lose()
        requested = db to mute
        written = read(control) ?: return lose()
        if (active) onLevel(written?.db)
    }

    private fun follow() {
        val control = control ?: return
        val level = read(control) ?: return lose()
        val last = written ?: return
        if (same(level, last)) return
        written = level
        // the volume asked for before the turn may be asked for again
        requested = null
        val dacGain = HardwareVolumeCurve.gainFor(level)
        if (dacGain > 0) heard = dacGain
        synchronized(lock) {
            gain = dacGain
            if (active) engage()
        }
        onDacChange(dacGain)
        if (active) onLevel(level.db)
    }

    // silence stays in software too, since not every dac can mute and its floor is still audible
    private fun engage() = softwareGain(if (gain <= 0.0) 0.0 else 1.0)

    private fun disengage() = synchronized(lock) {
        if (active) {
            active = false
            softwareGain(gain)
        }
    }

    // the dac vanished or stopped answering; software volume takes over without touching it again
    private fun lose() = handBack(restore = false)

    private fun handBack(restore: Boolean = true, tell: Boolean = true) {
        polling?.cancel(false)
        polling = null
        val id = device
        val previous = control
        val own = original
        val last = written
        device = null
        control = null
        original = null
        written = null
        requested = null
        disengage()
        if (id != null && previous != null && own != null && last != null) {
            resting[id] = Resting(previous, own, last.takeUnless { restore && write(previous, own) }, heard)
        }
        if (tell) onLevel(null)
    }

    private companion object {
        // the slider's first percent, which unmuting in the app never goes back to either
        const val INAUDIBLE = 1.001e-6
        const val STEP_EPSILON_DB = 0.01
        const val FOLLOW_TOLERANCE_DB = 0.5
    }
}
