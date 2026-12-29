package com.aurora.music.playback.network.endpoint

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

data class ControllerTrust(val controller: PairedController, val tokenHash: String)

class RendererPairing(
    initial: List<ControllerTrust> = emptyList(),
    private val now: () -> Long = System::currentTimeMillis,
    private val persist: (List<ControllerTrust>) -> Unit = {},
) {
    private val random = SecureRandom()
    private val trust = initial.take(8).toMutableList()
    private var window: PairingWindow? = null
    private var failures = 0

    @Synchronized
    fun begin(): PairingWindow {
        failures = 0
        return PairingWindow(random.nextInt(1_000_000).toString().padStart(6, '0'), now() + 120_000)
            .also { window = it }
    }

    @Synchronized
    fun cancel() { window = null }

    @Synchronized
    fun current(): PairingWindow? {
        if (window?.expiresAtMs?.let { now() >= it } == true) window = null
        return window
    }

    @Synchronized
    fun pair(name: String, code: String): Pair<PairedController, String> {
        val current = window
        if (current == null || now() >= current.expiresAtMs || failures >= 5) {
            window = null
            throw RendererException("pairing_closed", "Open a new pairing code on the renderer.", 403)
        }
        if (!MessageDigest.isEqual(code.toByteArray(), current.code.toByteArray())) {
            failures++
            if (failures >= 5) window = null
            throw RendererException("invalid_code", "The pairing code is incorrect.", 403)
        }
        if (trust.size >= 8) throw RendererException("client_limit", "Remove a paired controller first.", 409)
        val safeName = name.trim().take(64).filterNot(Char::isISOControl)
        if (safeName.isBlank()) throw RendererException("invalid_name", "Enter a controller name.")
        val token = newToken(random)
        val controller = PairedController(UUID.randomUUID().toString(), safeName, now())
        replace(trust + ControllerTrust(controller, hash(token)))
        window = null
        return controller to token
    }

    @Synchronized
    fun authenticate(token: String): PairedController? {
        if (token.length != 43) return null
        val digest = hash(token).toByteArray()
        return trust.firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), digest) }?.controller
    }

    @Synchronized
    fun revoke(id: String) = replace(trust.filterNot { it.controller.id == id })

    // false when nobody is paired under this [id]
    @Synchronized
    fun trust(id: String, device: String?): Boolean {
        if (trust.none { it.controller.id == id }) return false
        replace(trust.map { if (it.controller.id == id) it.copy(controller = it.controller.copy(trusted = true, device = device ?: it.controller.device)) else it })
        return true
    }

    // whoever this is has to ask again, but stays paired
    @Synchronized
    fun distrust(which: (PairedController) -> Boolean) {
        if (trust.none { it.controller.trusted && which(it.controller) }) return
        replace(trust.map { if (which(it.controller)) it.copy(controller = it.controller.copy(trusted = false)) else it })
    }

    fun hasRoomFor(device: String): Boolean = clients().count { it.device != device } < 8

    // pairs a trusted [device] without a code, in place of what it had before
    @Synchronized
    fun admit(name: String, device: String, token: String): PairedController {
        val others = trust.filterNot { it.controller.device == device }
        if (others.size >= 8) throw RendererException("client_limit", "Remove a paired controller first.", 409)
        val controller = PairedController(UUID.randomUUID().toString(), name, now(), trusted = true, device = device)
        replace(others + ControllerTrust(controller, hash(token)))
        return controller
    }

    private fun replace(updated: List<ControllerTrust>) {
        persist(updated)
        trust.clear()
        trust.addAll(updated)
    }

    @Synchronized
    fun clients(): List<PairedController> = trust.map { it.controller }

    companion object {
        fun newToken(random: SecureRandom = SecureRandom()): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

        fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
