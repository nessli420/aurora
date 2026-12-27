package com.aurora.music.desktop.web

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.cef.CefApp.CefAppState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChromiumStartTest {
    private val status = MutableStateFlow<Chromium.Status>(Chromium.Status.Preparing(downloading = false, fraction = -1f))

    @Test fun aMissingSystemLibraryIsShownInsteadOfLoadingForEver() {
        assertThrows(Exception::class.java) {
            runBlocking { Chromium.reporting<Unit>(status) { throw UnsatisfiedLinkError("libnss3.so: cannot open shared object file") } }
        }
        assertEquals(Chromium.Status.Failed("libnss3.so: cannot open shared object file"), status.value)
    }

    @Test fun leavingWhileItStartsIsNoFailure() = runBlocking {
        val start = launch(start = CoroutineStart.UNDISPATCHED) { Chromium.reporting<Unit>(status) { awaitCancellation() } }
        start.cancelAndJoin()
        assertEquals(Chromium.Status.Idle, status.value)
    }

    @Test fun aFinishedStartIsReady() = runBlocking {
        assertEquals("client", Chromium.reporting(status) { "client" })
        assertEquals(Chromium.Status.Ready, status.value)
    }

    @Test fun aBrowserThatDidNotStartSaysWhy() {
        val log = File.createTempFile("aurora-chromium", ".log")
        try {
            log.writeText("[1:2:1227/191743.300:WARNING:a.cc(1)] slow\n[1:2:1227/191743.379:ERROR:b/c.cc:340] The profile is in use\n")
            assertEquals("The profile is in use", Chromium.startFailure(CefAppState.INITIALIZATION_FAILED, log)?.message)
            assertNull(Chromium.startFailure(CefAppState.INITIALIZED, log))
        } finally {
            log.delete()
        }
        assertEquals("Chromium stopped while starting and gave no reason", Chromium.startFailure(CefAppState.INITIALIZATION_FAILED, log)?.message)
        assertNotNull(Chromium.startFailure(CefAppState.INITIALIZATION_FAILED, null))
    }

    @Test fun aQuitThatReachesTheBrowserClosesAurora() {
        var quits = 0
        assertTrue("the browser would close alone", BrowserQuit { quits++ }.onBeforeTerminate())
        assertEquals(1, quits)
    }
}
