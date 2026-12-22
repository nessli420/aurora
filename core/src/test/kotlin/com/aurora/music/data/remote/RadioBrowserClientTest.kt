package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class RadioBrowserClientTest {
    private val uuid = "960e57c8-0601-11e8-ae97-52543be04c81"
    private val threads = CopyOnWriteArrayList<Thread>()
    private val paths = CopyOnWriteArrayList<String>()

    private fun client(answer: () -> String) = RadioBrowserClient(OkHttpClient.Builder().addInterceptor { chain ->
        threads += Thread.currentThread()
        paths += chain.request().url.encodedPath
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(answer().toResponseBody()).build()
    }.build())

    // the click is counted from the thread that draws the page and starts the music
    @Test fun countingAClickDoesNotHoldUpTheCaller() = runBlocking {
        client { """{"ok":true}""" }.registerClick(uuid)
        assertEquals(listOf("/json/url/$uuid"), paths)
        assertNotEquals(Thread.currentThread(), threads.single())
    }

    @Test fun aDirectoryOutOfReachOnlyLosesTheClick() = runBlocking {
        val client = client { throw IOException("no network") }
        client.registerClick(uuid)
        assertEquals("every mirror was tried", 4, paths.size)
        assertNull(client.topStations())
    }
}
