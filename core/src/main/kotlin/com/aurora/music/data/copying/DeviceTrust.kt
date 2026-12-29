package com.aurora.music.data.copying

import com.aurora.music.playback.network.endpoint.ControllerTrust
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.PairedController
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.playback.network.endpoint.RendererException
import com.aurora.music.playback.network.endpoint.RendererPairing
import com.aurora.music.playback.network.endpoint.TrustHost
import com.aurora.music.playback.network.endpoint.TrustOffer
import com.aurora.music.playback.network.endpoint.TrustStatus
import kotlinx.coroutines.CancellationException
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
import java.util.UUID

// where an app keeps who it is paired with, in both directions
interface Pairings {
    fun controllers(): List<ControllerTrust>
    fun saveControllers(controllers: List<ControllerTrust>)
    fun renderers(): List<PairedRenderer>
    fun saveRenderer(renderer: PairedRenderer)
}

data class TrustQuestion(val id: String, val device: String)

// what this device asked another one for, with a code the page has words for when it failed
data class TrustRun(val device: String, val waiting: Boolean = false, val error: String? = null)

// two paired devices that both agreed once copy without a question, whichever starts; either one can end it alone
class DeviceTrust(
    private val pairings: Pairings,
    private val scope: CoroutineScope,
    private val name: () -> String,
    private val times: CopyTimes = CopyTimes(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : TrustHost {
    private class Visit(val controller: PairedController, val id: String, val offer: TrustOffer?, val since: Long) {
        var heard = since
        var state = CopyState.WAITING
        var known: String? = null
    }

    private val lock = Any()
    private var visit: Visit? = null
    private val refused = HashMap<String, Long>()
    @Volatile private var server: EndpointServer? = null
    private var job: Job? = null
    private val _asked = MutableStateFlow<TrustQuestion?>(null)
    private val _run = MutableStateFlow<TrustRun?>(null)
    private val _changes = MutableStateFlow(0)

    // the question to put on screen here
    val asked: StateFlow<TrustQuestion?> = _asked.asStateFlow()
    val run: StateFlow<TrustRun?> = _run.asStateFlow()
    // counts up whenever who is trusted or paired changed in here
    val changes: StateFlow<Int> = _changes.asStateFlow()

    // the running server has its own list, which would overwrite what is saved beside it
    private fun <T> controllers(change: (RendererPairing) -> T): T = synchronized(pairings) {
        val running = server
        if (running != null) running.pairings(change) else change(RendererPairing(pairings.controllers(), persist = pairings::saveControllers))
    }

    private fun changed() = _changes.update { it + 1 }

    // also the ones this device can't reach itself
    fun trusted(): List<PairedController> = controllers { it.clients() }.filter { it.trusted }

    internal fun started(by: EndpointServer) { server = by }

    internal fun stopped(by: EndpointServer) {
        if (server === by) server = null
        drop { true }
    }

    internal fun revoked(controllerId: String) = drop { it.controller.id == controllerId }

    private fun drop(which: (Visit) -> Boolean) { synchronized(lock) { visit?.takeIf(which)?.let { close(it, CopyState.CANCELLED) } } }

    private fun close(v: Visit, state: CopyState) {
        if (v.state != CopyState.WAITING) return
        v.state = state
        _asked.value = null
    }

    override fun ask(controller: PairedController, id: String, offer: TrustOffer?): TrustStatus = synchronized(lock) {
        visit?.takeIf { it.id == id && it.controller.id == controller.id }?.let { return status(it) }
        refused[controller.id]?.let { if (clock() - it < times.refusedMs) throw RendererException("copy_declined", "That device said no.", 403) }
        if (visit?.state == CopyState.WAITING) throw RendererException("copy_busy", "That device is busy with another question.", 409)
        val next = Visit(controller, id, offer, clock())
        visit = next
        _asked.value = TrustQuestion(id, controller.name)
        scope.launch(Dispatchers.IO) { watch(next) }
        status(next)
    }

    override fun status(controller: PairedController, id: String): TrustStatus {
        val started = clock()
        // held back until there is something to tell
        while (true) {
            synchronized(lock) { find(controller, id).let { if (it.state != CopyState.WAITING || clock() - started >= HOLD_MS) return status(it) } }
            Thread.sleep(100)
        }
    }

    override fun settled(controller: PairedController, id: String, client: String?): TrustStatus {
        val v = synchronized(lock) {
            find(controller, id).also {
                if (it.state != CopyState.READY) throw RendererException("copy_not_allowed", "That device has not agreed.", 409)
                it.state = CopyState.DONE
            }
        }
        val offer = v.offer
        if (offer != null && client != null) scope.launch(Dispatchers.IO) { pairBack(controller, offer, client) }
        else pairings.renderers().firstOrNull { it.id == offer?.id && it.clientId == v.known }?.let { pairings.saveRenderer(it.copy(trusted = true)); changed() }
        return status(v)
    }

    override fun cancel(controller: PairedController, id: String): TrustStatus =
        synchronized(lock) { find(controller, id).let { close(it, CopyState.CANCELLED); status(it) } }

    override fun end(controller: PairedController) = forget(setOf(controller.id), controller.device)

    // the answer of the person here
    fun answer(id: String, allow: Boolean) {
        synchronized(lock) {
            val v = visit?.takeIf { it.id == id && it.state == CopyState.WAITING } ?: return
            if (!allow) { refused[v.controller.id] = clock(); return close(v, CopyState.DECLINED) }
            if (!controllers { it.trust(v.controller.id, v.offer?.id) }) return close(v, CopyState.CANCELLED)
            v.known = v.offer?.let { from -> pairings.renderers().firstOrNull { it.id == from.id && it.fingerprint == from.fingerprint }?.clientId }
            close(v, CopyState.READY)
        }
        changed()
    }

    private fun find(controller: PairedController, id: String): Visit {
        val v = visit?.takeIf { it.id == id && it.controller.id == controller.id } ?: throw RendererException("copy_gone", "That request has ended.", 404)
        v.heard = clock()
        return v
    }

    private fun status(v: Visit) = TrustStatus(v.id, v.state, v.known)

    private suspend fun watch(v: Visit) {
        while (true) {
            delay(times.checkMs)
            synchronized(lock) {
                if (v.state != CopyState.WAITING) return
                if (clock() - v.heard > times.silentMs) close(v, CopyState.CANCELLED)
                else if (clock() - v.since > times.answerMs) close(v, CopyState.EXPIRED)
            }
        }
    }

    // an offer can name any device, so it only counts once that very device takes the token
    private suspend fun pairBack(controller: PairedController, offer: TrustOffer, client: String) {
        for (address in offer.addresses) {
            val peer = PairedRenderer(offer.id, offer.name.ifBlank { controller.name }, address, offer.fingerprint, client, offer.token,
                offer.addresses - address, trusted = true)
            try {
                RendererClient(peer).use { it.statusCancellable() }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { continue }
            pairings.saveRenderer(peer)
            return changed()
        }
    }

    // asks [peer] to copy without a question from now on, in both directions
    @Synchronized
    fun ask(peer: PairedRenderer) {
        if (_run.value?.waiting == true) return
        _run.value = TrustRun(peer.id, waiting = true)
        job = scope.launch(Dispatchers.IO) {
            var reached = false
            try {
                connected(peer, "copyTrust") { client -> reached = true; agree(client, peer) }
                _run.value = null
            } catch (e: CancellationException) {
                _run.value = null
                throw e
            } catch (e: Throwable) {
                _run.value = TrustRun(peer.id, error = when (e) {
                    is RendererException -> copyCode(e, reached)
                    is CopyException -> e.code
                    else -> CopyException.FAILED
                })
            }
        }
    }

    fun cancel() { job?.cancel() }
    fun dismiss() { if (_run.value?.waiting == false) _run.value = null }

    private suspend fun agree(client: RendererClient, peer: PairedRenderer) {
        val id = UUID.randomUUID().toString()
        val offer = offer(peer)
        var over = false
        try {
            var status = client.trustAsk(id, offer)
            while (status.state == CopyState.WAITING) status = steady(RETRY_MS) { client.trustStatus(id) }
            if (status.state != CopyState.READY) {
                over = true
                throw CopyException(when (status.state) {
                    CopyState.DECLINED -> "copy_declined"
                    CopyState.EXPIRED -> "copy_expired"
                    else -> "copy_stopped_there"
                })
            }
            withContext(NonCancellable) {
                val known = status.known
                val paired = known != null && controllers { it.trust(known, peer.id) }
                val fresh = offer?.takeUnless { paired }?.let { mine -> controllers { it.admit(peer.name, peer.id, mine.token) }.id }
                pairings.saveRenderer(peer.copy(trusted = true))
                over = true
                changed()
                // without this the other one only can't start a copy itself yet
                runCatching { steady(RETRY_MS) { client.trustSettled(id, fresh) } }
            }
        } finally {
            if (!over) withContext(NonCancellable) { withTimeoutOrNull(5_000) { runCatching { client.trustAction(id, "cancel") } } }
        }
    }

    // nothing to offer while nobody can reach this device
    private fun offer(peer: PairedRenderer): TrustOffer? {
        val running = server ?: return null
        val own = running.endpointAddress ?: return null
        if (!controllers { it.hasRoomFor(peer.id) }) return null
        return TrustOffer(own.fingerprint.take(32), name(), own.fingerprint, running.addresses().take(8), RendererPairing.newToken())
    }

    // ends it here at once, and on [peer] too when it can be reached
    fun end(peer: PairedRenderer) {
        scope.launch(Dispatchers.IO) {
            forget(emptySet(), peer.id)
            try { connected(peer, "copyTrust") { it.trustAction(UUID.randomUUID().toString(), "end") } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    // the same for a paired device by its [id] here, which this one may not be able to reach
    fun end(id: String) {
        scope.launch(Dispatchers.IO) {
            val device = trusted().firstOrNull { it.id == id }?.device
            forget(setOf(id), device)
            pairings.renderers().firstOrNull { it.id == device }?.let(::end)
        }
    }

    // the pairing with that device is gone here, and with it the right to copy unasked
    fun forgotten(device: String) {
        scope.launch(Dispatchers.IO) { controllers { all -> all.distrust { it.device == device } }; changed() }
    }

    internal fun asksAgain(peer: PairedRenderer) {
        pairings.renderers().firstOrNull { it.id == peer.id && it.trusted }?.let { pairings.saveRenderer(it.copy(trusted = false)); changed() }
    }

    private fun forget(ids: Set<String>, device: String?) {
        controllers { all -> all.distrust { it.id in ids || device != null && it.device == device } }
        pairings.renderers().firstOrNull { it.id == device && it.trusted }?.let { pairings.saveRenderer(it.copy(trusted = false)) }
        changed()
    }

    private companion object {
        const val HOLD_MS = 15_000L
        const val RETRY_MS = 1_500L
    }
}
