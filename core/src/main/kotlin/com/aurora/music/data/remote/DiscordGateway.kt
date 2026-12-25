package com.aurora.music.data.remote

import com.aurora.music.util.AppLog
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

// user-token gateway presence since android has no local discord ipc
class DiscordGateway(
    private val onUsername: (String) -> Unit,
    private val onConnected: (Boolean) -> Unit,
    private val gatewayUrl: String = "wss://gateway.discord.gg/?v=10&encoding=json",
) {
    private val http get() = AuroraHttp.base
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var ready = false
    private var generation = 0L
    private var presenceJob: Job? = null
    private var reconnectJob: Job? = null
    private val presenceThrottle = PresenceThrottle<JsonObject>()
    @Volatile private var heartbeatAcknowledged = true
    private var ws: WebSocket? = null
    private var token: String = ""
    private var seq: Int? = null
    private var heartbeatJob: Job? = null
    @Volatile private var closedByUser = false
    private var backoffMs = MIN_BACKOFF_MS
    private var fatalToken: String? = null
    // the one picked in discord itself, null until ready tells it
    private var status: String? = null

    @Synchronized fun connect(token: String, activity: JsonObject?) {
        if (token.isBlank()) return
        disconnect()
        if (token != this.token) status = null
        this.token = token
        presenceThrottle.offer(activity)
        if (token == fatalToken) return
        closedByUser = false
        backoffMs = MIN_BACKOFF_MS
        open()
    }

    // true if a rejected token was parked
    @Synchronized fun clearFatal(): Boolean = (fatalToken != null).also { fatalToken = null }

    @Synchronized fun updateActivity(activity: JsonObject?) {
        presenceThrottle.offer(activity)
        if (ready) schedulePresence()
    }

    @Synchronized fun disconnect() {
        generation++; ready = false
        presenceJob?.cancel(); reconnectJob?.cancel()
        closedByUser = true
        heartbeatJob?.cancel()
        runCatching { ws?.close(1000, "bye") }
        ws = null
        onConnected(false)
    }

    @Synchronized private fun open() {
        val epoch = ++generation
        ready = false; seq = null
        ws?.cancel()
        val req = Request.Builder().url(gatewayUrl).build()
        ws = http.newWebSocket(req, Listener(epoch))
    }

    private fun identify() {
        val props = JsonObject().apply {
            addProperty("os", "Android")
            addProperty("browser", "Discord Android")
            addProperty("device", "Aurora")
        }
        val d = JsonObject().apply {
            addProperty("token", token)
            addProperty("capabilities", 16381)
            add("properties", props)
            addProperty("compress", false)
            add("presence", presence())
        }
        ws?.send(op(2, d))
    }

    private fun presence(): JsonObject {
        val activities = JsonArray()
        if (status != null && status != "invisible") presenceThrottle.latest?.let { activities.add(it) }
        return JsonObject().apply {
            addProperty("status", status ?: "unknown")
            addProperty("since", 0)
            add("activities", activities)
            addProperty("afk", false)
        }
    }

    private fun op(code: Int, d: JsonElement): String = JsonObject().apply {
        addProperty("op", code)
        add("d", d)
    }.toString()

    private fun heartbeat(): String = op(1, seq?.let(::JsonPrimitive) ?: JsonNull.INSTANCE)

    @Synchronized private fun schedulePresence() {
        if (!ready || presenceJob?.isActive == true) return
        presenceJob = scope.launch {
            delay(synchronized(this@DiscordGateway) { presenceThrottle.delayMs(System.nanoTime() / 1_000_000) })
            synchronized(this@DiscordGateway) {
                if (ready && !closedByUser) {
                    if (ws?.send(op(3, presence())) == true) {
                        presenceThrottle.sent(System.nanoTime() / 1_000_000)
                    }
                }
                presenceJob = null
            }
        }
    }

    private fun startHeartbeat(intervalMs: Long) {
        heartbeatJob?.cancel()
        heartbeatAcknowledged = true
        heartbeatJob = scope.launch {
            delay((intervalMs * 0.5).toLong())
            while (isActive) {
                if (!heartbeatAcknowledged) { reconnect(); return@launch }
                heartbeatAcknowledged = false
                runCatching { ws?.send(heartbeat()) }
                delay(intervalMs)
            }
        }
    }

    @Synchronized private fun reconnect() {
        if (closedByUser || reconnectJob?.isActive == true) return
        ready = false; generation++
        heartbeatJob?.cancel(); presenceJob?.cancel(); presenceJob = null
        ws?.cancel(); ws = null
        onConnected(false)
        val wait = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob = scope.launch {
            delay(wait)
            synchronized(this@DiscordGateway) { reconnectJob = null; if (!closedByUser) open() }
        }
    }

    @Synchronized private fun closed(code: Int) {
        if (code !in FATAL_CLOSE_CODES) return reconnect()
        AppLog.d(TAG, "rejected with $code, waiting for new credentials")
        fatalToken = token
        ready = false; generation++
        heartbeatJob?.cancel(); presenceJob?.cancel(); presenceJob = null; reconnectJob?.cancel()
        ws?.cancel(); ws = null
        onConnected(false)
    }

    private inner class Listener(private val epoch: Long) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            // only the sequence matters for ordinary dispatches so skip building their tree
            if (text.contains("\"op\":0") && !text.contains("READY") && !text.contains(SETTINGS_UPDATE)) {
                val s = dispatchSequence(text) ?: return
                synchronized(this@DiscordGateway) { if (epoch == generation && !closedByUser) seq = s }
                return
            }
            val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
            synchronized(this@DiscordGateway) { handle(json) }
        }

        private fun handle(json: JsonObject) {
            if (epoch != generation || closedByUser) return
            json.number("s")?.let { seq = it.toInt() }
            when (json.number("op")?.toInt() ?: -1) {
                10 -> {
                    val interval = json.getAsJsonObject("d").get("heartbeat_interval").asLong
                    startHeartbeat(interval)
                    identify()
                    AppLog.d(TAG, "HELLO interval=$interval, identifying")
                }
                0 -> if (json.text("t") == SETTINGS_UPDATE) {
                    val picked = json.child("d")?.child("settings")?.text("proto")?.let(::pickedStatus) ?: return
                    status = picked
                    if (ready) schedulePresence()
                } else if (json.text("t") == "READY") {
                    status = json.getAsJsonObject("d").text("user_settings_proto")?.let(::pickedStatus) ?: "online"
                    val user = json.getAsJsonObject("d").child("user")
                    val name = user?.text("global_name").orEmpty().ifBlank { user?.text("username").orEmpty() }
                    AppLog.d(TAG, "READY as ${AppLog.name(name)}")
                    onUsername(name)
                    onConnected(true)
                    ready = true
                    backoffMs = MIN_BACKOFF_MS
                    schedulePresence()
                }
                1 -> runCatching { ws?.send(heartbeat()) }
                11 -> heartbeatAcknowledged = true
                7, 9 -> { AppLog.d(TAG, "reconnect requested op=${json.number("op")}"); reconnect() }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = synchronized(this@DiscordGateway) {
            if (epoch != generation || closedByUser) return@synchronized
            AppLog.d(TAG, "closing $code $reason")
            closed(code)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = synchronized(this@DiscordGateway) {
            if (epoch != generation || closedByUser) return@synchronized
            AppLog.d(TAG, "closed $code $reason")
            closed(code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = synchronized(this@DiscordGateway) {
            if (epoch != generation || closedByUser) return@synchronized
            AppLog.d(TAG, "failure ${t.message}")
            reconnect()
        }
    }

    private companion object {
        const val TAG = "DiscordRpc"
        const val SETTINGS_UPDATE = "USER_SETTINGS_PROTO_UPDATE"
        const val MIN_BACKOFF_MS = 5_000L
        const val MAX_BACKOFF_MS = 300_000L
        val FATAL_CLOSE_CODES = setOf(4004, 4010, 4011, 4012, 4013, 4014)
    }
}

private fun dispatchSequence(text: String): Int? = runCatching {
    JsonReader(StringReader(text)).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "s" && reader.peek() == JsonToken.NUMBER) return@use reader.nextInt()
            reader.skipValue()
        }
        null
    }
}.getOrNull()

/** The status in the account's settings, a base64 protobuf: field 11 holds the status settings, their field 1 a wrapped string. */
private fun pickedStatus(settings: String): String? = runCatching {
    var bytes = Base64.getDecoder().decode(settings)
    for (field in listOf(11, 1, 1)) bytes = protoField(bytes, field) ?: return null
    bytes.toString(Charsets.UTF_8).takeIf { it in setOf("online", "idle", "dnd", "invisible") }
}.getOrNull()

private fun protoField(message: ByteArray, field: Int): ByteArray? {
    var at = 0
    var found: ByteArray? = null
    fun varint(): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            val byte = message[at++].toInt()
            value = value or ((byte and 127).toLong() shl shift)
            if (byte >= 0) return value
        }
        error("endless number")
    }
    while (at < message.size) {
        val key = varint()
        when ((key and 7).toInt()) {
            0 -> varint()
            1 -> at += 8
            2 -> {
                val size = varint()
                require(size in 0..message.size - at)
                if (key ushr 3 == field.toLong()) found = message.copyOfRange(at, at + size.toInt())
                at += size.toInt()
            }
            5 -> at += 4
            else -> error("unknown wire type")
        }
    }
    return found
}

private fun JsonObject.child(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.number(key: String): Number? = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asNumber

private fun JsonObject.text(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
