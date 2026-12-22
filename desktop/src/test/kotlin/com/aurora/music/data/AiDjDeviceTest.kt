package com.aurora.music.data

import com.aurora.music.desktop.natives.SystemNative
import com.aurora.music.desktop.platform.HostPlatform
import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AiDjDeviceTest {
    private fun cpuinfo(flags: String) =
        sequenceOf("processor\t: 0", "model name\t: A processor with avx2 in its name", "flags\t\t: $flags", "bugs\t\t:", "")

    @Test fun linuxProcessorsNeedEverythingTheLibraryIsBuiltFor() {
        val haswell = "fpu vme sse4_1 sse4_2 movbe popcnt xsave avx f16c rdrand fma bmi1 avx2 smep bmi2 erms"
        assertTrue(AiDjDevice.hasAvx2(cpuinfo(haswell)))
        for (missing in listOf("avx2", "fma", "f16c", "bmi2")) {
            assertFalse(missing, AiDjDevice.hasAvx2(cpuinfo(haswell.split(' ').minus(missing).joinToString(" "))))
        }
        // small processors without any avx
        assertFalse(AiDjDevice.hasAvx2(cpuinfo("fpu vme sse4_1 sse4_2 movbe popcnt aes xsave rdrand sha_ni")))
        // names that only begin alike don't count
        assertFalse(AiDjDevice.hasAvx2(cpuinfo("avx avx2_extra fma4 f16c bmi2")))
    }

    @Test fun aComputerThatDoesNotSayKeepsTheModels() {
        assertTrue(AiDjDevice.hasAvx2(emptySequence()))
        assertTrue(AiDjDevice.hasAvx2(sequenceOf("processor\t: 0", "Features\t: fp asimd")))
    }

    @Test fun theModelsLibraryIsNeverLoadedWhereItWouldEndTheApp() {
        assertThrows(UnsatisfiedLinkError::class.java) { AiDjDevice.check("aurora_llm") { "cpu" } }
        AiDjDevice.check("aurora_llm") { null }
        AiDjDevice.check("aurora_native") { error("not asked for other libraries") }
    }

    // java looks at the same processor when it starts
    @Test fun windowsGivesTheSameAnswerAsJava() {
        assumeTrue(HostPlatform.isWindows)
        val java = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
        fun option(name: String) = java.getVMOption(name).value
        assertEquals(option("UseAVX").toInt() >= 2 && option("UseFMA").toBoolean() && option("UseBMI2Instructions").toBoolean(),
            SystemNative.hasAvx2())
    }
}
