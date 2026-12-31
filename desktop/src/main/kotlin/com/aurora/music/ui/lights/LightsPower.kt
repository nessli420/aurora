package com.aurora.music.ui.lights

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.aurora.music.desktop.linux.PortalCalm
import com.aurora.music.desktop.mac.ObjC
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.ui.LocalWindowShown
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// the lights only move while the window can be seen
@Composable
internal fun rememberLightsAwake(): Boolean = LocalWindowShown.current

// animations turned off in the system settings, or the battery saver is on
@Composable
internal fun rememberLightsStill(): Boolean {
    val shown = LocalWindowShown.current
    val still by produceState(lastRead, shown) {
        while (shown) {
            value = withContext(Dispatchers.IO) { SystemCalm.wanted() }
            lastRead = value
            delay(10_000)
        }
    }
    return still
}

@Volatile private var lastRead = false

private object SystemCalm {
    private const val CLIENT_AREA_ANIMATION = 0x1042

    fun wanted(): Boolean = runCatching {
        when {
            HostPlatform.isWindows -> !animated() || saving()
            HostPlatform.isMac -> asks("NSWorkspace", "sharedWorkspace", "accessibilityDisplayShouldReduceMotion") || asks("NSProcessInfo", "processInfo", "isLowPowerModeEnabled")
            HostPlatform.isLinux -> PortalCalm.wanted()
            else -> false
        }
    }.getOrDefault(false)

    private fun animated(): Boolean = IntByReference(1).also { Windows.user.SystemParametersInfoW(CLIENT_AREA_ANIMATION, 0, it.pointer, 0) }.value != 0

    // the fourth byte of the power status is 1 while the battery saver is on
    private fun saving(): Boolean = Memory(12).let { Windows.kernel.GetSystemPowerStatus(it) && it.getByte(3) == 1.toByte() }

    private fun asks(owner: String, shared: String, question: String): Boolean =
        ObjC.msg(ObjC.clsOrNull(owner), shared)?.let { ObjC.msgLong(it, question) and 0xFF != 0L } ?: false

    private object Windows {
        val user: UserApi = Native.load("user32", UserApi::class.java)
        val kernel: KernelApi = Native.load("kernel32", KernelApi::class.java)
    }

    @Suppress("FunctionName")
    private interface UserApi : Library {
        fun SystemParametersInfoW(action: Int, param: Int, value: Pointer, update: Int): Boolean
    }

    @Suppress("FunctionName")
    private interface KernelApi : Library {
        fun GetSystemPowerStatus(status: Pointer): Boolean
    }
}
