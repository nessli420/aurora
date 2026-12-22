package com.aurora.music.data

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FailedAnalysesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aSongWaitsTwoWeeksAcrossRestarts() {
        val file = File(tmp.root, "failed")
        var now = 1_800_000_000_000L
        val day = 24 * 3_600_000L
        FailedAnalyses(file) { now }.add("old")
        now += 10 * day
        FailedAnalyses(file) { now }.add("new")
        assertEquals(setOf("old", "new"), FailedAnalyses(file) { now }.recent())
        now += 5 * day
        assertEquals(setOf("new"), FailedAnalyses(file) { now }.recent())
        now += 10 * day
        assertTrue(FailedAnalyses(file) { now }.recent().isEmpty())
        // a clock that was far ahead must not keep a song away for years
        now -= 400 * day
        assertTrue(FailedAnalyses(file) { now }.recent().isEmpty())
    }

    @Test fun anUnreadableListOnlyMeansAnotherTry() {
        val failures = FailedAnalyses(File(tmp.root, "failed").apply { writeText("{\"a\":") })
        assertTrue(failures.recent().isEmpty())
        failures.add("b")
        assertEquals(setOf("b"), failures.recent())
    }

    @Test fun onlyASourceThatAnswersIsToBlame() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(206).setBody("ID"))
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        val url = server.url("/song").toString()
        assertTrue(streamAnswers(url, mapOf("User-Agent" to "Test")))
        assertEquals(listOf("bytes=0-1", "Test"), server.takeRequest().let { listOf(it.getHeader("Range"), it.getHeader("User-Agent")) })
        assertFalse(streamAnswers(url))
        server.shutdown()
        assertFalse(streamAnswers(url))
        assertFalse(streamAnswers("aurora-yt://x"))
    }
}
