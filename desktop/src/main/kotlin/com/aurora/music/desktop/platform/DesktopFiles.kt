package com.aurora.music.desktop.platform

import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

fun desktopFileUri(path: String): String = File(path).toPath().toUri().toString()

// the same for every way to write the same file. only linux keeps music and Music side by side, and Path ends a network share with a backslash
internal fun pathKey(path: String): String = File(path).path.let { if (HostPlatform.isLinux) it else it.lowercase(Locale.ROOT) }

fun openDesktopUri(uri: String): InputStream? =
    if (!uri.startsWith("file:")) null
    else runCatching { Files.newInputStream(Path.of(URI(uri))) }.getOrNull()
