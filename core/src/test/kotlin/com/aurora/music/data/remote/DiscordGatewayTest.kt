package com.aurora.music.data.remote

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DiscordGatewayTest {
    @Test fun theStatusPickedInDiscordIsKeptAndAnInvisibleAccountShowsNoSong() {
        val told = gateway(ready = ""","user_settings_proto":"${settings("dnd")}"""") { discord ->
            assertEquals("discord decides until the status is known", "unknown" to 0, next())
            assertEquals("dnd" to 1, next())
            // picked on another device
            discord().send("""{"op":0,"s":2,"t":"USER_SETTINGS_PROTO_UPDATE","d":{"partial":true,"settings":{"type":1,"proto":"${settings("invisible")}"}}}""")
            assertEquals("invisible" to 0, next())
        }
        assertEquals(0, told)
    }

    @Test fun withoutReadableSettingsTheSongStillShows() {
        for (broken in listOf("", ""","user_settings_proto":"not a protobuf"""", ""","user_settings_proto":"${settings("")}"""")) gateway(broken) {
            assertEquals("unknown" to 0, next())
            assertEquals("online" to 1, next())
        }
    }

    private class Told(val messages: LinkedBlockingQueue<JsonObject>) {
        fun next(): Pair<String, Int> = checkNotNull(messages.poll(10, TimeUnit.SECONDS)) { "Discord was told nothing" }
            .let { it["status"].asString to it.getAsJsonArray("activities").size() }
    }

    /** runs [test] against a discord that answers a login with [ready], and tells how many messages were left over */
    private fun gateway(ready: String, test: Told.(() -> WebSocket) -> Unit): Int {
        val told = Told(LinkedBlockingQueue())
        lateinit var socket: WebSocket
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket; webSocket.send("""{"op":10,"d":{"heartbeat_interval":60000}}""") }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = JsonParser.parseString(text).asJsonObject
                when (message["op"].asInt) {
                    2 -> {
                        told.messages += message.getAsJsonObject("d").getAsJsonObject("presence")
                        webSocket.send("""{"op":0,"s":1,"t":"READY","d":{"user":{"username":"test"}$ready}}""")
                    }
                    3 -> told.messages += message.getAsJsonObject("d")
                }
            }
        }))
        server.start()
        val gateway = DiscordGateway({}, {}, server.url("/").toString())
        try {
            gateway.connect("a token", JsonObject().apply { addProperty("name", "a song") })
            told.test { socket }
        } finally { gateway.disconnect(); server.shutdown() }
        return told.messages.size
    }

    /** settings with a few other fields around the status, as discord sends them */
    private fun settings(status: String): String {
        fun field(number: Int, value: ByteArray) = byteArrayOf((number shl 3 or 2).toByte(), value.size.toByte()) + value
        val picked = field(1, field(1, status.toByteArray())) + field(2, "away".toByteArray()) + byteArrayOf(24, 1)
        return Base64.getEncoder().encodeToString(field(1, byteArrayOf(8, 14)) + field(11, picked) + field(12, field(1, "en".toByteArray())))
    }
}
