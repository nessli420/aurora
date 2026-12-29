package com.aurora.music.desktop.connect

import androidx.compose.runtime.staticCompositionLocalOf
import com.aurora.music.R
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.platform.HostPlatform
import com.aurora.music.desktop.platform.WebCredentials
import com.aurora.music.desktop.player.DesktopPlayer
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.endpoint.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.io.File

val LocalConnect = staticCompositionLocalOf<DesktopConnect?> { null }

data class ProbedDevice(val address: String, val fingerprint: String, val known: Boolean)

// hosts answer in generic english, so the problems a user can fix get local text that names the device
fun ConnectSession.problem(): String? {
    val message = error.value ?: return null
    return when (errorCode) {
        "not_available" -> appString(R.string.connect_error_unavailable, name)
        "connect_disabled" -> appString(R.string.connect_error_disabled, name)
        "unauthorized", "certificate_mismatch" -> appString(R.string.connect_error_unpaired, name)
        "renderer_unreachable" -> appString(R.string.connect_error_unreachable, name)
        else -> message
    }
}

data class DesktopConnectState(
    val enabled: Boolean = false,
    val address: EndpointAddress? = null,
    val addresses: List<String> = emptyList(),
    val pairing: PairingWindow? = null,
    val controllers: List<PairedController> = emptyList(),
    val paired: List<PairedRenderer> = emptyList(),
    val discovered: List<DiscoveredRenderer> = emptyList(),
    val scanning: Boolean = false,
    val controlling: PairedRenderer? = null,
    val probed: ProbedDevice? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

class DesktopConnect(private val container: DesktopContainer, private val local: DesktopPlayer) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val vault = WebCredentials(container.paths.local, "aurora-connect")
    private val trust = container.connectTrust
    private val mutable = MutableStateFlow(DesktopConnectState(paired = trust.renderers()))
    private val mutableActive = MutableStateFlow<PlayerController>(local)
    private var server: EndpointServer? = null
    private var serverJobs: List<Job> = emptyList()
    private var remote: RemotePlayerController? = null
    private var scanJob: Job? = null
    val state: StateFlow<DesktopConnectState> = mutable.asStateFlow()
    private val mutableMessages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: kotlinx.coroutines.flow.SharedFlow<String> = mutableMessages
    val active: StateFlow<PlayerController> = mutableActive.asStateFlow()
    val name = deviceName()

    init {
        scope.launch { container.desktopSettings.allowRemoteControl.collect { enable(it) } }
        scope.launch { container.deviceCopies.trust.changes.collect { val paired = withContext(Dispatchers.IO) { trust.renderers() }; mutable.update { it.copy(paired = paired) } } }
    }

    private suspend fun enable(on: Boolean) {
        if (on == (server != null)) return
        if (!on) {
            val old = server
            server = null
            serverJobs.forEach { it.cancel() }
            mutable.update { it.copy(enabled = false, address = null, addresses = emptyList(), pairing = null, controllers = emptyList()) }
            withContext(NonCancellable + Dispatchers.IO) { old?.stop() }
            return
        }
        val candidate = EndpointServer(name, { connectIdentity(vault) }, trust.controllers(), trust::saveControllers, MdnsAdvertiser(),
            { EndpointTls.localAddresses().firstOrNull() ?: "127.0.0.1" }, HostPlatform.name.lowercase(), connect = DesktopConnectHost(local, container),
            copy = container.deviceCopies.desk)
        try {
            val address = withContext(Dispatchers.IO) { candidate.start() }
            server = candidate
            mutable.update { it.copy(enabled = true, address = address, addresses = candidate.addresses(), error = null) }
            serverJobs = listOf(
                scope.launch { candidate.clients.collect { clients -> mutable.update { it.copy(controllers = clients) } } },
                scope.launch { candidate.pairing.collect { window -> mutable.update { it.copy(pairing = window) } } },
                scope.launch(Dispatchers.IO) {
                    candidate.followNetwork { address ->
                        val addresses = candidate.addresses()
                        withContext(Dispatchers.Main) { if (server === candidate) mutable.update { it.copy(address = address, addresses = addresses) } }
                    }
                },
            )
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            withContext(Dispatchers.IO) { candidate.stop() }
            mutable.update { it.copy(enabled = false, error = (e as? RendererException)?.message ?: "Remote control could not start on this network.") }
        }
    }

    fun setEnabled(on: Boolean) { scope.launch { container.desktopSettings.setAllowRemoteControl(on) } }
    fun beginPairing() { runCatching { server?.beginPairing() } }
    fun revokeController(id: String) { server?.revokeClient(id) }
    fun dismissError() = mutable.update { it.copy(error = null, probed = null) }
    fun command(command: ConnectCommand) { remote?.session?.post(command) }

    fun scan() {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            mutable.update { it.copy(scanning = true) }
            val own = server?.deviceId
            val found = discoverDevices().filter { it.id != own }
            mutable.update { it.copy(scanning = false, discovered = found.distinctBy { device -> device.id }, paired = trust.renderers()) }
            scope.launch { followMoved(found) }
        }
    }

    // the search only repeats what somebody announced, so a new address is saved once the paired device answers there
    private suspend fun followMoved(found: List<DiscoveredRenderer>) {
        trust.renderers().forEach { peer ->
            val moved = withContext(Dispatchers.IO) { ConnectPairing.moved(peer, found) } ?: return@forEach
            if (peer !in trust.renderers()) return@forEach
            trust.saveRenderer(moved)
            mutable.update { it.copy(paired = trust.renderers()) }
        }
    }

    // the certificate behind a device in the list, or null with the reason in the state
    suspend fun identify(found: DiscoveredRenderer): String? {
        mutable.update { it.copy(error = null) }
        return try { withContext(Dispatchers.IO) { ConnectPairing.identify(found) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { mutable.update { it.copy(error = (e as? RendererException)?.message ?: "Cannot reach that device.") }; null }
    }

    fun pairDiscovered(found: DiscoveredRenderer, confirmed: String, code: String, thenControl: Boolean = true) = pairing(thenControl) {
        trust.saveRenderer(ConnectPairing.pairDiscovered(found, confirmed, code, name))
        trust.renderers().firstOrNull { it.id == found.id }
    }

    fun probe(input: String) {
        scope.launch {
            mutable.update { it.copy(busy = true, error = null, probed = null) }
            try {
                val address = withContext(Dispatchers.IO) { ConnectPairing.probe(input) }
                val known = trust.renderers().firstOrNull { it.fingerprint == address.fingerprint }
                known?.let { trust.saveRenderer(ConnectPairing.withAddress(it, address.address)) }
                mutable.update { it.copy(probed = ProbedDevice(address.address, address.fingerprint, known != null), paired = trust.renderers()) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(error = (e as? RendererException)?.message ?: "Cannot reach that device.") } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    fun pairProbed(code: String) {
        val probed = mutable.value.probed ?: return
        mutable.update { it.copy(probed = null) }
        pairing {
            val paired = RendererClient(probed.address, probed.fingerprint).use { it.pair(name, code.trim()) }
            trust.saveRenderer(paired)
            paired
        }
    }

    private fun pairing(thenControl: Boolean = true, block: () -> PairedRenderer?) {
        scope.launch {
            mutable.update { it.copy(busy = true, error = null) }
            try {
                val paired = withContext(Dispatchers.IO) { block() }
                mutable.update { it.copy(paired = trust.renderers()) }
                if (thenControl) paired?.let(::control)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(error = (e as? RendererException)?.message ?: "Pairing failed. Check the code.") } }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    fun forget(id: String) {
        if (mutable.value.controlling?.id == id) control(null)
        container.deviceCopies.trust.forgotten(id)
        trust.forgetRenderer(id)
        mutable.update { it.copy(paired = trust.renderers()) }
    }

    fun control(peer: PairedRenderer?) {
        scope.launch {
            val behaviour = container.settingsStore.connectSwitch.first()
            val old = remote
            if (peer?.id == old?.session?.peer?.id) return@launch
            if (peer == null) {
                old?.let { leave(it, behaviour == ConnectSwitch.MOVE) }
                return@launch
            }
            // its session stays open until the queue over there has moved on
            old?.close()
            val fresh = trust.renderers().firstOrNull { it.id == peer.id } ?: peer
            val session = ConnectSession(fresh, scope)
            val controller = RemotePlayerController(session, container.repository, scope, File(container.paths.cache, "connect-art")) { control(null) }
            val here = local.state.value
            val play = if (!here.hasTrack || here.queue.isEmpty()) null else {
                val from = (here.currentIndex - 100).coerceIn(0, (here.queue.size - 500).coerceAtLeast(0))
                val window = here.queue.subList(from, minOf(here.queue.size, from + 500))
                ConnectCommand.Play(window.map(ConnectTrack::of), (here.currentIndex - from).coerceIn(0, window.lastIndex),
                    (here.positionSec * 1000).toLong(), here.isPlaying)
            }
            if (behaviour != ConnectSwitch.KEEP && here.isPlaying) local.togglePlay()
            remote = controller
            mutableActive.value = controller
            mutable.update { it.copy(controlling = fresh, error = null) }
            scope.launch {
                session.lost.first { it }
                if (remote !== controller) return@launch
                val message = session.problem() ?: appString(R.string.connect_error_lost, session.name)
                control(null)
                mutable.update { it.copy(error = message) }
                mutableMessages.tryEmit(message)
            }
            // a queue the other device can't play comes straight back here instead of leaving both silent
            if (session.handOff(behaviour, play, old?.session) || remote !== controller) return@launch
            val message = session.problem() ?: appString(R.string.connect_error_lost, session.name)
            leave(controller, moveBack = false)
            if (here.isPlaying && !local.state.value.isPlaying) local.togglePlay()
            mutable.update { it.copy(error = message) }
            mutableMessages.tryEmit(message)
        }
    }

    private suspend fun leave(old: RemotePlayerController, moveBack: Boolean) {
        remote = null
        mutableActive.value = local
        mutable.update { it.copy(controlling = null) }
        val status = old.session.status.value
        if (moveBack && status != null && status.queue.isNotEmpty()) {
            val position = old.session.positionMs()
            // only the songs around the playing one are reported, but the queue they were taken from is still here
            val here = status.indexIn(local.state.value.queue.map { it.id })
            val found = if (here == null) container.repository.resolveConnectTracks(status.queue, status.index - status.offset) else ConnectSongs()
            val songs = found.songs
            if ((here != null || songs.isNotEmpty()) && remote == null) {
                if (here != null) local.goOnAt(here, position, old.session.resumesHere)
                else local.playFromConnect(songs, found.start ?: 0, if (found.start != null) position else 0, old.session.resumesHere)
                if (!old.session.lost.value) old.session.send(ConnectCommand.Playing(false))
            }
        }
        old.close(); old.session.close()
    }

    override fun close() {
        remote?.let { it.close(); it.session.close() }
        server?.stop()
        scope.cancel()
    }
}
