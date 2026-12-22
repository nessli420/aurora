package com.aurora.music.data

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException

private const val ATTEMPTS = 8

/** Windows doesn't move or replace a file while an antivirus or the search indexer looks at it, which takes a moment. */
internal fun <T> retryWhileInUse(move: () -> T): T {
    for (attempt in 1 until ATTEMPTS) try {
        return move()
    } catch (e: FileSystemException) {
        if (e is NoSuchFileException || e is FileAlreadyExistsException || e is AtomicMoveNotSupportedException) throw e
        Thread.sleep(attempt * 25L)
    }
    return move()
}
