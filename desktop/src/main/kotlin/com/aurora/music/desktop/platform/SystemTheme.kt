package com.aurora.music.desktop.platform

import com.aurora.music.desktop.linux.PortalColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.jetbrains.skiko.currentSystemTheme

// whether the computer is set to dark. compose reads that once per process, so this asks again
object SystemTheme {
    // null when the system doesn't say
    fun dark(): Boolean? = runCatching {
        if (HostPlatform.isLinux) PortalColorScheme.dark() else when (currentSystemTheme) {
            org.jetbrains.skiko.SystemTheme.DARK -> true
            org.jetbrains.skiko.SystemTheme.LIGHT -> false
            org.jetbrains.skiko.SystemTheme.UNKNOWN -> null
        }
    }.getOrNull()

    fun changes(read: () -> Boolean? = ::dark, everyMs: Long = 4_000): Flow<Boolean> = flow {
        while (true) {
            read()?.let { emit(it) }
            delay(everyMs)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
}
