package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class AppleMusicClientTest {
    @Test fun aRequestEndsWithTheWaitForIt() = runBlocking {
        val asked = CountDownLatch(1)
        val client = AppleMusicClient({ AppleMusicWebSession("login", "nl") }, silent(asked), savedToken = { "token" })
        val started = System.nanoTime()
        assertNull(withTimeoutOrNull(300) { client.get("/v1/me/library/songs?limit=100") })
        assertEquals(0, asked.count)
        assertTrue("the time limit has to hold", System.nanoTime() - started < 10_000_000_000L)
    }
}
