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
    private val canMute: Boolean = true,
) : HardwareVolume {
    @Volatile var gone = false
    // answers that fail before it answers again
    val silences = AtomicInteger()
    val writes = CopyOnWriteArrayList<Pair<Double, Boolean>>()

    override fun read(): HardwareLevel? = if (gone || silences.getAndUpdate { maxOf(0, it - 1) } > 0) null else HardwareLevel(minDb, maxDb, db, muted, canMute)

    override fun write(db: Double, mute: Boolean): Boolean {
        if (gone) return false
        val clamped = db.coerceIn(minDb, maxDb)
        this.db = if (stepDb > 0) maxDb - ceil((maxDb - clamped) / stepDb - 1e-9) * stepDb else clamped
        muted = mute && canMute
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
        // it waits where it was heard, unless it can't mute
        assertEquals(floor(20 * log10(0.3) / 0.5) * 0.5, dac.db, 1e-9)
        driver.setGain(0.5)
        flush()
        assertFalse(dac.muted)
        assertEquals(1.0, software.last(), 0.0)
        val plain = FakeDac(db = 0.0, canMute = false)
        play(plain, "plain")
        driver.setGain(0.0)
        flush()
        assertEquals(-60.0, plain.db, 1e-9)
        assertEquals(0.0, software.last(), 0.0)
        volume(-20.0)
        assertEquals(-20.0, plain.db, 1e-9)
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

    // a preview may be the first on the headphones since the speakers were turned up, or play on while they are plugged in
    @Test fun somethingSharedKeepsWhatWasLastHeardOnEachDac() {
        val headphones = FakeDac(db = 0.0)
        val speakers = FakeDac(db = 0.0)
        fun turnedUpOnTheSpeakers() {
            play(headphones, "headphones")
            volume(-40.0)
            play(speakers, "speakers")
            volume(-10.0)
        }
        turnedUpOnTheSpeakers()
        rest("headphones")
        driver.lend(shared = true)
        flush()
        assertEquals(0.01, software.last(), 1e-9)
        assertEquals(0.01, followed.last(), 1e-9)
        // turned up since then, it was heard on them
        volume(-20.0)
        rest("headphones")
        play(headphones, "headphones")
        assertEquals(-20.0, headphones.db, 1e-9)
        for (on in listOf("speakers", "another one", null)) for (picked in listOf(true, false)) {
            turnedUpOnTheSpeakers()
            next = on
            driver.lend(shared = true)
            flush()
            next = "headphones"
            // it goes along to them, or is over before that
            if (picked) driver.lend(shared = true)
            flush()
            assertEquals("$on $picked", if (picked) 0.01 else 10.0.pow(-10.0 / 20), software.last(), 1e-9)
            rest("headphones")
            assertEquals("$on $picked", 0.01, followed.last(), 1e-9)
            play(headphones, "headphones")
            assertEquals("$on $picked", -40.0, headphones.db, 1e-9)
        }
        // what was set for it on either of them counts there afterwards
        turnedUpOnTheSpeakers()
        rest("speakers")
        driver.lend(shared = true)
        volume(-5.0)
        next = "headphones"
        driver.lend(shared = true)
        flush()
        assertEquals(0.01, software.last(), 1e-9)
        volume(-20.0)
        var moves = followed.size
        rest("headphones")
        play(headphones, "headphones")
        assertEquals(-20.0, headphones.db, 1e-9)
        assertEquals(moves, followed.size)
        volume(-2.0)
        play(speakers, "speakers")
        assertEquals(-5.0, speakers.db, 1e-9)
        // but not once exclusive mode was switched off meanwhile
        for (muted in listOf(true, false)) {
            rest("headphones")
            driver.lend(shared = true)
            volume(-1.0)
            driver.release()
            turnedUpOnTheSpeakers()
            if (muted) {
                mute()
                rest("headphones")
                unmute(-10.0)
                assertEquals(0.01, software.last(), 1e-9)
            } else {
                rest("speakers")
                driver.lend(shared = true)
                rest("speakers")
            }
            play(headphones, "headphones")
            assertEquals("$muted", -40.0, headphones.db, 1e-9)
        }
        // turned down by hand in the meantime, its own level is limit enough
        turnedUpOnTheSpeakers()
        headphones.db = -20.0
        moves = followed.size
        rest("headphones")
        driver.lend(shared = true)
        flush()
        assertEquals(10.0.pow(-10.0 / 20), software.last(), 1e-9)
        assertEquals(moves, followed.size)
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
        // unmuted while the preview plays, on another device it was louder before
        play(FakeDac(), "speakers")
        volume(-4.0)
        mute()
        next = "dac"
        driver.lend(shared = true)
        unmute(-4.0)
        assertEquals(0.1, software.last(), 1e-9)
        assertEquals(0.1, followed.last(), 1e-9)
        volume(-4.0)
        // told again, as when any other device comes or goes
        driver.lend(shared = true)
        flush()
        assertEquals(10.0.pow(-4.0 / 20), software.last(), 1e-9)
        // what was heard of the preview comes back, until it goes along to another device
        repeat(2) {
            mute()
            unmute(-4.0)
            assertEquals(10.0.pow(-4.0 / 20), software.last(), 1e-9)
        }
        next = "speakers"
        driver.lend(shared = true)
        volume(-1.0)
        mute()
        next = "dac"
        driver.lend(shared = true)
        unmute(-1.0)
        assertEquals(0.1, software.last(), 1e-9)
        // turned by hand, its own level is limit enough
        dac.db -= 5.0
        for (shared in listOf(true, false)) {
            driver.lend(shared)
            mute()
            unmute(-1.0)
            assertEquals(10.0.pow(-1.0 / 20), software.last(), 1e-9)
        }
    }

    // the mute key of a keyboard belongs to the whole computer, and what it silenced comes back with it
    @Test fun aDacMutedByHandStaysMutedAndComesBackAsLoudAsItWas() {
        val dac = FakeDac(db = -10.0)
        fun silent() {
            assertTrue(dac.muted)
            assertEquals(0.0, followed.last(), 0.0)
            assertEquals(0.0, software.last(), 0.0)
        }
        fun press(muted: Boolean) {
            val moves = followed.size
            dac.muted = muted
            eventually { followed.size > moves }
            if (muted) silent() else assertEquals(10.0.pow(-20.0 / 20), followed.last(), 1e-9)
        }
        volume(-20.0)
        play(dac)
        // in a pause
        rest()
        dac.muted = true
        play(dac)
        silent()
        press(false)
        assertEquals(-20.0, dac.db, 1e-9)
        rest()
        assertEquals(-10.0, dac.db, 0.0)
        assertFalse(dac.muted)
        // while it plays, and other programs stay silent too, until it is unmuted again or aurora is
        for (again in listOf({ press(false) }, { unmute(-20.0) })) {
            play(dac)
            press(true)
            rest()
            assertEquals(-10.0, dac.db, 0.0)
            assertTrue(dac.muted)
            play(dac)
            silent()
            press(false)
            press(true)
            // the next song has another sample rate
            play(dac)
            again()
            assertEquals(-20.0, dac.db, 1e-9)
            rest()
            assertFalse(dac.muted)
        }
        // another dac isn't muted with it
        play(dac)
        press(true)
        val other = FakeDac(db = -10.0)
        play(other, "other")
        assertTrue(dac.muted)
        rest("other")
        assertFalse(other.muted)
        play(dac)
        press(false)
        // after it was pulled out
        dac.gone = true
        rest("speakers")
        dac.gone = false
        dac.muted = true
        driver.returned("dac")
        flush()
        assertEquals(-10.0, dac.db, 0.0)
        assertTrue(dac.muted)
        play(dac)
        silent()
        // heard again by aurora's own volume, which is not meant for other programs
        volume(-20.0)
        assertFalse(dac.muted)
        rest()
        assertTrue(dac.muted)
        play(dac)
        assertFalse(dac.muted)
        assertEquals(-20.0, dac.db, 1e-9)
        driver.release()
        // the same for one that was muted before aurora came, which starts with the quieter of the two
        for ((app, heard) in mapOf(-6.0 to -20.0, -40.0 to -40.0)) {
            val muted = FakeDac(db = -20.0, muted = true)
            volume(app)
            play(muted, "muted $app")
            assertTrue(muted.muted)
            val moves = followed.size
            muted.muted = false
            eventually { followed.size > moves }
            assertEquals(10.0.pow(heard / 20), followed.last(), 1e-9)
            rest("muted $app")
            assertEquals(-20.0, muted.db, 0.0)
            assertFalse(muted.muted)
        }
        // and later no louder than that, though nobody heard it yet
        val unheard = FakeDac(db = 0.0, muted = true)
        volume(-30.0)
        play(unheard, "unheard")
        play(FakeDac(), "speakers")
        volume(-4.0)
        play(unheard, "unheard")
        assertEquals(-30.0, unheard.db, 1e-9)
    }

    // a dac may stand at full level, so what unmuting it brings back has to be the volume from before, wherever that was
    @Test fun aDacTakenWhileSilentIsUnmutedByHandAtTheVolumeFromBefore() {
        // aurora was closed while it was muted, and hears about the volume from before when it starts
        volume(-42.0)
        mute()
        val first = FakeDac(db = 0.0)
        play(first, "first")
        assertEquals(-42.0, press(first, false), 1e-9)
        volume(-15.0)
        // another one is chosen, or takes over
        volume(-42.0)
        mute()
        val second = FakeDac(db = 0.0)
        play(second, "second")
        assertEquals(-42.0, press(second, false), 1e-9)
        // somebody turned it up in the pause
        mute()
        rest("second")
        second.db = -5.0
        play(second, "second")
        assertEquals(-42.0, press(second, false), 1e-9)
        // one that was louder when it was heard last
        volume(-15.0)
        play(first, "first")
        volume(-42.0)
        mute()
        play(second, "second")
        assertEquals(-42.0, press(second, false), 1e-9)
        // it was heard with software volume in between
        mute()
        driver.release()
        volume(-30.0)
        mute()
        play(second, "second")
        assertEquals(-30.0, press(second, false), 1e-9)
        // the slider's first percent is no volume to come back to
        volume(-140.0)
        val third = FakeDac(db = 0.0)
        play(third, "third")
        mute()
        assertEquals(-30.0, press(third, false), 1e-9)
        // a quieter one still is not turned up
        mute()
        val quiet = FakeDac(db = -50.0)
        play(quiet, "quiet")
        assertEquals(-50.0, press(quiet, false), 1e-9)
    }

    // the silence came from the key, so it ends with it, also while aurora does not have the dac
    @Test fun aDacUnmutedByHandInAPauseIsHeardAgain() {
        val dac = FakeDac(db = -10.0)
        fun heard() {
            play(dac)
            assertFalse(dac.muted)
            assertEquals(-20.0, dac.db, 1e-9)
            assertEquals(0.1, followed.last(), 1e-9)
            assertEquals(1.0, software.last(), 0.0)
        }
        volume(-20.0)
        play(dac)
        press(dac, true)
        rest()
        dac.muted = false
        heard()
        // muted in the pause as well, which one song kept
        rest()
        dac.muted = true
        play(dac)
        assertEquals(0.0, followed.last(), 0.0)
        rest()
        dac.muted = false
        heard()
        // unmuted by the key that also turns it up
        press(dac, true)
        rest()
        dac.muted = false
        dac.db = -9.0
        heard()
        // turned while it was muted
        press(dac, true)
        turn(dac, -30.0)
        rest()
        dac.muted = false
        play(dac)
        assertFalse(dac.muted)
        assertEquals(-30.0, dac.db, 1e-9)
        volume(-20.0)
        // the listener muted aurora itself since then
        for (again in listOf({ unmute(-20.0); mute() }, { mute() })) {
            press(dac, true)
            rest()
            again()
            dac.muted = false
            play(dac)
            assertTrue(dac.muted)
            assertEquals(0.0, software.last(), 0.0)
            // which is nothing to other programs
            rest()
            assertFalse(dac.muted)
            play(dac)
            unmute(-20.0)
        }
        // also when it was turned since then, on one that was muted before aurora came
        val found = FakeDac(db = -10.0, muted = true)
        play(found, "found")
        unmute(-20.0)
        mute()
        turn(found, -30.0)
        rest("found")
        found.muted = false
        play(found, "found")
        assertTrue(found.muted)
    }

    // by a song after a pause, and by software volume on top of the dac's own level
    @Test fun aMuteByHandIsOverForEveryProgramOnceAuroraIsHeard() {
        val dac = FakeDac(db = -10.0)
        fun shared() {
            next = null
            driver.elsewhere("dac")
            flush()
        }
        val heard = listOf(
            { play(dac); unmute(-20.0) },
            { volume(-25.0); play(dac) },
            { shared(); assertTrue(dac.muted); unmute(-20.0) },
            { volume(-25.0); assertTrue(dac.muted); shared() },
            { driver.lend(shared = true); flush(); assertTrue(dac.muted); volume(-25.0) },
            { volume(-25.0); driver.lend(shared = true); flush() },
            // exclusive mode is switched off during a preview
            { driver.lend(shared = true); driver.release(); shared(); assertTrue(dac.muted); unmute(-20.0) },
            // it does not answer when it is wanted
            { play(null); assertTrue(dac.muted); unmute(-20.0) },
            { volume(-25.0); play(null) },
            // an output without a name may be on it
            { next = null; driver.elsewhere(null); flush(); assertTrue(dac.muted); unmute(-20.0) },
            { volume(-25.0); next = null; driver.elsewhere(null); flush() },
        )
        for ((index, again) in heard.withIndex()) {
            volume(-20.0)
            play(dac)
            press(dac, true)
            rest()
            assertTrue(dac.muted)
            again()
            assertFalse("$index", dac.muted)
            if (index > 1) {
                assertEquals("$index", -10.0, dac.db, 0.0)
                // the key works as for any other program from here on, and aurora is silent with it
                dac.muted = true
                volume(-26.0)
                assertTrue("$index", dac.muted)
                rest()
                play(dac)
                assertTrue("$index", dac.muted)
                assertEquals("$index", 0.0, software.last(), 0.0)
                assertEquals("$index", -26.0, press(dac, false), 1e-9)
            }
            repeat(2) {
                rest()
                assertFalse("$index", dac.muted)
                assertEquals(-10.0, dac.db, 0.0)
                play(dac)
            }
            // and the next time it is muted counts again
            rest()
            dac.muted = true
            play(dac)
            assertTrue("$index", dac.muted)
            assertEquals("$index", 0.0, software.last(), 0.0)
            press(dac, false)
        }
        // one that stopped answering still stands at the level of the music
        volume(-20.0)
        play(dac)
        press(dac, true)
        dac.gone = true
        eventually { !driver.active }
        dac.gone = false
        volume(-25.0)
        assertFalse(dac.muted)
        assertEquals(-20.0, dac.db, 1e-9)
        dac.muted = true
        rest()
        assertTrue(dac.muted)
        assertEquals(-10.0, dac.db, 0.0)
        dac.muted = false
        // one that was muted before aurora came stays it, and so does another one
        val before = FakeDac(db = -10.0, muted = true)
        play(before, "before")
        unmute(-20.0)
        press(before, true)
        rest("before")
        driver.lend(shared = true)
        volume(-25.0)
        assertTrue(before.muted)
        rest("before")
        play(dac)
        press(dac, true)
        next = null
        driver.elsewhere("speakers")
        volume(-20.0)
        assertTrue(dac.muted)
        // the output is closed, so nothing is heard on it yet
        play(dac)
        press(dac, true)
        next = null
        driver.elsewhere("dac")
        flush()
        next = "dac"
        volume(-20.0)
        assertTrue(dac.muted)
        rest()
        next = null
        volume(-25.0)
        assertTrue(dac.muted)
        driver.lend()
        volume(-20.0)
        assertTrue(dac.muted)
    }

    // aurora looks once a second, and the dac may be handed back in between
    @Test fun whatAHandDidRightBeforeTheHandBackCounts() {
        val dac = FakeDac(db = -8.0)
        var others = 0
        val ways = listOf({ next = "dac"; driver.lend() }, { next = "dac"; driver.lend(shared = true) }, { driver.release() },
            { driver.elsewhere("dac") }, { driver.elsewhere(null) }, { driver.attach("${others++}") { FakeDac() } }, { driver.attach("${others++}") { null } })
        for ((index, way) in ways.withIndex()) {
            fun handedBack(hand: () -> Unit) {
                worker.submit {
                    hand()
                    way()
                }.get()
                flush()
                assertEquals("$index", -8.0, dac.db, 0.0)
            }
            volume(-20.0)
            play(dac)
            handedBack { dac.muted = true }
            assertTrue("$index", dac.muted)
            assertEquals("$index", 0.0, followed.last(), 0.0)
            assertEquals("$index", 0.0, software.last(), 0.0)
            // pressed again
            play(dac)
            assertTrue("$index", dac.muted)
            handedBack { dac.muted = false }
            assertFalse("$index", dac.muted)
            play(dac)
            assertEquals("$index", -20.0, dac.db, 1e-9)
            assertFalse("$index", dac.muted)
            handedBack { dac.db = -40.0 }
            assertEquals("$index", 0.01, followed.last(), 1e-9)
            play(dac)
            assertEquals("$index", -40.0, dac.db, 1e-9)
            // once its stream is closed a dac may go back to a level of its own, which nobody asked for
            val moves = followed.size
            handedBack { dac.db = 0.0 }
            play(dac)
            assertEquals("$index", -40.0, dac.db, 1e-9)
            assertEquals("$index", moves, followed.size)
            mute()
            handedBack { dac.write(-8.0, false) }
            assertFalse("$index", dac.muted)
            assertEquals("$index", 0.0, software.last(), 0.0)
            play(dac)
            assertTrue("$index", dac.muted)
            // but the mute key only changes the mute
            handedBack { dac.muted = false }
            assertEquals("$index", moves + 1, followed.size)
            assertEquals("$index", 0.01, followed.last(), 1e-9)
            // muted by hand before, and turned up again for every program
            driver.release()
            flush()
            dac.muted = true
            volume(-20.0)
            play(dac)
            assertEquals("$index", 0.0, followed.last(), 0.0)
            handedBack { dac.write(-3.0, false) }
            assertFalse("$index", dac.muted)
        }
        dac.muted = true
        play(dac)
        driver.close()
        assertTrue(dac.muted)
        assertEquals(-8.0, dac.db, 0.0)
    }

    // aurora looks once a second, and its own mute button may be faster than that
    @Test fun whatAHandDidToTheDacCountsBeforeTheNextLookToo() {
        val dac = FakeDac(db = 0.0)
        fun quickly(hand: () -> Unit, volume: Double, unmute: Boolean = false) {
            worker.submit {
                hand()
                driver.setGain(volume, unmute)
            }.get()
            flush()
        }
        volume(-10.0)
        play(dac)
        quickly({ dac.db = -40.0 }, 0.0)
        unmute(-10.0)
        assertEquals(-40.0, dac.db, 1e-9)
        // the knob and the key at once
        volume(-10.0)
        val moves = followed.size
        worker.submit {
            dac.db = -40.0
            dac.muted = true
        }.get()
        eventually { followed.size > moves }
        unmute(-10.0)
        assertEquals(-40.0, dac.db, 1e-9)
        mute()
        quickly({ dac.db = -50.0 }, 10.0.pow(-40.0 / 20), unmute = true)
        assertEquals(-50.0, dac.db, 1e-9)
        // the slider moved right after the knob
        quickly({ dac.db = -40.0 }, 10.0.pow(-10.0 / 20))
        assertEquals(-10.0, dac.db, 1e-9)
        press(dac, true)
        play(dac)
        assertEquals(-10.0, press(dac, false), 1e-9)
        // the key and aurora's button, which makes it audible again
        volume(-20.0)
        quickly({ dac.muted = true }, 0.0)
        assertTrue(dac.muted)
        unmute(-20.0)
        assertFalse(dac.muted)
        assertEquals(-20.0, dac.db, 1e-9)
        // other programs get what the key did
        quickly({ dac.muted = true }, 0.0)
        rest()
        assertTrue(dac.muted)
        assertEquals(0.0, dac.db, 0.0)
        driver.release()
        volume(-20.0)
        val muted = FakeDac(db = -10.0, muted = true)
        play(muted, "muted")
        quickly({ muted.muted = false }, 0.1, unmute = true)
        rest("muted")
        assertFalse(muted.muted)
    }

    @Test fun aDacTurnedWhileItIsMutedComesBackLikeThat() {
        val dac = FakeDac(db = 0.0)
        for ((from, to) in listOf(-10.0 to -30.0, -40.0 to -20.0)) for (between in listOf({}, { rest(); play(dac) }, { play(dac) })) {
            volume(from)
            play(dac)
            press(dac, true)
            turn(dac, to)
            between()
            assertEquals("$from $to", to, press(dac, false), 1e-9)
        }
        volume(-10.0)
        mute()
        turn(dac, -30.0)
        unmute(-10.0)
        assertEquals(-30.0, dac.db, 1e-9)
        // another level that comes with the mute may be the dac's way to report it, so it gets no louder
        volume(-20.0)
        val moves = followed.size
        worker.submit {
            dac.muted = true
            dac.db = -15.0
        }.get()
        eventually { followed.size > moves }
        play(FakeDac(), "speakers")
        volume(-4.0)
        mute()
        play(dac)
        assertEquals(-20.0, press(dac, false), 1e-9)
    }

    @Test fun aDacThatDoesNotAnswerYetIsNoLouderThanItWas() {
        val headphones = FakeDac(db = 0.0)
        val speakers = FakeDac(db = 0.0)
        // or exclusive mode is refused
        for (plays in listOf({ play(null, "headphones") }, { next = null; driver.elsewhere("headphones"); flush() })) {
            fun turnedUpOnTheSpeakers() {
                play(headphones, "headphones")
                volume(-30.0)
                play(speakers, "speakers")
                volume(-4.0)
            }
            for (silent in listOf(true, false)) {
                turnedUpOnTheSpeakers()
                headphones.gone = silent
                plays()
                headphones.gone = false
                assertFalse(driver.active)
                assertEquals("$silent", 10.0.pow(-30.0 / 20), software.last(), 1e-9)
                assertEquals("$silent", 10.0.pow(-30.0 / 20), followed.last(), 1e-9)
            }
            // turned up with software volume since then, on top of its own level
            volume(-10.0)
            assertEquals(10.0.pow(-10.0 / 20), software.last(), 1e-9)
            // silent when it came, so unmuting is the first that is heard of it
            turnedUpOnTheSpeakers()
            mute()
            plays()
            assertEquals(0.0, software.last(), 0.0)
            unmute(-4.0)
            assertEquals(10.0.pow(-30.0 / 20), software.last(), 1e-9)
            assertEquals(10.0.pow(-30.0 / 20), followed.last(), 1e-9)
            volume(-10.0)
            mute()
            unmute(-10.0)
            assertEquals(10.0.pow(-10.0 / 20), software.last(), 1e-9)
            turnedUpOnTheSpeakers()
            mute()
            plays()
            volume(-10.0)
            assertEquals(10.0.pow(-10.0 / 20), software.last(), 1e-9)
            // pulled out while it played it still stands at the level of the music, and both volumes apply
            play(headphones, "headphones")
            volume(-30.0)
            headphones.gone = true
            eventually { !driver.active }
            play(speakers, "speakers")
            volume(-4.0)
            var moves = followed.size
            plays()
            assertEquals(moves, followed.size)
            headphones.gone = false
            // neither when it was turned down by hand since then
            turnedUpOnTheSpeakers()
            headphones.db -= 20.0
            moves = followed.size
            plays()
            assertEquals(moves, followed.size)
            assertEquals(10.0.pow(-4.0 / 20), software.last(), 1e-9)
        }
    }

    // the music waits a second for it, and starts with software volume then
    @Test fun aDacThatTakesLongToAnswerIsNoLouderThanItWas() {
        val headphones = FakeDac(db = 0.0)
        for ((before, now) in listOf(-30.0 to -4.0, -4.0 to -30.0)) {
            play(headphones, "headphones")
            volume(before)
            play(FakeDac(db = 0.0), "speakers")
            volume(now)
            // the one before keeps its thread busy, and that one's level is not that of the headphones
            val gate = CountDownLatch(1)
            worker.submit { gate.await() }
            var asked = 1.0
            driver.attach("headphones") {
                asked = software.last()
                headphones
            }
            assertEquals(10.0.pow(now / 20), software.last(), 1e-9)
            gate.countDown()
            flush()
            assertEquals(10.0.pow(-30.0 / 20), asked, 1e-9)
            assertEquals(-30.0, headphones.db, 1e-9)
            assertEquals(1.0, software.last(), 0.0)
        }
    }

    // everything that can happen in the middle of a call to the dac
    @Test fun nothingIsLostWhileTheDacIsBusy() {
        val dac = FakeDac(db = 0.0)
        var reading: (() -> Unit)? = null
        var written: (() -> Unit)? = null
        val busy = object : HardwareVolume {
            override fun read(): HardwareLevel? {
                val now = reading
                reading = null
                now?.invoke()
                return dac.read()
            }

            override fun write(db: Double, mute: Boolean) = dac.write(db, mute).also {
                val now = written
                written = null
                now?.invoke()
            }
        }
        // unmuted while it is taken
        volume(-30.0)
        play(busy)
        play(FakeDac(db = 0.0), "speakers")
        volume(-4.0)
        mute()
        written = { driver.setGain(10.0.pow(-4.0 / 20), unmute = true) }
        play(busy)
        flush()
        assertEquals(-30.0, dac.db, 1e-9)
        assertEquals(10.0.pow(-30.0 / 20), followed.last(), 1e-9)
        assertFalse(dac.muted)
        // muted by hand while the volume moves
        written = { dac.muted = true }
        volume(-15.0)
        eventually { followed.last() == 0.0 }
        rest()
        assertTrue(dac.muted)
        dac.muted = false
        play(busy)
        // turned while exclusive mode is switched off
        worker.submit {
            dac.db = -40.0
            reading = { driver.release() }
        }.get()
        eventually { !driver.active }
        flush()
        assertEquals(0.01, followed.last(), 1e-9)
        assertEquals(0.01, software.last(), 1e-9)
        assertEquals(0.0, dac.db, 0.0)
        // it takes the new level, but doesn't answer any more
        for ((level, mute) in listOf(-4.0 to false, -140.0 to true)) {
            dac.db = -10.0
            volume(-20.0)
            play(busy)
            written = { dac.silences.set(2) }
            if (mute) mute() else volume(level)
            eventually { !driver.active }
            rest()
            assertEquals(-10.0, dac.db, 0.0)
            assertFalse(dac.muted)
        }
        // something else is wanted while it is still being taken, and that needs the software volume
        val ways = listOf({ driver.attach("speakers") { null } }, { driver.elsewhere("speakers") }, { driver.release() }, { driver.lend() },
            { driver.lend(shared = true) })
        for ((index, way) in ways.withIndex()) for (turned in listOf(false, true)) {
            dac.db = -10.0
            volume(-20.0)
            play(busy)
            rest()
            next = null
            // turned by hand in between, its own level is limit enough
            if (turned) dac.db = -2.0
            volume(if (turned) -8.0 else -20.0)
            val asked = software.last()
            var from = 0
            written = {
                way()
                from = software.size
            }
            play(busy)
            flush()
            assertFalse("$index", driver.active)
            assertTrue("$index ${software.drop(from)}", software.drop(from).all { it <= asked })
            assertEquals("$index", asked, software.last(), 0.0)
            assertEquals("$index", if (turned) -2.0 else -10.0, dac.db, 0.0)
        }
        // unless it is wanted again
        volume(-20.0)
        written = {
            driver.lend()
            driver.attach("dac") { busy }
        }
        play(busy)
        flush()
        assertTrue(driver.active)
        assertEquals(-20.0, dac.db, 1e-9)
        assertEquals(1.0, software.last(), 0.0)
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

    // the mute key of the keyboard; the volume the app shows afterwards in db
    private fun press(dac: FakeDac, muted: Boolean): Double {
        val moves = followed.size
        assertEquals(!muted, dac.muted)
        dac.muted = muted
        eventually { followed.size > moves }
        return 20 * log10(followed.last())
    }

    // somebody turns it while it is muted
    private fun turn(dac: FakeDac, db: Double) {
        val moves = followed.size
        assertTrue(dac.muted)
        dac.db = db
        eventually { followed.size > moves }
        assertEquals(0.0, followed.last(), 0.0)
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
