package com.aurora.music.desktop.natives

import com.aurora.music.data.AiDjDevice
import java.io.File

object NativeLoader {
    private val loaded = mutableSetOf<String>()

    val directory: File?
        get() = System.getProperty("compose.application.resources.dir")?.let(::File)

    fun load(name: String) {
        // outside the lock, the answer can need another library
        AiDjDevice.check(name)
        loadOnce(name)
    }

    @Synchronized
    private fun loadOnce(name: String) {
        if (name in loaded) return
        val file = directory?.resolve(System.mapLibraryName(name))
        if (file != null && file.isFile) System.load(file.absolutePath) else System.loadLibrary(name)
        loaded += name
    }
}
