package com.aurora.music.playback.network

import android.content.Context
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.aurora.music.util.AppLog
import com.google.android.gms.cast.framework.CastContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

// the playback service's side of chromecast, empty in the f-droid version
@UnstableApi
class ChromecastOutput(private val context: Context) {
    private var castPlayer: CastPlayer? = null
    val player: Player? get() = castPlayer

    fun start(disposed: () -> Boolean, available: () -> Unit, unavailable: () -> Unit, changed: (Player) -> Unit) {
        val task = runCatching { CastContext.getSharedInstance(context.applicationContext, Dispatchers.IO.asExecutor()) }.getOrNull() ?: return
        task.addOnFailureListener { AppLog.w("AuroraCast", "Cast is unavailable", it) }
        task.addOnSuccessListener { castContext ->
            if (disposed()) return@addOnSuccessListener
            val cp = CastPlayer(castContext)
            cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() = available()
                override fun onCastSessionUnavailable() = unavailable()
            })
            castPlayer = cp
            cp.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = changed(cp)
            })
            // a session resumed before this listener existed
            if (cp.isCastSessionAvailable) available()
        }
    }

    // null while the receiver's address is unknown
    fun receiver(): NetworkReceiver? {
        val session = runCatching { CastContext.getSharedInstance(context).sessionManager.currentCastSession }.getOrNull()
        val host = session?.castDevice?.inetAddress?.hostAddress
        if (host.isNullOrBlank()) return null
        return CastNetworkReceiver(host, session)
    }

    fun release() {
        runCatching { castPlayer?.setSessionAvailabilityListener(null); castPlayer?.release() }
        castPlayer = null
    }
}
