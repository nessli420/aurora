package com.aurora.music.desktop.platform

import androidx.compose.ui.awt.ComposeWindow
import com.aurora.music.desktop.audio.decode.FfmpegRuntime
import com.aurora.music.desktop.natives.SystemNative
import com.aurora.music.util.AppLog
import com.aurora.music.util.FileLog
import kotlin.concurrent.thread

object DesktopRuntime {
    const val APP_USER_MODEL_ID = "com.aurora.music"
    private const val TAG = "DesktopRuntime"

    fun init(paths: DesktopPaths = DesktopPaths.default()): InstanceLock? {
        val instance = InstanceLock.acquire(paths.local) ?: return null
        AppLog.sink = FileLog(paths.logs)::write
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            AppLog.e(TAG, "Uncaught exception on ${thread.name}", error)
            com.aurora.music.diagnostics.Diagnostics.crashed(thread.name, error)
        }
        if (HostPlatform.isWindows) {
            runCatching { check(SystemNative.setAppUserModelId(APP_USER_MODEL_ID)) }
                .onFailure { AppLog.w(TAG, "Could not set the app user model id", it) }
        }
        // A video or download can reach JavaCPP before the background warmup.
        System.setProperty("org.bytedeco.javacpp.cachedir", paths.javacpp.absolutePath)
        if (!HostPlatform.isWindows) warmFfmpeg(paths)
        return instance
    }

    fun warmFfmpeg(paths: DesktopPaths) {
        thread(isDaemon = true, name = "ffmpeg-init") {
            runCatching { FfmpegRuntime.init(paths.javacpp) }.onFailure { AppLog.e(TAG, "FFmpeg failed to load", it) }
        }
    }

    fun attachTaskbarIdentity(window: ComposeWindow): AutoCloseable? {
        if (!HostPlatform.isWindows || System.getProperty("jpackage.app-version") == null) return null
        return runCatching {
            val launcher = ProcessHandle.current().info().command().orElseThrow()
            if (!window.isDisplayable) window.addNotify()
            val handle = window.windowHandle
            // jpackage embeds our multi-resolution Paper icon as group-icon resource 1.
            check(SystemNative.windowTaskbarIdentity(handle, APP_USER_MODEL_ID, "$launcher,-1") == 0)
            AutoCloseable { SystemNative.windowTaskbarIdentity(handle, null, null) }
        }.onFailure { AppLog.w(TAG, "Could not set the taskbar icon", it) }.getOrNull()
    }
}
