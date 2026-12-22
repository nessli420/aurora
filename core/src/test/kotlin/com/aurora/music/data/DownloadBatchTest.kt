package com.aurora.music.data

import com.aurora.music.data.DownloadState.Done
import com.aurora.music.data.DownloadState.Downloading
import com.aurora.music.data.DownloadState.Failed
import com.aurora.music.data.DownloadState.Queued
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadBatchTest {
    private val batch = DownloadBatch()
    private fun states(vararg states: Pair<String, DownloadState>) = batch.ended(mapOf(*states))

    @Test fun onlyTheSongsOfThisBatchCount() {
        assertNull(states("a" to Queued, "b" to Queued))
        assertNull(states("a" to Failed, "b" to Downloading(0.5f)))
        assertEquals(1, states("a" to Failed, "b" to Done))
        // another album, and all of it arrives
        assertNull(states("a" to Failed, "b" to Done, "c" to Queued))
        assertEquals(0, states("a" to Failed, "b" to Done, "c" to Done))
    }

    @Test fun aSongThatFailsAgainCountsAgain() {
        states("a" to Queued)
        assertEquals(1, states("a" to Failed))
        assertNull(states("a" to Queued))
        assertEquals(1, states("a" to Failed))
    }

    // the first change that is seen can already hold a failure
    @Test fun aSongThatFailsWhileTheOthersAreBeingQueuedCounts() {
        assertNull(states("old" to Failed))
        assertNull(states("old" to Failed, "a" to Failed, "b" to Queued))
        assertEquals(1, states("old" to Failed, "a" to Failed, "b" to Done))
    }

    @Test fun nothingIsAnnouncedWithoutADownload() {
        assertNull(states())
        assertNull(states("old" to Failed, "b" to Done))
        assertNull(states("b" to Done))
    }
}
