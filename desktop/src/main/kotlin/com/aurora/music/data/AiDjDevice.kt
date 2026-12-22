package com.aurora.music.data

import com.aurora.music.desktop.natives.SystemNative
import com.aurora.music.desktop.platform.HostPlatform
import java.io.File

object AiDjDevice {
    // null when the on-device models can run here, otherwise the reason they can't
    val unsupported: String? by lazy {
        val fits = runCatching {
            when {
                HostPlatform.isWindows -> SystemNative.hasAvx2()
                HostPlatform.isLinux -> File("/proc/cpuinfo").useLines { hasAvx2(it) }
                else -> true
            }
        }.getOrDefault(true)
        if (fits) null else "cpu"
    }

    // the models' library is built for avx2, without it the first call would end the whole app
    fun check(library: String, reason: () -> String? = { unsupported }) {
        if (library == "aurora_llm" && reason() != null) throw UnsatisfiedLinkError("$library needs a processor with avx2")
    }

    internal fun hasAvx2(cpuinfo: Sequence<String>): Boolean {
        val flags = cpuinfo.firstOrNull { it.startsWith("flags") } ?: return true
        return flags.substringAfter(':').trim().split(' ').containsAll(listOf("avx2", "fma", "f16c", "bmi2"))
    }
}
