package com.aurora.music.data.remote

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.mergeNamespace
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AudiobookshelfMediaAccessTest {
    @Test fun mediaUsesItsOwnAccountAndNeverForwardsTheKeyOnRedirect() {
        MockWebServer().use { server ->
            val reader = Session(server.url("/books").toString(), "reader", "", "fixture-key", ServerType.AUDIOBOOKSHELF)
            val client = OkHttpClient.Builder().addNetworkInterceptor(AudiobookshelfMediaAccess { listOf(reader) }).build()
            val url = server.url("/books/api/items/book/file/123").newBuilder()
                .addQueryParameter("aurora_abs", mergeNamespace(reader)).build()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/outside"))
            server.enqueue(MockResponse().setBody("test"))
            client.newCall(Request.Builder().url(url).header("Range", "bytes=42-").build()).execute().use { assertEquals(200, it.code) }
            val initial = server.takeRequest()
            assertEquals("/books/api/items/book/file/123", initial.path)
            assertEquals("Bearer fixture-key", initial.getHeader("Authorization"))
            assertEquals("bytes=42-", initial.getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Authorization"))

            for (invalid in listOf(url.newBuilder().encodedPath("/another/api/items/book/cover").build(),
                    url.newBuilder().setQueryParameter("aurora_abs", "other-account").build())) {
                assertThrows(IOException::class.java) {
                    client.newCall(Request.Builder().url(invalid).build()).execute().close()
                }
            }
            assertEquals(2, server.requestCount)
        }
    }
}
