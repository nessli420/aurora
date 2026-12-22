package com.aurora.music.util

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LatestRequestTest {
    @Test fun anOlderSearchNeverReplacesANewerOne() = runTest {
        val latest = LatestRequest(this)
        val shown = mutableListOf<String?>()
        val slow = CompletableDeferred<String>()
        val quick = CompletableDeferred<String>()
        // both backends answer through runCatching, which also swallows the cancellation
        latest.run({ runCatching { slow.await() }.getOrNull() }) { shown += it }
        runCurrent()
        latest.run({ runCatching { quick.await() }.getOrNull() }) { shown += it }
        runCurrent()
        assertEquals(emptyList<String?>(), shown)
        quick.complete("new")
        runCurrent()
        slow.complete("old")
        runCurrent()
        assertEquals(listOf<String?>("new"), shown)
    }

    @Test fun oneAfterTheOtherBothAnswer() = runTest {
        val latest = LatestRequest(this)
        val shown = mutableListOf<Int>()
        latest.run({ 1 }) { shown += it }
        runCurrent()
        latest.run({ 2 }) { shown += it }
        runCurrent()
        assertEquals(listOf(1, 2), shown)
    }
}
