package com.aurora.music.desktop.audio

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

data class HardwareLevel(val minDb: Double, val maxDb: Double, val db: Double, val muted: Boolean, val canMute: Boolean = true)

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
    @Volatile var gain = 1.0
        private set(value) {
            field = value
            if (value > INAUDIBLE) audible = value
        }
    // the volume from before the silence, on whatever device
    @Volatile private var audible = 1.0
    // the silence is that of a dac muted by hand, and the app's volume was not touched since
    @Volatile private var mutedByHand = false
    // the volume that unmuting asked for, of which a dac gets at most what was last heard on it
    @Volatile private var unmuted: Double? = null
    @Volatile var active = false
        private set
    // the dac asked for last, null once aurora let go of it
    private var wanted: String? = null

    /**
     * A dac that was handed back. [own] is its own level, [left] the one it still stands at when it couldn't get that back.
     * [loudest] is how loud it last was or was set to, so it starts again no louder; null is as on first contact.
     * [silenced] by hand while aurora had it, which ends for other programs too once it is heard again.
     */
    private class Resting(val control: HardwareVolume, var own: HardwareLevel, var left: HardwareLevel?, var loudest: Double?, var silenced: Boolean)

    // worker thread only, but for the look that attach takes at the device
    @Volatile private var device: String? = null
    private var control: HardwareVolume? = null
    private var original: HardwareLevel? = null
    private var written: HardwareLevel? = null
    // the volume it was heard at last, or would be without the mute, so never silence
    private var heard = 1.0
    // muted by hand while aurora has it, by the keyboard for example, and not heard since
    private var silenced = false
    private var requested: Pair<Double, Boolean>? = null
    private val resting = HashMap<String, Resting>()
    // something else plays for a while on that device, with the volume that was set for it there
    private var shared = false
    private var sharedOn: String? = null
    private var sharedAt: Double? = null
    // the device that music plays on with software volume
    private var outside: String? = null
    private var polling: ScheduledFuture<*>? = null

    /**
     * With [unmute] the volume from before the silence comes back. It may be another device's, so this one gets at most what
     * was last heard on it.
     */
    fun setGain(value: Double, unmute: Boolean = false) {
        synchronized(lock) {
            gain = value
            mutedByHand = false
            unmuted = value.takeIf { unmute }
            if (active) engage() else softwareGain(value)
        }
        val next = next()
        run {
            if (control != null) {
                // no longer active, it is about to be handed back and the newest volume is not meant for it
                if (active) push()
                return@run
            }
            if (shared) unsilence(next) else if (next == null) heardOutside(limited = unmute && gain == value)
            if (value > INAUDIBLE) resting[next]?.let { dac ->
                if (unmute) {
                    if (gain == value) limit(dac, sharedAt.takeIf { next == sharedOn })
                } else if (shared) sharedAt = value else if (dac.loudest != null) dac.loudest = value
            }
        }
    }

    // a reopen on the same dac (a new sample rate) keeps its level; a new dac starts from the quieter of the two
    fun attach(deviceId: String, open: () -> HardwareVolume?): Future<*>? {
        // the dac before may keep the worker waiting, and its level says nothing about this one
        synchronized(lock) {
            wanted = deviceId
            if (deviceId != device) disengage()
        }
        return run { start(deviceId, open) }
    }

    private fun start(deviceId: String, open: () -> HardwareVolume?) {
        if (deviceId != device) {
            val known = resting.remove(deviceId)
            handBack(tell = known == null)
            resting.values.forEach(::settle)
            // it may take longer to answer than the music waits
            known?.loudest?.let { synchronized(lock) { softwareGain(minOf(gain, it)) } }
            val candidate = runCatching(open).getOrNull()
            val level = candidate?.let(::read)
            if (candidate == null || level == null) {
                if (known != null) resting[deviceId] = known
                playsOn(deviceId)
                synchronized(lock) { softwareGain(gain) }
                onLevel(null)
                return
            }
            // where it was left, unless somebody turned it since then
            val last = known?.let { listOfNotNull(it.left, it.own) }?.firstOrNull { near(level, it) }
            val own = if (known != null && last != null) known.own.mutedAs(level, last) else level
            val before = known?.loudest.takeIf { last != null }
            // a quieter dac keeps its level, so first contact never gets louder
            val loudest = before ?: HardwareVolumeCurve.unmutedGainFor(own)
            device = deviceId
            control = candidate
            silenced = known?.silenced == true && own.muted
            original = if (silenced) own.copy(muted = false) else own
            written = level
            // unmuted by hand since then, which brings the music back as it does while it plays
            if (known?.own?.muted == true && !level.muted) wake(minOf(audible, loudest))
            val now = gain
            heard = if (now > INAUDIBLE) minOf(now, loudest) else loudest
            // muted by hand, it stays silent until somebody wants to hear it
            limit(if (level.muted && (before == null || last?.muted != true)) 0.0 else loudest)
            push()
        } else if (control != null) {
            follow()
            push()
        }
        if (control == null) return
        synchronized(lock) {
            // something else plays by now, and that still needs the software volume
            if (wanted != deviceId) return softwareGain(gain)
            active = true
            engage()
        }
        push()
        onLevel(written?.db)
        if (polling == null) polling = worker.scheduleWithFixedDelay({ follow() }, pollMs, pollMs, TimeUnit.MILLISECONDS)
    }

    // leaving exclusive mode or turning the feature off hands the dac back as it was found; software volume returns at
    // once so nothing rendered from here on is louder than asked
    fun release() = letGo {
        shared = false
        sharedOn = null
        sharedAt = null
        resting.values.forEach { it.loudest = null }
    }

    /** Music plays on [deviceId] with software volume, so on top of the dac's own level; an output without a name may be any of them. */
    fun elsewhere(deviceId: String?) = letGo {
        playsOn(deviceId ?: ANY)
        if (deviceId == null) resting.values.forEach { dac -> dac.loudest = dac.loudest?.let { minOf(it, HardwareVolumeCurve.unmutedGainFor(dac.own)) } }
    }

    /**
     * Hands the dac back while nothing plays or, [shared], while something else plays on it at the dac's own level. Afterwards
     * the app's volume counts again, unless the dac was turned in the meantime. Told again meanwhile, it may play on another one.
     */
    fun lend(shared: Boolean = false) {
        val now = gain
        val next = next()
        // the level it plays at stays known, or every longer pause counts as a change of the output
        letGo(tell = false) {
            if (shared) unsilence(next)
            val before = sharedOn
            if (shared == this.shared && (!shared || next == before)) return@letGo
            // turned up for what was shared, the music goes on as loud as that was heard, on top of the dac's own level
            resting[before]?.let { dac ->
                val level = read(dac.control) ?: return@let
                dac.loudest = dac.loudest?.let { maxOf(it, now * HardwareVolumeCurve.gainFor(level)) }
            }
            this.shared = shared
            sharedOn = next.takeIf { shared }
            sharedAt = null
            val dac = resting[next] ?: return@letGo
            // moved again since then, the new one counts
            if (gain == now) if (next == before) dac.loudest?.let(::limit) else limit(dac)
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
        synchronized(lock) {
            wanted = null
            disengage()
        }
        run {
            handBack(tell = tell)
            outside = null
            resting.values.forEach(::settle)
            then()
        }
    }

    private fun limit(loudest: Double) {
        synchronized(lock) {
            if (gain <= loudest) return
            take(loudest)
        }
        onDacChange(loudest)
    }

    // still at the level of the music it isn't louder than that was, and turned by hand its own level is limit enough
    private fun limit(dac: Resting, heard: Double? = null) {
        if (dac.left == null && read(dac.control)?.let { near(it, dac.own) } != false) dac.loudest?.let { limit(maxOf(it, heard ?: 0.0)) }
    }

    private fun wake(volume: Double) {
        synchronized(lock) {
            if (!mutedByHand) return
            take(volume)
        }
        onDacChange(volume)
    }

    // what the dac decides counts like the app's volume
    private fun take(value: Double) = synchronized(lock) {
        mutedByHand = value <= 0 && (mutedByHand || gain > 0)
        gain = value
        if (active) engage() else softwareGain(value)
    }

    // still where a song left it, a dac that went away gets its own level back
    private fun settle(dac: Resting) {
        val left = dac.left ?: return
        val level = read(dac.control) ?: return
        if (!near(level, left) || write(dac.control, dac.own.mutedAs(level, left))) dac.left = null
    }

    private fun playsOn(deviceId: String) {
        outside = deviceId
        heardOutside()
    }

    // on top of the dac's own level it may be louder than it ever was; left at that of the music it isn't
    private fun heardOutside(limited: Boolean = true) {
        if (outside == ANY) resting.keys.forEach(::unsilence) else unsilence(outside)
        val dac = resting[outside]?.takeIf { gain > INAUDIBLE && it.left == null } ?: return
        if (limited) limit(dac)
        dac.loudest = null
    }

    // muted by hand while aurora had it and heard with software volume now, so the mute is over for every program
    private fun unsilence(deviceId: String?) {
        val dac = resting[deviceId]?.takeIf { it.silenced && gain > 0 } ?: return
        val level = read(dac.control) ?: return
        if (!write(dac.control, level.copy(muted = false))) return
        dac.silenced = false
        dac.own = dac.own.copy(muted = false)
        dac.left = dac.left?.copy(muted = false)
    }

    private fun near(a: HardwareLevel, b: HardwareLevel) = abs(a.db - b.db) <= FOLLOW_TOLERANCE_DB

    // a mute that changed since [last] was meant for every program
    private fun HardwareLevel.mutedAs(now: HardwareLevel, last: HardwareLevel) = if (now.muted == last.muted) this else copy(muted = now.muted)

    // a single failed answer is no lost dac yet
    private fun read(control: HardwareVolume) = runCatching { control.read() }.getOrNull() ?: runCatching { control.read() }.getOrNull()

    private fun write(control: HardwareVolume, level: HardwareLevel) = runCatching { control.write(level.db, level.muted) }.getOrDefault(false)

    private fun push() {
        val control = control ?: return
        val level = read(control) ?: return lose()
        turned(level)
        if (gain == unmuted) limit(heard)
        val gain = gain
        val mute = gain <= 0.0
        if (!mute) silenced = false
        if (gain > INAUDIBLE) heard = gain
        // a muted dac stands where the volume was before the silence, so that unmuting it by hand brings that back
        val db = HardwareVolumeCurve.dbFor(if (mute && level.canMute) minOf(heard, audible) else gain, level)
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
        written = level.copy(db = db, muted = mute && level.canMute)
        // muted by hand in that moment, the next look has to find it
        written = read(control)?.let { if (it.muted && !mute) it.copy(muted = false) else it } ?: return lose()
        if (active) onLevel(written?.db)
    }

    private fun follow(closed: Boolean = false) {
        val control = control ?: return
        val now = read(control) ?: return lose()
        val last = written ?: now
        // a dac may go back to a state of its own once its stream is closed, and that must not make it louder
        val ours = last.muted && !silenced && original?.muted == false
        val level = if (closed) now.copy(db = minOf(now.db, last.db), muted = now.muted || ours && !near(now, last)) else now
        if (!turned(level)) return
        val dacGain = HardwareVolumeCurve.gainFor(level)
        take(dacGain)
        onDacChange(dacGain)
        if (active) onLevel(level.db)
    }

    // whether somebody turned or muted it since it was looked at last
    private fun turned(level: HardwareLevel): Boolean {
        val last = written ?: return false
        if (near(level, last) && level.muted == last.muted) return false
        written = level
        if (level.muted != last.muted) {
            silenced = level.muted
            if (!silenced) original = original?.copy(muted = false)
        }
        // the volume asked for before the turn may be asked for again
        requested = null
        // turned while it is muted, it comes back like that
        if (!level.muted || !near(level, last)) {
            val now = HardwareVolumeCurve.unmutedGainFor(level)
            // a dac may only report another level because it is muted, and that must not make it louder
            heard = if (level.muted && !last.muted) minOf(heard, now) else now
            synchronized(lock) { if (gain <= INAUDIBLE) audible = heard }
        }
        return true
    }

    // silence stays in software too, since not every dac can mute
    private fun engage() = softwareGain(if (gain <= 0.0) 0.0 else 1.0)

    private fun disengage() = synchronized(lock) {
        if (active) {
            active = false
            softwareGain(gain)
        }
    }

    // the dac vanished or stopped answering; software volume takes over without touching it again
    private fun lose() {
        val lost = device
        handBack(restore = false)
        outside = lost
    }

    private fun handBack(restore: Boolean = true, tell: Boolean = true) {
        // turned or muted by hand since the last look
        if (restore) follow(closed = true)
        polling?.cancel(false)
        polling = null
        val id = device
        val previous = control
        // muted by hand, other programs stay silent too
        val own = original?.let { it.copy(muted = it.muted || silenced) }
        val ours = silenced && original?.muted == false
        val last = written
        device = null
        control = null
        original = null
        written = null
        requested = null
        disengage()
        if (id != null && previous != null && own != null && last != null) {
            resting[id] = Resting(previous, own, last.takeUnless { restore && write(previous, own) }, heard, ours)
        }
        if (tell) onLevel(null)
    }

    private companion object {
        // the slider's first percent, which unmuting in the app never goes back to either
        const val INAUDIBLE = 1.001e-6
        // an output without a name, which may be on any of the dacs
        const val ANY = ""
        const val STEP_EPSILON_DB = 0.01
        const val FOLLOW_TOLERANCE_DB = 0.5
    }
}
