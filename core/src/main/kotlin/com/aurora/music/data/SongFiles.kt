package com.aurora.music.data

import com.aurora.music.model.Song
import java.io.File
import java.net.URI
import java.nio.file.Paths

// the file a song plays from, null when it streams
fun playedFile(song: Song): File? = CueClip.source(song.streamUrl).takeIf { it.startsWith("file:") }
    ?.let { runCatching { Paths.get(URI(it)).toFile() }.getOrNull() }

// where a song's file should be on this computer. servers name a path too, and windows signs in to a share
// as soon as one is looked at, so a share only counts when it is what plays
fun localFileOf(song: Song): File? = song.path.takeIf { it.isNotBlank() }?.let(::File)
    ?.takeIf { it.isAbsolute && !it.path.startsWith("\\\\") } ?: playedFile(song)
