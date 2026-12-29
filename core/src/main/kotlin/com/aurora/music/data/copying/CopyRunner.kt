package com.aurora.music.data.copying

import com.aurora.music.playback.network.endpoint.CopyDirection
import com.aurora.music.playback.network.endpoint.CopyJson
import com.aurora.music.playback.network.endpoint.CopyRequest
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.CopyStatus
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.playback.network.endpoint.RendererException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

enum class CopyStep(val over: Boolean = false) { PREPARING, ASKING, MOVING, CHECKING, REVIEW, MERGING, DONE(true), FAILED(true), CANCELLED(true) }

/** A copy this device asked for. */
data class CopyRun(
    val device: String,
    val direction: CopyDirection,
    val parts: Set<CopyPart>,
    val step: CopyStep = CopyStep.PREPARING,
    val progress: Float? = null,
    // what it would add here, to look at before it does
    val preview: CopyResult? = null,
    val result: CopyResult? = null,
    // a code the page has words for
    val error: String? = null,
    // the only playlist a sync is about
    val only: OnePlaylist? = null,
)

/** The side that asks. It needs no more than the pairing remote control uses; the other device decides about every copy. */
class CopyRunner(
    private val stores: () -> CopyStores,
    private val folder: File,
    private val scope: CoroutineScope,
    private val name: () -> String,
    private val turn: CopyTurn = CopyTurn(),
    private val limits: CopyLimits = CopyLimits(),
    private val retryMs: Long = 1_500,
    // told about a trusted device that asks all the same
    private val distrusted: (PairedRenderer) -> Unit = {},
) {
    private val _run = MutableStateFlow<CopyRun?>(null)
    val run: StateFlow<CopyRun?> = _run.asStateFlow()
    private var job: Job? = null
    @Volatile private var agreed: CompletableDeferred<Boolean>? = null

    suspend fun counts(): Map<CopyPart, Int> = stores().counts()

    fun send(peer: PairedRenderer, parts: Set<CopyPart>) = start(peer, CopyDirection.SEND, parts)
    fun fetch(peer: PairedRenderer, parts: Set<CopyPart>) = start(peer, CopyDirection.FETCH, parts)

    // brings one playlist to the same songs on both devices, whichever of them changed it
    fun sync(peer: PairedRenderer, playlist: OnePlaylist) = start(peer, CopyDirection.SYNC, setOf(CopyPart.PLAYLISTS), playlist)

    // null for a playlist that aurora doesn't keep itself
    suspend fun playlist(id: String): OnePlaylist? = stores().playlist(id)

    /** Goes on after the look at what a fetched copy would change. */
    fun confirm() { agreed?.complete(true) }

    /** Stops it, also on the other device. What is being added already is finished. */
    fun cancel() { if (_run.value?.step != CopyStep.MERGING) job?.cancel() }

    /** Until the running one has cleaned up after itself. */
    suspend fun join() { job?.join() }

    fun dismiss() { if (_run.value?.step?.over == true) _run.value = null }

    @Synchronized
    private fun start(peer: PairedRenderer, direction: CopyDirection, parts: Set<CopyPart>, only: OnePlaylist? = null) {
        if (parts.isEmpty() || _run.value?.step?.over == false) return
        val before = job
        _run.value = CopyRun(peer.name, direction, parts, only = only)
        job = scope.launch(Dispatchers.IO) {
            val file = File(folder, "run-${UUID.randomUUID()}.aurora-copy")
            var mine = false
            try {
                // the last one may still be clearing up
                before?.join()
                mine = turn.taken.compareAndSet(false, true)
                if (!mine) throw CopyException("copy_busy_here")
                folder.mkdirs()
                connected(peer, if (only == null) "copy" else "copySync") { client ->
                    if (direction == CopyDirection.FETCH) fetch(client, peer, parts, file) else send(client, peer, parts, file, only)
                }
            } catch (e: CancellationException) {
                // a sync that was called off has nobody left to tell
                if (only != null) _run.value = null else step { it.copy(step = CopyStep.CANCELLED, progress = null) }
                throw e
            } catch (e: Throwable) {
                step { it.copy(step = CopyStep.FAILED, progress = null, error = if (e is RendererException) copyCode(e, reached = _run.value?.step != CopyStep.PREPARING) else copyProblem(e, folder)) }
            } finally {
                agreed = null
                file.delete()
                if (mine) turn.taken.set(false)
            }
        }
    }

    private fun step(change: (CopyRun) -> CopyRun) = _run.update { it?.let(change) }

    private suspend fun <T> steady(ask: suspend () -> T): T = steady(retryMs, ask)

    private fun checked(status: CopyStatus): CopyStatus = when (status.state) {
        CopyState.DECLINED -> throw CopyException("copy_declined")
        CopyState.EXPIRED -> throw CopyException("copy_expired")
        CopyState.CANCELLED -> throw CopyException("copy_stopped_there")
        CopyState.FAILED -> throw CopyException(when (status.error) {
            CopyException.STORAGE_FULL -> "copy_storage_full_there"
            CopyException.NEWER -> "copy_too_old"
            CopyException.TOO_LARGE, CopyException.BAD_DATA, CopyDesk.CONNECTION_LOST -> status.error
            else -> "copy_failed_there"
        })
        else -> status
    }

    private suspend fun until(client: RendererClient, first: CopyStatus, done: (CopyState) -> Boolean): CopyStatus {
        var status = checked(first)
        while (!done(status.state)) status = checked(steady { client.copyStatus(status.id) })
        return status
    }

    // asks, waits for the other device to agree and lets it know when this one gives up
    private suspend fun agreedCopy(client: RendererClient, peer: PairedRenderer, request: CopyRequest, onAsked: () -> Unit = {}, block: suspend (CopyStatus) -> Unit) {
        step { it.copy(step = CopyStep.ASKING, progress = null) }
        var over = false
        try {
            val first = client.copyBegin(request)
            if (peer.trusted && first.state == CopyState.WAITING) { distrusted(peer); onAsked() }
            block(until(client, first) { it == CopyState.READY })
            over = true
        } finally {
            if (!over) withContext(NonCancellable) { withTimeoutOrNull(5_000) { runCatching { client.copyAction(request.id, "cancel") } } }
        }
    }

    private suspend fun send(client: RendererClient, peer: PairedRenderer, parts: Set<CopyPart>, file: File, only: OnePlaylist?) {
        val counts = if (only != null) mapOf(CopyPart.PLAYLISTS to 1) else stores().counts().filterKeys { it in parts }
        val written = stores().write(parts, file, name(), only?.id) { p -> step { it.copy(progress = p) } }
        if (written.size > limits.fileBytes) throw CopyException(CopyException.TOO_LARGE)
        val direction = if (only == null) CopyDirection.SEND else CopyDirection.SYNC
        agreedCopy(client, peer, CopyRequest(direction, counts, COPY_FORMAT, written.size, written.sha256, only = only)) { ready ->
            step { it.copy(step = CopyStep.MOVING, progress = 0f) }
            var at = ready.received
            RandomAccessFile(file, "r").use { source ->
                while (at < written.size) {
                    val bytes = ByteArray(minOf(CopyJson.CHUNK.toLong(), written.size - at).toInt())
                    source.seek(at)
                    source.readFully(bytes)
                    at = checked(steady { client.copySend(ready.id, at, bytes) }).received.coerceAtMost(written.size)
                    step { it.copy(progress = at.toFloat() / written.size) }
                }
            }
            step { it.copy(step = CopyStep.MERGING, progress = null) }
            val done = until(client, steady { client.copyAction(ready.id, "finish") }) { it == CopyState.DONE || it == CopyState.RETURNING }
            if (only != null && done.state == CopyState.RETURNING) {
                file.delete()
                receive(client, done, file)
                val back = CopyReader.read(file, parts, limits).only(only.id)
                file.delete()
                withContext(NonCancellable) { stores().merge(back) }
            }
            step { it.copy(step = CopyStep.DONE, progress = null, result = done.result ?: CopyResult()) }
        }
    }

    private suspend fun receive(client: RendererClient, ready: CopyStatus, file: File) {
        if (ready.size !in 1..limits.fileBytes) throw CopyException(CopyException.TOO_LARGE)
        if (folder.usableSpace < ready.size + SPARE_BYTES) throw CopyException(CopyException.STORAGE_FULL)
        RandomAccessFile(file, "rw").use { target ->
            var at = 0L
            while (at < ready.size) {
                val bytes = steady { client.copyRead(ready.id, at) }
                if (bytes.isEmpty() || at + bytes.size > ready.size) throw CopyException(CopyException.BAD_DATA)
                target.write(bytes)
                at += bytes.size
                step { it.copy(progress = at.toFloat() / ready.size) }
            }
        }
        if (CopyReader.sha256(file) != ready.sha256) throw CopyException(CopyException.BAD_DATA)
        // it has everything; the rest happens here
        runCatching { client.copyAction(ready.id, "finish") }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun fetch(client: RendererClient, peer: PairedRenderer, parts: Set<CopyPart>, file: File) {
        var trusted = peer.trusted
        agreedCopy(client, peer, CopyRequest(CopyDirection.FETCH, parts.associateWith { 0 }, COPY_FORMAT), onAsked = { trusted = false }) { ready ->
            step { it.copy(step = CopyStep.MOVING, progress = 0f) }
            receive(client, ready, file)
        }
        step { it.copy(step = CopyStep.CHECKING, progress = null) }
        val copy = CopyReader.read(file, parts, limits)
        file.delete()
        val preview = stores().preview(copy)
        // nothing to change is nothing to ask about
        if (preview.changesNothing) return step { it.copy(step = CopyStep.DONE, result = preview) }
        if (!trusted) {
            val answer = CompletableDeferred<Boolean>()
            agreed = answer
            step { it.copy(step = CopyStep.REVIEW, preview = preview) }
            answer.await()
        }
        step { it.copy(step = CopyStep.MERGING) }
        withContext(NonCancellable) {
            val result = stores().merge(copy)
            step { it.copy(step = CopyStep.DONE, result = result) }
        }
    }

    private companion object { const val SPARE_BYTES = 32L shl 20 }
}

internal fun copyCode(e: RendererException, reached: Boolean) = when (e.code) {
    "unauthorized", "certificate_mismatch" -> "copy_not_paired"
    "renderer_unreachable", "renderer_offline" -> if (reached) CopyDesk.CONNECTION_LOST else "copy_unreachable"
    "not_found", "unsupported_version" -> "copy_too_old"
    "copy_gone" -> "copy_stopped_there"
    "copy_newer" -> "copy_too_old"
    CopyException.STORAGE_FULL -> "copy_storage_full_there"
    else -> if (e.code.startsWith("copy_")) e.code else CopyException.FAILED
}

// goes to the address it was paired at, then the other ones it is known by; [able] is what it has to know about
internal suspend fun connected(peer: PairedRenderer, able: String, block: suspend (RendererClient) -> Unit) {
    var problem: RendererException? = null
    for (address in (listOf(peer.address) + peer.addresses).distinct()) {
        val client = RendererClient(peer.copy(address = address))
        try {
            val info = try { client.infoCancellable() } catch (e: RendererException) {
                // somebody else at an old address says nothing about the device itself
                if (problem == null || problem.code == "renderer_unreachable") problem = e
                if (e.code == "unauthorized") throw e
                continue
            }
            if (info.get(able)?.takeIf { it.isJsonPrimitive }?.asString in setOf(null, "0", "false")) throw RendererException("copy_too_old", "Update Aurora on that device.", 409)
            return block(client)
        } finally { client.close() }
    }
    throw problem ?: RendererException("renderer_unreachable", "Can't reach that device.", 503)
}

// short breaks of a wireless connection are nothing to give up for
internal suspend fun <T> steady(retryMs: Long, ask: suspend () -> T): T {
    repeat(3) { n ->
        try { return ask() } catch (e: RendererException) { if (e.code != "renderer_unreachable") throw e }
        delay(retryMs * (n + 1))
    }
    return ask()
}

/** Both sides of copying between devices, for one app. */
class DeviceCopies(stores: () -> CopyStores, private val folder: File, scope: CoroutineScope, pairings: Pairings, name: () -> String) {
    private val turn = CopyTurn()
    val trust = DeviceTrust(pairings, scope, name)
    val desk = CopyDesk(stores, folder, scope, name, turn, trust = trust)
    val runner = CopyRunner(stores, folder, scope, name, turn, distrusted = trust::asksAgain)

    init {
        // what a copy that was cut off by the end of the app left behind
        scope.launch(Dispatchers.IO) { val now = System.currentTimeMillis(); folder.listFiles()?.forEach { if (now - it.lastModified() > 3_600_000) it.delete() } }
    }
}
