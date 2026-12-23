package com.aurora.music.desktop.platform

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Tlhelp32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.Win32VK
import com.sun.jna.platform.win32.WinDef.DWORD
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class VolumeKeysTest {
    // hardly any keyboard has these, so a run takes no key away from the person at the computer
    private val louder = Win32VK.VK_F21.code
    private val quieter = Win32VK.VK_F22.code
    private val keys = VolumeKeys(modifiers = 0, louder, quieter, retryMs = 50)

    @Before fun theKeysAreFree() {
        assumeTrue(VolumeKeys.supported)
        assumeTrue("another app has the keys", isFree(louder) && isFree(quieter))
    }

    // hot keys belong to a thread, so all of these run on the one of the test
    private fun take(key: Int) = User32.INSTANCE.RegisterHotKey(null, key, 0, key)
    private fun give(key: Int) = User32.INSTANCE.UnregisterHotKey(null, key)
    private fun isFree(key: Int) = take(key).also { if (it) give(key) }

    /** Sends what windows sends for a pressed key, since a real press would also reach the app in front. Only the listener's thread knows what to do with it. */
    private fun press(key: Int) {
        val kernel = Kernel32.INSTANCE
        val threads = kernel.CreateToolhelp32Snapshot(Tlhelp32.TH32CS_SNAPTHREAD, DWORD(0))
        val thread = Tlhelp32.THREADENTRY32()
        var more = kernel.Thread32First(threads, thread)
        while (more) {
            if (thread.th32OwnerProcessID == kernel.GetCurrentProcessId()) {
                User32.INSTANCE.PostThreadMessage(thread.th32ThreadID, WinUser.WM_HOTKEY, WPARAM(key.toLong()), LPARAM(0))
            }
            more = kernel.Thread32Next(threads, thread)
        }
        kernel.CloseHandle(threads)
    }

    private fun collecting(block: suspend (Channel<Int>) -> Unit) = runBlocking {
        val steps = Channel<Int>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) { keys.presses.collect { steps.send(it) } }
        try { withTimeout(10_000) { block(steps) } } finally { job.cancelAndJoin() }
    }

    @Test fun eachPressIsOneStep() = collecting { steps ->
        keys.state.first { it == VolumeKeys.State.READY }
        val pressed = listOf(louder, quieter, quieter, quieter, louder)
        pressed.forEach(::press)
        assertEquals(pressed.map { if (it == louder) 1 else -1 }, List(pressed.size) { steps.receive() })
        assertNull(steps.tryReceive().getOrNull())
    }

    @Test fun theKeysGoBackToEveryoneOnceNobodyListens() {
        repeat(3) {
            collecting {
                keys.state.first { it == VolumeKeys.State.READY }
                assertFalse(isFree(louder) || isFree(quieter))
            }
            assertEquals(VolumeKeys.State.OFF, keys.state.value)
            assertTrue(isFree(louder) && isFree(quieter))
        }
    }

    @Test fun aKeyAnotherAppHasIsReportedAndTakenOnceItIsFree() {
        for (key in listOf(louder, quieter)) {
            assertTrue(take(key))
            collecting { steps ->
                keys.state.first { it == VolumeKeys.State.TAKEN }
                // half a pair is no use, so the other one stays free but for the moment of each new try
                assertTrue(List(20) { isFree(if (key == louder) quieter else louder) }.any { it })
                give(key)
                keys.state.first { it == VolumeKeys.State.READY }
                press(key)
                assertEquals(if (key == louder) 1 else -1, steps.receive())
            }
        }
    }
}
