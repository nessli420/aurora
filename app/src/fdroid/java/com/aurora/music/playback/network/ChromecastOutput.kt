package com.aurora.music.playback.network

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

// chromecast needs google's closed library, so nothing ever becomes available here
@UnstableApi
class ChromecastOutput(context: Context) {
    val player: Player? get() = null

    fun start(disposed: () -> Boolean, available: () -> Unit, unavailable: () -> Unit, changed: (Player) -> Unit) {}

    fun receiver(): NetworkReceiver? = null

    fun release() {}
}
