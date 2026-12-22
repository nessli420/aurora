package com.aurora.music.playback.network

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager

/** Holds the locks a player on this device would take for a stream: a speaker gets its songs and its commands from here. */
internal class NetworkAwake(context: Context) : (Boolean) -> Unit {
    private val cpu = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:network").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION") // the replacement only works while the screen is on
    private val wifi = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "aurora:network")?.apply { setReferenceCounted(false) }

    override fun invoke(needed: Boolean) {
        if (needed) {
            cpu.acquire()
            wifi?.acquire()
        } else {
            if (cpu.isHeld) cpu.release()
            if (wifi?.isHeld == true) wifi.release()
        }
    }
}
