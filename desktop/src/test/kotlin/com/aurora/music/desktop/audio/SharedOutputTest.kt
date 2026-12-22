package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.OutputEncoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class SharedOutputTest {
    @Test fun theComputerStaysAwakeUntilTheLastOneLetsGo() {
        val asked = mutableListOf<Boolean>()
        val awake = AwakeHolds { asked += it }
        awake.hold("player", true)
        // a mix starts, and the player it paused lets go a moment later
        awake.hold("mix", true)
        awake.hold("player", false)
        assertEquals(listOf(true), asked)
        awake.hold("mix", false)
        awake.hold("mix", false)
        assertEquals(listOf(true, false), asked)
    }

    @Test fun aChosenDeviceThatWasUnpluggedLeavesTheChoiceToTheSystem() {
        val fake = FakeBackend()
        assertEquals("speakers", fake.availableDevice("speakers"))
        assertNull(fake.availableDevice("dac"))
        assertNull(fake.availableDevice(null))
        // one that can't be looked up may still be there
        val silent = object : OutputBackend by fake { override fun devices(): List<AudioDevice> = throw IOException("no answer") }
        assertEquals("dac", silent.availableDevice("dac"))
    }

    @Test fun aDeviceStillInUseIsWaitedForWhileItIsWanted() {
        val fake = FakeBackend()
        var refusals = 2
        var tries = 0
        val backend = object : OutputBackend by fake {
            override fun open(deviceId: String?, exclusive: Boolean, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int): AudioOutput {
                tries++
                if (refusals-- > 0) throw IOException("in use")
                return fake.open(deviceId, exclusive, sampleRate, encoding, bufferMs)
            }
        }
        backend.openShared(null, 48_000, 150)
        assertEquals(3, tries)
        refusals = Int.MAX_VALUE
        tries = 0
        assertThrows(IOException::class.java) { backend.openShared(null, 48_000, 150) { tries == 2 } }
        assertEquals(2, tries)
    }
}
