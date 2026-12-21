package com.aurora.music.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkSwitchTest {
    @Test fun connectionsAreKeptOnANetworkAndLeftBehindWithIt() {
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse().setBody("x")) }
            val http = OkHttpClient()
            val switch = NetworkSwitch(http.connectionPool)
            fun reused(): Boolean {
                http.newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body!!.string() }
                return server.takeRequest().sequenceNumber > 0
            }
            switch.on("wifi")
            assertEquals(false, reused())
            switch.on("wifi")
            assertEquals(true, reused())
            switch.on("mobile")
            assertEquals(false, reused())
            switch.on("mobile")
            assertEquals(true, reused())
        }
    }
}
