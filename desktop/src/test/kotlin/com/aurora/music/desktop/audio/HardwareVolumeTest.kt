package com.aurora.music.desktop.audio

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal class FakeDac(
    @Volatile var db: Double = 0.0,
    @Volatile var muted: Boolean = false,
    private val minDb: Double = -127.0,
    private val maxDb: Double = 0.0,
    private val stepDb: Double = 0.0,
    private val log: MutableList<String>? = null,
) : HardwareVolume {
    @Volatile var gone = false
    // answers that fail before it answers again
    val silences = AtomicInteger()
    val writes = CopyOnWriteArrayList<Pair<Double, Boolean>>()

    override fun read(): HardwareLevel? = if (gone || silences.getAndUpdate { maxOf(0, it - 1) } > 0) null else HardwareLevel(minDb, maxDb, db, muted)

    override fun write(db: Double, mute: Boolean): Boolean {
        if (gone) return false
        val clamped = db.coerceIn(minDb, maxDb)
        this.db = if (stepDb > 0) maxDb - ceil((maxDb - clamped) / stepDb - 1e-9) * stepDb else clamped
        muted = mute
        writes += db to mute
        log?.add("dac $db")
        return true
    }
}

class HardwareVolumeTest {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val log = CopyOnWriteArrayList<String>()
    private val software = CopyOnWriteArrayList<Double>()
    private val levels = CopyOnWriteArrayList<Double?>()
    private val followed = CopyOnWriteArrayList<Double>()
    @Volatile private var next: String? = null
    private val driver = HardwareVolumeDriver(
        softwareGain = {
            software += it
            log += "software $it"
        },
        onLevel = { levels += it },
        onDacChange = { followed += it },
        next = { next },
        pollMs = 20,
        worker = worker,
    )

    @After fun tearDown() {
        driver.close()
        worker.shutdownNow()
    }

    @Test fun curveMapsGainOntoTheTopSixtyDbAndNeverAboveZero() {
        val boosted = HardwareLevel(-127.0, 6.0, 0.0, false)
        assertEquals(0.0, HardwareVolumeCurve.top(boosted), 0.0)
        assertEquals(-60.0, HardwareVolumeCurve.floor(boosted), 0.0)
        assertEquals(-20.0, HardwareVolumeCurve.dbFor(0.1, boosted), 1e-9)
        assertEquals(0.0, HardwareVolumeCurve.dbFor(1.0, boosted), 1e-9)
        assertEquals(-60.0, HardwareVolumeCurve.dbFor(1e-6, boosted), 1e-9)
        assertEquals(-60.0, HardwareVolumeCurve.dbFor(0.0, boosted), 1e-9)

        val attenuator = HardwareLevel(-100.0, -10.0, -30.0, false)
        assertEquals(-10.0, HardwareVolumeCurve.top(attenuator), 0.0)
        assertEquals(-70.0, HardwareVolumeCurve.floor(attenuator), 0.0)
        assertEquals(0.1, HardwareVolumeCurve.gainFor(attenuator), 1e-9)

        val narrow = HardwareLevel(-30.0, 0.0, -45.0, false)
        assertEquals(-30.0, HardwareVolumeCurve.floor(narrow), 0.0)
        assertEquals(10.0.pow(-1.5), HardwareVolumeCurve.gainFor(narrow), 1e-9)
        assertEquals(0.0, HardwareVolumeCurve.gainFor(narrow.copy(muted = true)), 0.0)
        for (gain in listOf(0.002, 0.03, 0.4, 0.97)) {
            assertEquals(gain, HardwareVolumeCurve.gainFor(boosted.copy(db = HardwareVolumeCurve.dbFor(gain, boosted))), 1e-9)
        }
    }

    @Test fun aQuieterAppSetsTheDacBeforeSoftwareVolumeStepsAside() {
        val dac = FakeDac(db = 0.0, log = log)
        driver.setGain(0.1)
        driver.attach("dac") { dac }
        flush()
        assertTrue(driver.active)
        assertEquals(-20.0, dac.db, 1e-9)
        assertFalse(dac.muted)
        assertEquals(listOf("software 0.1", "dac -20.0", "software 1.0"), log.map { it.replace(Regex("(-?\\d+\\.\\d)\\d+"), "$1") })
        assertTrue(followed.isEmpty())
        assertEquals(-20.0, levels.last()!!, 1e-9)
    }

    @Test fun aQuieterDacKeepsItsLevelAndTheAppFollows() {
        val dac = FakeDac(db = -40.0)
        driver.setGain(0.5)
        driver.attach("dac") { dac }
        flush()
        assertTrue(dac.writes.isEmpty())
        assertEquals(0.01, followed.single(), 1e-9)
        assertEquals(1.0, software.last(), 0.0)
    }

    @Test fun appVolumeMovesTheDacAndSilenceStaysInSoftware() {
        val dac = FakeDac(db = 0.0, stepDb = 0.5)
        driver.attach("dac") { dac }
        flush()
        driver.setGain(0.3)
        flush()
        assertEquals(1.0, software.last(), 0.0)
        assertTrue(dac.db <= 20 * log10(0.3))
        assertEquals(floor(20 * log10(0.3) / 0.5) * 0.5, dac.db, 1e-9)
        assertEquals(dac.db, levels.last()!!, 1e-9)
        val writes = dac.writes.size
        driver.setGain(0.3)
        flush()
        assertEquals(writes, dac.writes.size)
        driver.setGain(0.0)
        flush()
        assertTrue(dac.muted)
        assertEquals(0.0, software.last(), 0.0)
        driver.setGain(0.5)
        flush()
        assertFalse(dac.muted)
        assertEquals(1.0, software.last(), 0.0)
    }

    @Test fun turningTheDacKnobComesBackAsAppVolume() {
        val dac = FakeDac(db = 0.0)
        driver.attach("dac") { dac }
        flush()
        dac.db = -0.3
        Thread.sleep(80)
        flush()
        assertTrue(followed.isEmpty())
        dac.db = -12.0
        eventually { followed.isNotEmpty() }
        assertEquals(10.0.pow(-12.0 / 20), followed.last(), 1e-9)
        assertTrue(dac.writes.isEmpty())
        // the volume from before the turn can be asked for again
        driver.setGain(0.1)
        flush()
        dac.db = -4.0
        eventually { followed.size == 2 }
        driver.setGain(0.1)
        flush()
        assertEquals(-20.0, dac.db, 1e-9)
        // and what it was turned to comes back after a mute in the app
        dac.db = -4.0
        eventually { followed.size == 3 }
        mute()
        unmute(-4.0)
        assertEquals(-4.0, dac.db, 1e-9)
    }

    @Test fun reopeningTheSameDacKeepsItsLevelAndReleaseHandsItBack() {
        val dac = FakeDac(db = -6.0)
        driver.setGain(0.1)
        var opens = 0
        driver.attach("dac") { dac.also { opens++ } }
        driver.attach("dac") { dac.also { opens++ } }
        flush()
        assertEquals(1, opens)
        assertEquals(-20.0, dac.db, 1e-9)
        driver.release()
        flush()
        assertFalse(driver.active)
        assertEquals(-6.0, dac.db, 0.0)
        assertEquals(0.1, software.last(), 0.0)
        assertNull(levels.last())
    }

    @Test fun aDacThatWasLentOutTakesTheVolumeOfTheAppAgain() {
        val dac = FakeDac(db = -6.0)
        driver.setGain(0.1)
        driver.attach("dac") { dac }
        flush()
        driver.setGain(1.0)
        flush()
        assertEquals(0.0, dac.db, 1e-9)
        driver.lend()
        flush()
        assertFalse(driver.active)
        assertEquals(-6.0, dac.db, 0.0)
        assertEquals(1.0, software.last(), 0.0)
        driver.attach("dac") { dac }
        flush()
        assertEquals(0.0, dac.db, 1e-9)
        assertTrue(followed.isEmpty())
        // the pause was no change of the level it plays at
        assertEquals(0.0, levels.last()!!, 1e-9)
        assertFalse(null in levels.drop(levels.indexOfFirst { it != null }))
        driver.lend()
        flush()
        // somebody turned it down for something else, so the music doesn't come back louder than that
        dac.db = -30.0
        driver.attach("dac") { dac }
        flush()
        assertEquals(-30.0, dac.db, 0.0)
        assertEquals(10.0.pow(-30.0 / 20), followed.single(), 1e-9)
    }

    @Test fun aDacThatWasSharedForAWhileTakesTheVolumeOfTheAppAgain() {
        val dac = FakeDac(db = -30.0)
        play(dac)
        assertEquals(1, followed.size)
        volume(-4.0)
        driver.lend(shared = true)
        flush()
        assertEquals(-30.0, dac.db, 0.0)
        rest()
        play(dac)
        assertEquals(-4.0, dac.db, 1e-9)
        share(-10.0)
        play(dac)
        assertEquals(-10.0, dac.db, 1e-9)
        // paused before, and turned up in the silence after it
        rest()
        share()
        volume(-2.0)
        play(dac)
        assertEquals(-2.0, dac.db, 1e-9)
        assertEquals(1, followed.size)
        // turned up to hear what was shared, which was quieter by the dac's own level. The volume goes back as that ends, so
        // what is set from there on is heard
        for (after in listOf(null, -1.0)) {
            rest()
            share(0.0)
            assertEquals(10.0.pow(-2.0 / 20), followed.last(), 1e-9)
            after?.let(::volume)
            play(dac)
            assertEquals(after ?: -2.0, dac.db, 1e-9)
        }
        assertEquals(3, followed.size)
    }

    // at full level the dac takes nothing off, so what was shared was as loud as the app said
    @Test fun aVolumeTurnedUpForSomethingSharedStaysWhenItWasHeardThatLoud() {
        for ((own, heard) in mapOf(0.0 to -6.0, -8.0 to -14.0, -30.0 to -20.0)) {
            val dac = FakeDac(db = own)
            volume(-30.0)
            play(dac, "$own")
            volume(-20.0)
            share(-6.0, "$own")
            play(dac, "$own")
            assertEquals(heard, dac.db, 1e-9)
            // muted before, and unmuted to hear it
            driver.setGain(0.0)
            share(-6.0, "$own")
            play(dac, "$own")
            assertFalse(dac.muted)
            assertEquals(heard, dac.db, 1e-9)
            driver.release()
        }
        // on a dac that somebody muted nothing was heard
        val dac = FakeDac(db = -10.0)
        volume(-20.0)
        play(dac)
        rest()
        dac.muted = true
        share(-2.0)
        assertEquals(0.1, followed.last(), 1e-9)
    }

    // calls to a dac take their time, so its thread may be behind the slider
    @Test fun aVolumeSetWhileTheDacIsHandedBackIsNotMeantForIt() {
        val dac = FakeDac(db = -8.0)
        fun behind(block: () -> Unit) {
            val gate = CountDownLatch(1)
            worker.submit { gate.await() }
            block()
            gate.countDown()
            flush()
        }
        volume(-20.0)
        play(dac)
        behind {
            driver.setGain(0.05)
            driver.lend(shared = true)
            driver.setGain(1.0)
        }
        assertTrue(dac.writes.all { it.first <= -8.0 })
        assertEquals(-8.0, dac.db, 0.0)
        next = "dac"
        behind {
            driver.lend()
            driver.setGain(0.7)
        }
        assertTrue(followed.isEmpty())
        play(dac)
        assertEquals(20 * log10(0.7), dac.db, 1e-9)
    }

    // the system keeps the level of a dac that is unplugged, and other programs would then play on it as loud as the music
    @Test fun aDacPulledOutDuringASongGetsItsLevelBack() {
        for (idle in listOf(true, false)) {
            val dac = FakeDac(db = -30.0)
            val name = "dac $idle"
            fun pull() {
                volume(-4.0)
                assertEquals(-4.0, dac.db, 1e-9)
                dac.gone = true
                if (idle) rest("speakers") else eventually { !driver.active }
                flush()
                assertEquals(-4.0, dac.db, 1e-9)
                dac.gone = false
            }
            play(dac, name)
            pull()
            // turned up for another device in the meantime
            driver.elsewhere("speakers")
            volume(0.0)
            if (idle) {
                driver.returned(name)
                flush()
                assertEquals(-30.0, dac.db, 0.0)
            }
            play(dac, name)
            assertEquals(-4.0, dac.db, 1e-9)
            assertEquals(10.0.pow(-4.0 / 20), followed.last(), 1e-9)
            rest(name)
            assertEquals(-30.0, dac.db, 0.0)
            // whoever set it since then wanted it that way
            play(dac, name)
            pull()
            dac.db = -12.0
            driver.returned(name)
            flush()
            assertEquals(-12.0, dac.db, 0.0)
            driver.release()
        }
    }

    // headphones at full level would otherwise start as loud as the speakers were turned up
    @Test fun aDacStartsAtMostAsLoudAsItWasBeforeAnotherOnePlayed() {
        for (own in listOf(0.0, -30.0)) for (pulled in listOf(true, false)) for (other in listOf<FakeDac?>(FakeDac(db = 0.0), null)) {
            val name = "headphones $own $pulled ${other != null}"
            val headphones = FakeDac(db = own)
            fun playOther(db: Double) {
                play(other, "other $name")
                volume(db)
                rest("other $name")
            }
            volume(-30.0)
            play(headphones, name)
            volume(-20.0)
            headphones.gone = pulled
            rest("other $name")
            playOther(-4.0)
            headphones.gone = false
            driver.returned(name)
            flush()
            assertEquals(name, own, headphones.db, 0.0)
            volume(-3.0)
            play(headphones, name)
            assertEquals(name, -20.0, headphones.db, 1e-9)
            assertEquals(name, 0.1, followed.last(), 1e-9)
            // never touched on the other one, it plays on as before
            val moves = followed.size
            playOther(-20.0)
            play(headphones, name)
            assertEquals(name, -20.0, headphones.db, 1e-9)
            // picked and turned up before anything plays, even when the other one is looked at again in between
            rest(name)
            volume(-10.0)
            next = "other $name"
            volume(-8.0)
            next = name
            volume(-9.0)
            play(headphones, name)
            assertEquals(name, -9.0, headphones.db, 1e-9)
            assertEquals(name, moves, followed.size)
            // muted while it plays, after it or before it, it is neither silent nor louder once the other one was turned up
            val mute = { driver.setGain(0.0) }
            for (muted in listOf(mute, { rest(name); mute() }, { playOther(-4.0); mute(); play(headphones, name) })) {
                muted()
                playOther(-4.0)
                play(headphones, name)
                assertEquals(name, -9.0, headphones.db, 1e-9)
            }
            driver.release()
            flush()
            assertEquals(name, own, headphones.db, 0.0)
        }
    }

    // software volume plays on top of the dac's own level, as when exclusive mode was refused, and so can an output without a name
    @Test fun aDacThatPlayedWithSoftwareVolumeStartsFromItsOwnLevel() {
        val dac = FakeDac(db = -30.0)
        val ways = mapOf<String?, () -> Unit>("refused" to { driver.elsewhere("dac") }, "no volume" to { play(null) },
            "by hand" to { driver.release() }, null to { driver.elsewhere(null) })
        for ((way, plays) in ways) {
            volume(-30.0)
            play(dac)
            volume(-4.0)
            rest()
            next = null
            plays()
            volume(-2.0)
            assertFalse(driver.active)
            rest()
            // still by ear on top of that level
            if (way != null) volume(0.0)
            play(dac)
            assertEquals(way, -30.0, dac.db, 1e-9)
            driver.release()
        }
        // one that was muted before aurora came can still be heard
        val muted = FakeDac(db = -30.0, muted = true)
        play(muted, "muted")
        volume(-30.0)
        rest("muted")
        driver.elsewhere(null)
        play(muted, "muted")
        assertEquals(-30.0, muted.db, 1e-9)
        assertFalse(muted.muted)
    }

    // the volume from before the mute may be what the speakers were turned up to
    @Test fun unmutingBringsBackWhatWasLastHeardOnThatDac() {
        for (own in listOf(0.0, -40.0)) for (paused in listOf(true, false)) {
            val name = "headphones $own $paused"
            val headphones = FakeDac(db = own)
            volume(-40.0)
            play(headphones, name)
            volume(-30.0)
            rest("speakers")
            driver.elsewhere("speakers")
            volume(-4.0)
            mute()
            rest(name)
            // the slider's first percent is no volume to come back to
            volume(-140.0)
            mute()
            if (!paused) play(headphones, name)
            unmute(-4.0)
            assertEquals(name, 10.0.pow(-30.0 / 20), followed.last(), 1e-9)
            play(headphones, name)
            assertEquals(name, -30.0, headphones.db, 1e-9)
            assertFalse(headphones.muted)
            // its own volume comes back as it was, and the slider can still go anywhere
            val moves = followed.size
            for (quiet in listOf(-30.0, -140.0)) {
                volume(quiet)
                mute()
                unmute(-30.0)
                assertEquals(name, -30.0, headphones.db, 1e-9)
            }
            mute()
            volume(-10.0)
            assertEquals(name, -10.0, headphones.db, 1e-9)
            assertEquals(name, moves, followed.size)
            driver.release()
        }
        // silent from the start, it still begins with the quieter of the two
        val dac = FakeDac(db = -30.0)
        mute()
        play(dac)
        unmute(-6.0)
        assertEquals(-30.0, dac.db, 1e-9)
        assertFalse(dac.muted)
        // turned up for a preview that ended while it was muted
        volume(-20.0)
        rest()
        driver.lend(shared = true)
        volume(0.0)
        mute()
        rest()
        unmute(0.0)
        assertEquals(0.1, followed.last(), 1e-9)
        play(dac)
        assertEquals(-20.0, dac.db, 1e-9)
    }

    @Test fun aDacThatStopsAnsweringIsNotLeftAtTheLevelOfTheMusic() {
        val dac = FakeDac(db = -30.0)
        volume(-30.0)
        play(dac)
        volume(-4.0)
        // a single failed answer is nothing
        dac.silences.set(1)
        eventually { dac.silences.get() == 0 }
        flush()
        assertTrue(driver.active)
        fun lose() {
            dac.gone = true
            eventually { !driver.active }
            dac.gone = false
        }
        // both volumes apply now, and what is turned up against that doesn't count once only one of them does
        for (between in listOf<(() -> Unit)?>(null, { rest() }, { play(FakeDac(), "another one") })) {
            lose()
            volume(0.0)
            assertEquals(-4.0, dac.db, 1e-9)
            between?.let {
                it()
                assertEquals(-30.0, dac.db, 0.0)
            }
            play(dac)
            assertEquals(-4.0, dac.db, 1e-9)
        }
        lose()
        driver.close()
        assertEquals(-30.0, dac.db, 0.0)
    }

    @Test fun anotherDacRestoresTheFirst() {
        val first = FakeDac(db = -3.0)
        val second = FakeDac(db = 0.0)
        driver.setGain(0.5)
        driver.attach("a") { first }
        driver.attach("b") { second }
        flush()
        assertEquals(-3.0, first.db, 0.0)
        assertEquals(20 * log10(0.5), second.db, 1e-9)
    }

    @Test fun aVanishedDacFallsBackToSoftwareWithoutWritingIt() {
        val dac = FakeDac(db = 0.0)
        driver.setGain(0.2)
        driver.attach("dac") { dac }
        flush()
        val writes = dac.writes.size
        dac.gone = true
        eventually { !driver.active }
        assertEquals(0.2, software.last(), 0.0)
        assertEquals(writes, dac.writes.size)
    }

    @Test fun aDeviceWithoutHardwareVolumeKeepsSoftwareVolume() {
        driver.setGain(0.4)
        driver.attach("dac") { null }
        flush()
        assertFalse(driver.active)
        assertEquals(0.4, software.last(), 0.0)
        driver.setGain(0.6)
        assertEquals(0.6, software.last(), 0.0)
    }

    private fun volume(db: Double) {
        driver.setGain(10.0.pow(db / 20))
        flush()
    }

    // the app's own mute button
    private fun mute() {
        driver.setGain(0.0)
        flush()
    }

    private fun unmute(db: Double) {
        driver.setGain(10.0.pow(db / 20), unmute = true)
        flush()
    }

    // as the engine does it: a device plays next only while no output is open
    private fun play(dac: HardwareVolume?, name: String = "dac") {
        next = null
        driver.attach(name) { dac }
        flush()
    }

    private fun rest(name: String = "dac") {
        next = name
        driver.lend()
        flush()
    }

    private fun share(db: Double? = null, name: String = "dac") {
        next = name
        driver.lend(shared = true)
        db?.let(::volume)
        rest(name)
    }

    private fun flush() = worker.submit {}.get()
}
