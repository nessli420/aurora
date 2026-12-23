package com.aurora.music.desktop.platform

import com.aurora.music.util.AppLog
import com.sun.jna.Native
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.Win32VK
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

/** Ctrl+Alt+↑ and Ctrl+Alt+↓, which Windows brings to Aurora whatever app is in front, also while its window is closed to the tray. */
class VolumeKeys internal constructor(private val modifiers: Int, up: Int, down: Int, private val retryMs: Long) {
    enum class State { OFF, READY, TAKEN }

    constructor() : this(WinUser.MOD_CONTROL or WinUser.MOD_ALT, Win32VK.VK_UP.code, Win32VK.VK_DOWN.code, retryMs = 10_000)

    private val steps = mapOf(up to 1, down to -1)
    private val mutableState = MutableStateFlow(State.OFF)

    /** [State.TAKEN] while another app has one of the keys, which windows gives to whoever asks first. */
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** 1 for louder and -1 for quieter, over and over while a key is held down. No other app gets the keys for as long as this is collected. */
    val presses: Flow<Int> = channelFlow {
        try {
            while (true) {
                Listener { trySend(it) }.use {
                    mutableState.value = if (it.listening) State.READY else State.TAKEN
                    if (it.listening) awaitCancellation()
                }
                delay(retryMs)
            }
        } finally {
            mutableState.value = State.OFF
        }
    }.flowOn(Dispatchers.IO)

    // the presses arrive in the message queue of the thread that asked for the keys, and only that thread can give them back
    private inner class Listener(private val onStep: (Int) -> Unit) : AutoCloseable {
        private val threadId = CompletableFuture<Int?>()
        val listening: Boolean get() = threadId.get() != null

        private val thread = thread(isDaemon = true, name = "volume-keys") {
            // whoever waits for the id gets an answer even if windows can't be asked at all
            try { listen() } finally { threadId.complete(null) }
        }

        private fun listen() {
            val user = User32.INSTANCE
            val held = steps.keys.takeWhile { user.RegisterHotKey(null, it, modifiers, it) }
            try {
                if (held.size == steps.size) {
                    threadId.complete(Kernel32.INSTANCE.GetCurrentThreadId())
                    val message = WinUser.MSG()
                    while (user.GetMessage(message, null, 0, 0) > 0) {
                        if (message.message == WinUser.WM_HOTKEY) steps[message.wParam.toInt()]?.let(onStep)
                    }
                } else if (state.value != State.TAKEN) {
                    // said once, not at every new try
                    AppLog.w(TAG, "Another app has the volume keys: error ${Native.getLastError()}")
                }
            } finally {
                held.forEach { user.UnregisterHotKey(null, it) }
            }
        }

        override fun close() {
            threadId.get()?.let { User32.INSTANCE.PostThreadMessage(it, WinUser.WM_QUIT, WPARAM(0), LPARAM(0)) }
            thread.join()
        }
    }

    companion object {
        private const val TAG = "VolumeKeys"
        val supported: Boolean get() = HostPlatform.isWindows
    }
}
