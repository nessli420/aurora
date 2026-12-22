package com.aurora.music.desktop.platform

import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

fun desktopFileUri(path: String): String = File(path).toPath().toUri().toString()

// the same for every way to write the same file. only linux keeps music and Music side by side
internal fun pathKey(path: String): String = if (HostPlatform.isLinux) path else path.lowercase(Locale.ROOT)

fun openDesktopUri(uri: String): InputStream? =
    if (!uri.startsWith("file:")) null
    else runCatching { Files.newInputStream(Path.of(URI(uri))) }.getOrNull()
