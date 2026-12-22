package com.aurora.music.data

/** Tells when the last download of a batch ends, and how many songs of that batch failed. */
class DownloadBatch {
    // failures from before the batch, less the songs it tries again
    private var old = emptySet<String>()
    private var running = false

    /** The number that failed once nothing is left to download, null as long as there is or when nothing was. */
    fun ended(states: Map<String, DownloadState>): Int? {
        val failed = states.filterValues { it is DownloadState.Failed }.keys
        val active = states.values.any { it is DownloadState.Queued || it is DownloadState.Downloading }
        val result = if (running && !active) (failed - old).size else null
        old = if (active) old intersect failed else failed
        running = active
        return result
    }
}
