package com.aurora.music.data.copying

import com.aurora.music.playback.network.endpoint.CopyDirection
import com.aurora.music.playback.network.endpoint.CopyHost
import com.aurora.music.playback.network.endpoint.CopyJson
import com.aurora.music.playback.network.endpoint.CopyRequest
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.CopyStatus
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.PairedController
import com.aurora.music.playback.network.endpoint.RendererException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/** A copy another device asked for, as the person in front of this one gets to see it. */
data class HostedCopy(
    val id: String,
    val device: String,
    val direction: CopyDirection,
    val parts: Map<CopyPart, Int>,
    val state: CopyState,
    val progress: Float? = null,
    val result: CopyResult? = null,
    val error: String? = null,
    // the only playlist a sync is about
    val only: OnePlaylist? = null,
    // false for a trusted device, which needs no answer and gets no dialog
    val asked: Boolean = true,
)

/** One copy at a time per app, whichever side asked for it. */
class CopyTurn { internal val taken = AtomicBoolean(false) }

class CopyTimes(val answerMs: Long = 120_000, val silentMs: Long = 60_000, val refusedMs: Long = 30_000, val checkMs: Long = 1_000)

/**
 * The side that is asked. A paired device can only ask: nothing is read or changed before somebody here agrees, and that
 * holds for this one copy and these parts.
 */
class CopyDesk(
    private val stores: () -> CopyStores,
    private val folder: File,
    private val scope: CoroutineScope,
    private val name: () -> String,
    private val turn: CopyTurn = CopyTurn(),
    private val times: CopyTimes = CopyTimes(),
    private val limits: CopyLimits = CopyLimits(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    override val trust: DeviceTrust? = null,
) : CopyHost {
    private inner class Visit(val controller: PairedController, val request: CopyRequest) {
        val id: String = request.id
        val trusted = controller.trusted
        val file = File(folder, "host-$id.aurora-copy")
        val since = clock()
        var heard = clock()
        var state = CopyState.WAITING
        var size = request.size
        var sha256 = request.sha256
        // of the file, sent or received
        var moved = 0L
        var result: CopyResult? = null
        var error: String? = null
        var work: Job? = null
        var watch: Job? = null
        var parts = request.parts
    }

    private val lock = Any()
    private var visit: Visit? = null
    private val refused = HashMap<String, Long>()
    private val _shown = MutableStateFlow<HostedCopy?>(null)

    /** What to ask or show here, null when there is nothing. */
    val shown: StateFlow<HostedCopy?> = _shown.asStateFlow()

    override fun begin(controller: PairedController, request: CopyRequest): CopyStatus {
        if (request.format > COPY_FORMAT) throw RendererException("copy_newer", "Update Aurora on that device.", 409)
        if (request.format < 1) throw RendererException("invalid_request", "Invalid copy request.")
        if (request.size > limits.fileBytes) throw RendererException(CopyException.TOO_LARGE, "Too much to copy at once.", 413)
        folder.mkdirs()
        if (folder.usableSpace < request.size + SPARE_BYTES) throw RendererException(CopyException.STORAGE_FULL, "Not enough storage on that device.", 507)
        return synchronized(lock) {
            visit?.takeIf { it.id == request.id && it.controller.id == controller.id }?.let { return status(it) }
            refused[controller.id]?.let { if (!controller.trusted && clock() - it < times.refusedMs) throw RendererException("copy_declined", "That device said no.", 403) }
            if (visit?.state?.over == false || !turn.taken.compareAndSet(false, true)) throw RendererException("copy_busy", "That device is busy with another copy.", 409)
            val next = Visit(controller, request)
            visit = next
            next.watch = scope.launch(Dispatchers.IO) { watch(next) }
            // both sides said once that this one needs no question
            if (next.trusted) agreed(next) else show(next)
            status(next)
        }
    }

    override fun status(controller: PairedController, id: String): CopyStatus {
        val started = clock()
        val before = synchronized(lock) { find(controller, id).state }
        // the answer waits for something to tell, so nobody has to ask all the time
        while (true) {
            synchronized(lock) {
                val v = find(controller, id)
                if (v.state != before || v.state.over || v.state == CopyState.READY || clock() - started >= HOLD_MS) return status(v)
            }
            Thread.sleep(100)
        }
    }

    override fun receive(controller: PairedController, id: String, offset: Long, bytes: ByteArray): CopyStatus = synchronized(lock) {
        val v = find(controller, id)
        if (v.request.direction == CopyDirection.FETCH || v.state != CopyState.READY) throw RendererException("copy_not_allowed", "That device has not agreed.", 409)
        // sent again after an answer that got lost
        if (offset != v.moved) return status(v)
        if (v.moved + bytes.size > v.size) throw RendererException("invalid_request", "More than was announced.")
        try {
            RandomAccessFile(v.file, "rw").use { it.seek(offset); it.write(bytes) }
        } catch (e: Exception) {
            fail(v, CopyException.STORAGE_FULL.takeIf { folder.usableSpace < SPARE_BYTES } ?: copyProblem(e, folder))
            return status(v)
        }
        v.moved += bytes.size
        show(v)
        status(v)
    }

    override fun read(controller: PairedController, id: String, offset: Long): ByteArray = synchronized(lock) {
        val v = find(controller, id)
        if (v.state != CopyState.RETURNING && (v.request.direction != CopyDirection.FETCH || v.state != CopyState.READY)) throw RendererException("copy_not_allowed", "That device has not agreed.", 409)
        if (offset !in 0 until v.size) throw RendererException("invalid_request", "Invalid copy request.")
        val bytes = ByteArray(minOf(CopyJson.CHUNK.toLong(), v.size - offset).toInt())
        RandomAccessFile(v.file, "r").use { it.seek(offset); it.readFully(bytes) }
        v.moved = maxOf(v.moved, offset + bytes.size)
        show(v)
        bytes
    }

    override fun finish(controller: PairedController, id: String): CopyStatus = synchronized(lock) {
        val v = find(controller, id)
        if (v.state == CopyState.READY) {
            if (v.moved != v.size) throw RendererException("invalid_request", "The copy is not complete.")
            if (v.request.direction == CopyDirection.FETCH) end(v, CopyState.DONE)
            else { v.state = CopyState.MERGING; show(v); v.work = scope.launch(Dispatchers.IO) { merge(v) } }
        } else if (v.state == CopyState.RETURNING) end(v, CopyState.DONE)
        status(v)
    }

    override fun cancel(controller: PairedController, id: String): CopyStatus = synchronized(lock) { find(controller, id).let { stop(it); status(it) } }

    override fun revoked(controllerId: String) {
        synchronized(lock) { visit?.takeIf { it.controller.id == controllerId }?.let(::stop) }
        trust?.revoked(controllerId)
    }

    override fun started(server: EndpointServer) { trust?.started(server) }

    override fun stopped(server: EndpointServer) {
        synchronized(lock) { visit?.let(::stop) }
        trust?.stopped(server)
    }

    /** The answer of the person here. */
    fun answer(id: String, allow: Boolean) {
        synchronized(lock) {
            val v = visit?.takeIf { it.id == id && it.state == CopyState.WAITING } ?: return
            if (!allow) {
                refused[v.controller.id] = clock()
                end(v, CopyState.DECLINED)
                _shown.value = null
                return
            }
            agreed(v)
        }
    }

    private fun agreed(v: Visit) {
        v.heard = clock()
        v.state = if (v.request.direction == CopyDirection.FETCH) CopyState.PREPARING else CopyState.READY
        show(v)
        if (v.state == CopyState.PREPARING) v.work = scope.launch(Dispatchers.IO) { prepare(v) }
    }

    /** Stopped here. What is being added already is finished. */
    fun cancel(id: String) { synchronized(lock) { visit?.takeIf { it.id == id }?.let(::stop) } }

    fun dismiss() { synchronized(lock) { if (visit?.state?.over != false) _shown.value = null } }

    private fun find(controller: PairedController, id: String): Visit {
        val v = visit?.takeIf { it.id == id && it.controller.id == controller.id } ?: throw RendererException("copy_gone", "That copy has ended.", 404)
        v.heard = clock()
        return v
    }

    private fun status(v: Visit) = CopyStatus(v.id, v.state, v.size, v.sha256, v.moved, v.error, v.result)

    private fun show(v: Visit) {
        _shown.value = HostedCopy(v.id, v.controller.name, v.request.direction, v.parts, v.state,
            if (v.state == CopyState.READY && v.size > 0) (v.moved.toFloat() / v.size).coerceIn(0f, 1f) else null, v.result, v.error, v.request.only, asked = !v.trusted)
    }

    private fun stop(v: Visit) {
        if (v.state.over || v.state == CopyState.MERGING) return
        // this side is done, and what the other one still does is up to it
        if (v.state == CopyState.RETURNING) return end(v, CopyState.DONE)
        val asked = v.state == CopyState.WAITING
        end(v, CopyState.CANCELLED)
        // a question nobody waits for any more
        if (asked) _shown.value = null
    }

    private fun fail(v: Visit, code: String) { v.error = code; end(v, CopyState.FAILED) }

    private fun end(v: Visit, state: CopyState) {
        if (v.state.over) return
        v.state = state
        v.work?.cancel()
        v.watch?.cancel()
        v.file.delete()
        turn.taken.set(false)
        show(v)
    }

    private suspend fun prepare(v: Visit) {
        try {
            val counts = stores().counts().filterKeys { it in v.request.parts }
            synchronized(lock) { v.parts = counts; if (!v.state.over) show(v) }
            val written = stores().write(v.request.parts.keys, v.file, name())
            synchronized(lock) {
                if (v.state != CopyState.PREPARING) { v.file.delete(); return }
                if (written.size > limits.fileBytes) return fail(v, CopyException.TOO_LARGE)
                v.size = written.size; v.sha256 = written.sha256; v.state = CopyState.READY; v.heard = clock()
                show(v)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Throwable) { synchronized(lock) { fail(v, copyProblem(e, folder)) } }
    }

    private suspend fun merge(v: Visit) {
        try {
            if (CopyReader.sha256(v.file) != v.sha256) throw CopyException(CopyException.BAD_DATA)
            val copy = CopyReader.read(v.file, v.request.parts.keys, limits).let { all -> v.request.only?.let { all.only(it.id) } ?: all }
            // it is in memory now, and a full disk can use the room
            v.file.delete()
            val result = stores().merge(copy)
            // nothing goes back when the same playlist was already here under an id of its own
            val back = v.request.only?.takeIf { stores().playlist(it.id) != null }?.let { stores().write(v.request.parts.keys, v.file, name(), it.id) }
            synchronized(lock) {
                v.result = result
                if (back == null) return end(v, CopyState.DONE)
                v.size = back.size; v.sha256 = back.sha256; v.moved = 0; v.heard = clock()
                v.state = CopyState.RETURNING
                show(v)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Throwable) { synchronized(lock) { fail(v, copyProblem(e, folder)) } }
    }

    private suspend fun watch(v: Visit) {
        while (true) {
            delay(times.checkMs)
            synchronized(lock) {
                val silent = clock() - v.heard > times.silentMs
                when (v.state) {
                    CopyState.WAITING -> if (silent) return stop(v) else if (clock() - v.since > times.answerMs) {
                        end(v, CopyState.EXPIRED)
                        _shown.value = null
                        return
                    }
                    CopyState.PREPARING, CopyState.READY -> if (silent) return fail(v, CONNECTION_LOST)
                    CopyState.RETURNING -> if (silent) return end(v, CopyState.DONE)
                    else -> if (v.state.over) return
                }
            }
        }
    }

    companion object {
        const val CONNECTION_LOST = "copy_connection_lost"
        private const val SPARE_BYTES = 32L shl 20
        private const val HOLD_MS = 15_000L
    }
}
