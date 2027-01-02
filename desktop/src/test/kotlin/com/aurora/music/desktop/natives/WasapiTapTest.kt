package com.aurora.music.desktop.natives

import com.aurora.music.desktop.platform.HostPlatform
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer

// only what needs no device: this pc may be playing something
class WasapiTapTest {
    @Test fun aStreamThatIsGoneHasNothingToLookAt() {
        assumeTrue(HostPlatform.isWindows)
        assertEquals(0L, WasapiNative.watch(-5, 1 shl 20))
        assertEquals(0, WasapiNative.readTap(-5, ByteBuffer.allocateDirect(64)))
        assertTrue(WasapiNative.markTap(-5, 0, 1, 1))
        assertFalse(WasapiNative.takeTapBroken(-5))
        assertTrue(WasapiNative.tapClosed(-5))
        WasapiNative.unwatch(-5, -5)
    }
}
