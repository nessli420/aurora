package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.AlsaErrors
import com.aurora.music.desktop.natives.AlsaException
import com.aurora.music.desktop.natives.AudioDevice
import com.aurora.music.desktop.natives.DeviceEvent
import com.aurora.music.desktop.natives.DeviceKind
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.natives.OutputStatus
import com.aurora.music.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class LinuxOutputBackendTest {
    private val usb = HardwareDevice("hw:CARD=DAC,DEV=0", "FiiO K5 Pro", "USB Audio", "USB-Audio", "plughw:1,0")
    private val hdmi = HardwareDevice("hw:CARD=PCH,DEV=3", "HDA Intel PCH", "HDMI 0", "HDA-Intel", "plughw:0,3")
    private val analog = HardwareDevice("hw:CARD=PCH,DEV=0", "HDA Intel PCH", "ALC1220 Analog", "HDA-Intel", "plughw:0,0")
    private val s16And24At4448 = (1 shl OutputEncoding.S16.ordinal) or (1 shl OutputEncoding.S24_IN_32.ordinal) or (1 shl OutputEncoding.S32.ordinal)

    private class Output(override val deviceId: String, override val sampleRate: Int, override val encoding: OutputEncoding) : HardwareOutput {
        override val id = 1L
        override val exclusive = true
        override fun capabilities(): IntArray? = null
        override fun write(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int) = length
        override fun resume() {}
        override fun pause() {}
        override fun flush() {}
        override fun status() = OutputStatus(0, 0, 0, false, false, true, 0, 0, 0, 0, 0)
        override fun close() {}
    }

    private inner class Hardware(
        var probe: (String) -> HardwareProbe = { HardwareProbe(0, LinuxOutputBackend.RATES.map { rate -> if (rate <= 48_000) s16And24At4448 else 0 }.toIntArray()) },
        val failures: MutableList<Int> = mutableListOf(),
    ) : ExclusiveHardware {
        val probes = CopyOnWriteArrayList<String>()
        val opens = CopyOnWriteArrayList<OutputEncoding>()
        @Volatile var plugged = listOf(analog, hdmi, usb)
        override fun devices() = plugged
        override fun capabilities(deviceId: String, rates: IntArray): HardwareProbe {
            probes += deviceId
            val found = probe(deviceId)
            if (found.error < 0) return found
            return HardwareProbe(0, rates.map { rate -> found.masks.getOrElse(LinuxOutputBackend.RATES.indexOf(rate)) { 0 } }.toIntArray())
        }
        override fun open(deviceId: String, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int, rates: IntArray): HardwareOutput {
            opens += encoding
            failures.removeFirstOrNull()?.let { throw AlsaException(it) }
            return Output(deviceId, sampleRate, encoding)
        }
    }

    private val shared = FakeBackend(devices = listOf(
        AudioDevice("default [default]", "Direct Audio Device: default", DeviceKind.UNKNOWN, true),
        AudioDevice("HDA Intel PCH [plughw:0,0]", "ALC1220 Analog", DeviceKind.UNKNOWN, false),
    ))

    @Test fun hardwareDevicesReplaceTheSharedListBehindTheSoundServer() {
        val backend = LinuxOutputBackend(shared, Hardware(), "PipeWire")
        val devices = backend.devices()
        assertEquals(listOf("default [default]", analog.id, hdmi.id, usb.id), devices.map { it.id })
        assertEquals(listOf("PipeWire", "HDA Intel PCH · ALC1220 Analog", "HDA Intel PCH · HDMI 0", "FiiO K5 Pro"), devices.map { it.name })
        assertEquals(listOf(true, false, false, false), devices.map { it.isDefault })
        assertEquals(listOf(DeviceKind.SPEAKERS, DeviceKind.DIGITAL_DISPLAY, DeviceKind.UNKNOWN), devices.drop(1).map { it.kind })
        assertTrue(backend.exclusiveAvailable)
        val plain = LinuxOutputBackend(shared, null, "PipeWire")
        assertEquals(shared.devices, plain.devices())
        assertFalse(plain.exclusiveAvailable)
    }

    @Test fun aDeviceMissedByItsStreamIsReportedGoneAndBack() {
        val hardware = Hardware()
        val backend = LinuxOutputBackend(shared, hardware, "PipeWire")
        val events = CopyOnWriteArrayList<DeviceEvent>()
        backend.listen { events += it }.use {
            assertFalse(backend.isGone(usb.id))
            hardware.plugged = listOf(analog, hdmi)
            assertTrue(backend.isGone(usb.id))
            hardware.plugged = listOf(analog, hdmi, usb)
            assertFalse(backend.isGone(usb.id))
            eventually { events.toList() == listOf(DeviceEvent.Removed(usb.id), DeviceEvent.Added(usb.id)) }
        }
    }

    @Test fun capabilitiesAreProbedOnceAndDriveNegotiation() {
        val hardware = Hardware()
        val backend = LinuxOutputBackend(shared, hardware, "PipeWire")
        backend.devices()
        assertTrue(backend.supportsExclusive(usb.id, 44_100, OutputEncoding.S24_IN_32))
        assertTrue(backend.supportsExclusive(usb.id, 48_000, OutputEncoding.S16))
        assertFalse(backend.supportsExclusive(usb.id, 96_000, OutputEncoding.S16))
        assertFalse(backend.supportsExclusive(usb.id, 44_100, OutputEncoding.S24))
        assertFalse(backend.supportsExclusive(usb.id, 44_100, OutputEncoding.F32))
        assertEquals(listOf(usb.id), hardware.probes.toList())
        val negotiated = OutputNegotiator(backend).negotiate(usb.id, true, 96_000, com.aurora.music.playback.engine.OutputRatePolicy())
        assertTrue(negotiated.exclusive)
        assertEquals(48_000, negotiated.sampleRate)
        assertEquals(OutputEncoding.S24_IN_32, negotiated.encoding)
        assertEquals(ExclusiveFormats.Supported(listOf(44_100, 48_000), setOf(OutputEncoding.S16, OutputEncoding.S24_IN_32, OutputEncoding.S32)),
            backend.formats(usb.id))
    }

    @Test fun dopIsOnlyOfferedWhereTheDeviceSaysSo() {
        val asked = CopyOnWriteArrayList<Int>()
        val opened = CopyOnWriteArrayList<Pair<Int, OutputEncoding>>()
        val s24 = 1 shl OutputEncoding.S24_IN_32.ordinal
        val s32 = 1 shl OutputEncoding.S32.ordinal
        var error = 0
        val hardware = object : ExclusiveHardware {
            override fun devices() = listOf(analog, usb)
            override fun capabilities(deviceId: String, rates: IntArray): HardwareProbe {
                asked += rates.toList()
                return HardwareProbe(error, rates.map { mapOf(176_400 to (s24 or s32), 352_800 to (1 shl OutputEncoding.S16.ordinal), 705_600 to s32)[it] ?: 0 }.toIntArray())
            }
            override fun open(deviceId: String, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int, rates: IntArray) = throw AlsaException(AlsaErrors.EBUSY)
            override fun openDop(deviceId: String, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int, rates: IntArray): HardwareOutput {
                if (error < 0) throw AlsaException(error)
                opened += sampleRate to encoding
                return Output(deviceId, sampleRate, encoding)
            }
        }
        val backend = LinuxOutputBackend(shared, hardware, "PipeWire")
        assertEquals(OutputEncoding.S24_IN_32, backend.dopEncoding(usb.id, 176_400))
        assertNull("16 bits are not enough", backend.dopEncoding(usb.id, 352_800))
        assertEquals(OutputEncoding.S32, backend.dopEncoding(usb.id, 705_600))
        assertNull(backend.dopEncoding(null, 176_400))
        assertNull(backend.dopEncoding("default [default]", 176_400))
        backend.openDop(usb.id, 176_400, OutputEncoding.S24_IN_32, 100)
        assertEquals(listOf(176_400 to OutputEncoding.S24_IN_32), opened.toList())
        error = AlsaErrors.EBUSY
        assertNull("nobody knows what a busy device takes", backend.dopEncoding(analog.id, 176_400))
        val pcm = assertThrows(AlsaException::class.java) { backend.open(usb.id, true, 176_400, OutputEncoding.S24_IN_32, 100) }
        val dop = assertThrows(AlsaException::class.java) { backend.openDop(usb.id, 176_400, OutputEncoding.S24_IN_32, 100) }
        assertEquals(pcm.message, dop.message)
        assertTrue(backend.busyMs(dop) > 0)
        assertNull(LinuxOutputBackend(shared, null, "PipeWire").dopEncoding(usb.id, 176_400))
    }

    @Test fun theSoundServerDeviceExplainsHowToGetExclusiveMode() {
        val backend = LinuxOutputBackend(shared, Hardware(), "PipeWire")
        assertFalse(backend.supportsExclusive(null, 48_000, OutputEncoding.S16))
        assertFalse(backend.supportsExclusive("default [default]", 48_000, OutputEncoding.S16))
        val reason = backend.exclusiveUnavailableReason("default [default]")!!
        val negotiated = OutputNegotiator(backend).negotiate("default [default]", true, 44_100, com.aurora.music.playback.engine.OutputRatePolicy())
        assertFalse(negotiated.exclusive)
        assertEquals(reason, negotiated.fallbackReason)
        assertEquals(ExclusiveFormats.NoDevice, backend.formats(null))
        assertNull(backend.exclusiveUnavailableReason(usb.id))
        assertNull(LinuxOutputBackend(shared, null, "PipeWire").exclusiveUnavailableReason(null))
    }

    @Test fun aDeviceOnlySeenBusyIsTriedAndARefusedFormatFallsBackToOneItAccepts() {
        var busy = true
        val hardware = Hardware(probe = { if (busy) HardwareProbe(AlsaErrors.EBUSY, IntArray(0)) else HardwareProbe(0, LinuxOutputBackend.RATES.map { (1 shl OutputEncoding.S16.ordinal) }.toIntArray()) },
            failures = mutableListOf(AlsaErrors.EINVAL))
        val backend = LinuxOutputBackend(shared, hardware, "PipeWire")
        backend.devices()
        assertTrue(backend.supportsExclusive(usb.id, 44_100, OutputEncoding.S24_IN_32))
        assertEquals(ExclusiveFormats.Busy, backend.formats(usb.id))
        busy = false
        val output = backend.open(usb.id, true, 44_100, OutputEncoding.S24_IN_32, 200)
        assertEquals(OutputEncoding.S16, output.encoding)
        assertEquals(listOf(OutputEncoding.S24_IN_32, OutputEncoding.S16), hardware.opens.toList())
        assertFalse(backend.supportsExclusive(usb.id, 44_100, OutputEncoding.S24_IN_32))
    }

    @Test fun busyDevicesAreExplainedAndWorthWaitingFor() {
        val stuck = LinuxOutputBackend(shared, Hardware(failures = mutableListOf(AlsaErrors.EBUSY)), "PipeWire", busyWaitMs = 500)
        stuck.devices()
        val error = assertThrows(AlsaException::class.java) { stuck.open(usb.id, true, 48_000, OutputEncoding.S16, 200) }
        assertTrue(error.message!!, "PulseAudio" in error.message!!)
        assertFalse(error.deviceInvalidated)
        assertEquals(500, stuck.busyMs(error))
        val gone = LinuxOutputBackend(shared, Hardware(failures = mutableListOf(AlsaErrors.ENODEV)), "PipeWire")
        gone.devices()
        val missing = assertThrows(AlsaException::class.java) { gone.open(usb.id, true, 48_000, OutputEncoding.S16, 200) }
        assertTrue(missing.deviceInvalidated)
        assertEquals(0, gone.busyMs(missing))
    }

    private fun playing(backend: LinuxOutputBackend, song: Song, test: (PlaybackEngine, EventLog) -> Unit) {
        backend.devices()
        val engine = DesktopPlaybackEngine(backend, StreamResolver.Default)
        try {
            engine.setOutput(usb.id, exclusive = true)
            EventLog(engine).use { log ->
                engine.setQueue(listOf(song))
                test(engine, log)
            }
        } finally { engine.close() }
    }

    @Test fun theEngineWaitsForABusyDeviceAndListensMeanwhile() = Tracks().use { tracks ->
        val song = tracks.song(tracks.wav("song", 48_000, 16, 480_000) { frame, _ -> frame % 100 })
        val freed = Hardware(failures = MutableList(3) { AlsaErrors.EBUSY })
        playing(LinuxOutputBackend(shared, freed, "PipeWire"), song) { engine, log ->
            assertTrue(engine.await { it.phase == EnginePhase.READY }.output!!.exclusive)
            assertEquals(4, freed.opens.size)
            assertTrue(log.all<EngineEvent.OutputFallback>().isEmpty())
        }
        val stuck = Hardware(failures = MutableList(1_000) { AlsaErrors.EBUSY })
        playing(LinuxOutputBackend(shared, stuck, "PipeWire", busyWaitMs = 1_500), song) { engine, log ->
            eventually { stuck.opens.size > 1 }
            engine.pause()
            engine.await(500) { !it.playWhenReady && it.phase == EnginePhase.READY }
            assertTrue(shared.opened.isEmpty())
            engine.play()
            log.await { events -> events.any { it is EngineEvent.OutputFallback } }
            assertTrue(log.all<EngineEvent.OutputFallback>().single().reason, "PulseAudio" in log.all<EngineEvent.OutputFallback>().single().reason)
            engine.await { it.isPlaying && it.output?.exclusive == false }
            assertTrue(log.all<EngineEvent.Failed>().isEmpty())
        }
    }

    // while another program has the device nobody can say what it takes
    @Test fun aRateTheFreedDeviceLacksIsNotTheEndOfExclusiveMode() = Tracks().use { tracks ->
        val song = tracks.song(tracks.wav("song", 44_100, 16, 441_000) { frame, _ -> frame % 100 })
        for (busyOpens in listOf(0, 2)) {
            val asked = CopyOnWriteArrayList<Int>()
            val probed = AtomicInteger()
            val hardware = object : ExclusiveHardware {
                override fun devices() = listOf(usb)
                override fun capabilities(deviceId: String, rates: IntArray): HardwareProbe =
                    if (probed.incrementAndGet() == 1 || asked.size < busyOpens) HardwareProbe(AlsaErrors.EBUSY, IntArray(0))
                    else HardwareProbe(0, rates.map { if (it == 48_000) s16And24At4448 else 0 }.toIntArray())
                override fun open(deviceId: String, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int, rates: IntArray): HardwareOutput {
                    asked += sampleRate
                    if (asked.size <= busyOpens) throw AlsaException(AlsaErrors.EBUSY)
                    if (sampleRate != 48_000) throw AlsaException(AlsaErrors.EINVAL)
                    return Output(deviceId, sampleRate, encoding)
                }
            }
            playing(LinuxOutputBackend(shared, hardware, "PipeWire"), song) { engine, log ->
                val state = engine.await { it.phase == EnginePhase.READY }
                assertEquals(true to 48_000, state.output!!.exclusive to state.output!!.sampleRate)
                assertEquals(44_100, asked.first())
                assertTrue(log.all<EngineEvent.OutputFallback>().isEmpty())
            }
        }
    }

    @Test fun aBusyDeviceIsAlsoTriedAtTheHighestRates() = Tracks().use { tracks ->
        for (rate in listOf(705_600, 768_000)) for (takes in listOf(true, false)) {
            val song = tracks.song(tracks.wav("song$rate$takes", rate, 16, rate) { frame, _ -> frame % 100 })
            val asked = CopyOnWriteArrayList<Int>()
            val hardware = object : ExclusiveHardware {
                override fun devices() = listOf(usb)
                override fun capabilities(deviceId: String, rates: IntArray) =
                    if (asked.size < 2) HardwareProbe(AlsaErrors.EBUSY, IntArray(0))
                    else HardwareProbe(0, rates.map { if (it == 48_000 || takes && it == rate) s16And24At4448 else 0 }.toIntArray())
                override fun open(deviceId: String, sampleRate: Int, encoding: OutputEncoding, bufferMs: Int, rates: IntArray): HardwareOutput {
                    asked += sampleRate
                    if (asked.size < 3) throw AlsaException(AlsaErrors.EBUSY)
                    if (sampleRate != 48_000 && !(takes && sampleRate == rate)) throw AlsaException(AlsaErrors.EINVAL)
                    return Output(deviceId, sampleRate, encoding)
                }
            }
            playing(LinuxOutputBackend(shared, hardware, "PipeWire"), song) { engine, _ ->
                val output = engine.await { it.phase == EnginePhase.READY }.output!!
                assertEquals(rate, asked.first())
                assertEquals(true to (if (takes) rate else 48_000), output.exclusive to output.sampleRate)
            }
        }
    }

    @Test fun sharedPlaybackGoesThroughTheSoundServerUnlessThereIsNone() {
        val routed = LinuxOutputBackend(shared, Hardware(), "PipeWire")
        routed.devices()
        routed.open(analog.id, false, 48_000, OutputEncoding.F32, 200)
        assertEquals("default [default]", shared.last.deviceId)
        val direct = LinuxOutputBackend(shared, Hardware(), LinuxOutputBackend.DIRECT)
        direct.devices()
        direct.open(analog.id, false, 48_000, OutputEncoding.F32, 200)
        assertEquals("HDA Intel PCH [plughw:0,0]", shared.last.deviceId)
        direct.open(usb.id, false, 48_000, OutputEncoding.F32, 200)
        assertEquals("default [default]", shared.last.deviceId)
    }

    @Test fun theIdAnOutputWillReportIsTheOneItIsOpenedWith() {
        val nameless = object : OutputBackend by shared {
            override fun reportedId(deviceId: String?, exclusive: Boolean, devices: List<AudioDevice>): String? = JavaSoundBackend.reportedId(deviceId, exclusive, devices)
        }
        val routed = LinuxOutputBackend(nameless, Hardware(), "PipeWire")
        val direct = LinuxOutputBackend(nameless, Hardware(), LinuxOutputBackend.DIRECT)
        for (backend in listOf(routed, direct)) {
            val devices = backend.devices()
            assertNull(backend.reportedId(null, false, devices))
            assertNull(backend.reportedId(null, true, devices))
            assertNull(backend.reportedId(usb.id, false, devices))
            assertEquals(usb.id, backend.reportedId(usb.id, true, devices))
            assertEquals("default [default]", backend.reportedId("default [default]", false, devices))
        }
        assertNull(routed.reportedId(analog.id, false, routed.devices()))
        assertEquals("HDA Intel PCH [plughw:0,0]", direct.reportedId(analog.id, false, direct.devices()))
    }

    @Test fun sharedPlaybackFindsTheDevicesPlugBeforeTheFirstListing() {
        LinuxOutputBackend(shared, Hardware(), LinuxOutputBackend.DIRECT).open(analog.id, false, 48_000, OutputEncoding.F32, 200)
        assertEquals("HDA Intel PCH [plughw:0,0]", shared.last.deviceId)
    }

    @Test fun theSoundServerIsDetectedFromItsSockets() {
        val dir: File = Files.createTempDirectory("aurora-runtime").toFile()
        try {
            assertEquals("ALSA", LinuxOutputBackend.soundServer(dir.path))
            File(dir, "pulse").mkdirs()
            File(dir, "pulse/native").createNewFile()
            assertEquals("PulseAudio", LinuxOutputBackend.soundServer(dir.path))
            File(dir, "pipewire-0").createNewFile()
            assertEquals("PipeWire", LinuxOutputBackend.soundServer(dir.path))
            assertEquals("ALSA", LinuxOutputBackend.soundServer(null))
        } finally {
            dir.deleteRecursively()
        }
    }
}
