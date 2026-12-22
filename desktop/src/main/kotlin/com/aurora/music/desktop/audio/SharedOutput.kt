package com.aurora.music.desktop.audio

import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.desktop.platform.DesktopSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Opens [deviceId] next to the player and other apps. A player that held the device for itself lets go a moment after
 * it was asked to, so a refusal is waited out for a while, unless [givenUp].
 */
internal fun OutputBackend.openShared(deviceId: String?, sampleRate: Int, bufferMs: Int, givenUp: () -> Boolean = { false }): AudioOutput {
    val deadline = System.nanoTime() + RELEASE_WAIT_NANOS
    while (true) {
        try {
            return open(deviceId, false, sampleRate, OutputEncoding.F32, bufferMs)
        } catch (e: Exception) {
            if (givenUp() || System.nanoTime() >= deadline) throw e
            Thread.sleep(50)
        }
    }
}

private const val RELEASE_WAIT_NANOS = 2_000_000_000L

/** [chosen] while it is plugged in, otherwise null for the system's own device: opening one that is gone only fails. */
internal fun OutputBackend.availableDevice(chosen: String?): String? =
    chosen?.takeIf { id -> runCatching { devices().any { it.id == id } }.getOrDefault(true) }

/** Where an engine beside the player's plays: on the device the listener chose, while it is plugged in. */
internal suspend fun DesktopSettings.availableDevice(): String? {
    val chosen = outputDeviceId.first()
    return withContext(Dispatchers.IO) { defaultOutputBackend().availableDevice(chosen) }
}

/** Keeps the computer awake while anybody asks for it: a mix can start before the player it paused has let go. */
internal class AwakeHolds(private val set: (Boolean) -> Unit) {
    private val holders = mutableSetOf<Any>()

    @Synchronized
    fun hold(holder: Any, enabled: Boolean) {
        val before = holders.isNotEmpty()
        if (enabled) holders += holder else holders -= holder
        if (holders.isNotEmpty() != before) set(!before)
    }
}
