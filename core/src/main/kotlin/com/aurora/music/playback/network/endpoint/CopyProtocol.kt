package com.aurora.music.playback.network.endpoint

import com.aurora.music.data.copying.CopyPart
import com.aurora.music.data.copying.CopyResult
import com.aurora.music.data.copying.UnmatchedSong
import com.aurora.music.playback.network.endpoint.RendererJson.long
import com.aurora.music.playback.network.endpoint.RendererJson.text
import com.google.gson.JsonObject
import java.util.UUID

/** Which way things go, as the device that asks sees it. */
enum class CopyDirection(val key: String) {
    SEND("send"), FETCH("fetch");
    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: throw RendererException("invalid_request", "Invalid copy request.") }
}

/** Where a copy stands on the device that was asked. */
enum class CopyState(val key: String, val over: Boolean = false) {
    WAITING("waiting"), PREPARING("preparing"), READY("ready"), MERGING("merging"),
    DONE("done", true), DECLINED("declined", true), EXPIRED("expired", true), CANCELLED("cancelled", true), FAILED("failed", true);
    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: throw RendererException("invalid_response", "Invalid copy state.") }
}

/** What the asking device wants. Nothing is read or changed before somebody on the other one agrees. */
data class CopyRequest(
    val direction: CopyDirection,
    val parts: Map<CopyPart, Int>,
    val format: Int,
    val size: Long = 0,
    val sha256: String = "",
    // made by who asks, so a copy can be called off before its first answer came
    val id: String = UUID.randomUUID().toString(),
)

data class CopyStatus(
    val id: String,
    val state: CopyState,
    // of the file that comes or goes
    val size: Long = 0,
    val sha256: String = "",
    val received: Long = 0,
    val error: String? = null,
    val result: CopyResult? = null,
)

/** What answers copy requests of paired devices. Every call has been authenticated and names who asks. */
interface CopyHost {
    fun begin(controller: PairedController, request: CopyRequest): CopyStatus
    fun status(controller: PairedController, id: String): CopyStatus
    fun receive(controller: PairedController, id: String, offset: Long, bytes: ByteArray): CopyStatus
    fun read(controller: PairedController, id: String, offset: Long): ByteArray
    /** The file has arrived, whichever way it went. */
    fun finish(controller: PairedController, id: String): CopyStatus
    fun cancel(controller: PairedController, id: String): CopyStatus
    /** That device isn't paired any more. */
    fun revoked(controllerId: String)
    /** Nobody can reach this device any more. */
    fun stopped()
}

internal object CopyJson {
    // small enough to arrive in time over a slow connection
    const val CHUNK = 256 * 1024
    private val SHA = Regex("[0-9a-f]{64}")
    private val ID = Regex("[0-9a-f-]{36}")

    fun encode(request: CopyRequest) = JsonObject().apply {
        addProperty("action", "begin")
        addProperty("id", request.id)
        addProperty("direction", request.direction.key)
        addProperty("format", request.format)
        addProperty("size", request.size)
        addProperty("sha256", request.sha256)
        add("parts", counts(request.parts))
    }

    fun request(body: JsonObject): CopyRequest {
        val direction = CopyDirection.of(body.text("direction", 8))
        val parts = counts(body.getAsJsonObject("parts") ?: throw RendererException("invalid_request", "Invalid copy request."))
        if (parts.isEmpty()) throw RendererException("invalid_request", "Nothing to copy was chosen.")
        val sha = body.get("sha256")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
        val size = body.long("size")
        if (direction == CopyDirection.SEND && (size <= 0 || !SHA.matches(sha))) throw RendererException("invalid_request", "Invalid copy request.")
        val id = body.text("id", 36)
        if (!ID.matches(id)) throw RendererException("invalid_request", "Invalid copy request.")
        return CopyRequest(direction, parts, body.get("format").asInt, size, sha, id)
    }

    fun encode(status: CopyStatus) = JsonObject().apply {
        addProperty("version", RENDERER_PROTOCOL_VERSION)
        addProperty("id", status.id)
        addProperty("state", status.state.key)
        addProperty("size", status.size)
        addProperty("sha256", status.sha256)
        addProperty("received", status.received)
        status.error?.let { addProperty("problem", it) }
        status.result?.let { add("result", encode(it)) }
    }

    fun status(value: JsonObject): CopyStatus = CopyStatus(value.text("id", 64), CopyState.of(value.text("state", 16)), value.long("size").coerceAtLeast(0),
        value.get("sha256")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(64), value.long("received").coerceAtLeast(0),
        value.get("problem")?.takeUnless { it.isJsonNull }?.asString?.take(64), value.getAsJsonObject("result")?.let(::result))

    private fun counts(parts: Map<CopyPart, Int>) = JsonObject().apply { parts.forEach { (part, count) -> addProperty(part.key, count) } }

    // a part this version doesn't know can't be agreed to, so asking for it fails instead of being passed over
    private fun counts(value: JsonObject): Map<CopyPart, Int> = value.entrySet().associate { (key, count) ->
        (CopyPart.of(key) ?: throw RendererException("copy_newer", "Update Aurora on that device.", 409)) to count.asInt.coerceAtLeast(0)
    }

    private fun encode(result: CopyResult) = JsonObject().apply {
        add("added", counts(result.added))
        add("same", counts(result.same))
        addProperty("grownPlaylists", result.grownPlaylists)
        addProperty("grownSongs", result.grownSongs)
        addProperty("cutSongs", result.cutSongs)
        addProperty("renewedSmart", result.renewedSmart)
        addProperty("playsLeftOut", result.playsLeftOut)
        addProperty("playsWithoutFile", result.playsWithoutFile)
        addProperty("detailsHidden", result.detailsHidden)
        addProperty("presetsLeftOut", result.presetsLeftOut)
        addProperty("unmatchedCount", result.unmatchedCount)
        add("unmatched", RendererJson.gson.toJsonTree(result.unmatched.take(CopyResult.MAX_UNMATCHED).map { UnmatchedSong(it.title.take(200), it.artist.take(200)) }))
    }

    private fun result(value: JsonObject): CopyResult {
        fun number(name: String) = value.get(name)?.takeUnless { it.isJsonNull }?.asInt?.coerceAtLeast(0) ?: 0
        fun parts(name: String) = value.getAsJsonObject(name)?.entrySet().orEmpty().mapNotNull { (key, count) -> CopyPart.of(key)?.let { it to count.asInt.coerceAtLeast(0) } }.toMap()
        val unmatched = value.getAsJsonArray("unmatched")?.take(CopyResult.MAX_UNMATCHED).orEmpty().map { song ->
            song.asJsonObject.let { UnmatchedSong(it.get("title")?.asString.orEmpty().take(200), it.get("artist")?.asString.orEmpty().take(200)) }
        }
        return CopyResult(parts("added"), parts("same"), number("grownPlaylists"), number("grownSongs"), number("cutSongs"), number("renewedSmart"), number("playsLeftOut"), number("playsWithoutFile"),
            value.get("detailsHidden")?.asBoolean == true, number("presetsLeftOut"), unmatched, number("unmatchedCount"))
    }
}
