package com.aurora.music.data

import java.io.File
import java.util.concurrent.ConcurrentHashMap

private const val STALE_MS = 60_000L
private val UNFINISHED = Regex("""\..+-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\.tmp""")
private val cleared = ConcurrentHashMap.newKeySet<File>()

/** A save cut short by the end of the process leaves its temporary file, which can be as big as the whole history. */
internal fun clearUnfinishedSaves(folder: File) {
    if (!cleared.add(folder)) return
    // one that is young can belong to a process that is just closing
    val stale = System.currentTimeMillis() - STALE_MS
    folder.listFiles { file -> UNFINISHED.matches(file.name) && file.lastModified() < stale }?.forEach(File::delete)
}
