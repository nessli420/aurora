package com.aurora.music.desktop.platform

import com.aurora.music.desktop.linux.SecretServiceStore
import com.aurora.music.desktop.mac.KeychainStore
import com.aurora.music.util.AppLog
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

interface SecretStore {
    fun read(): ByteArray?
    fun write(secret: ByteArray): Boolean
}

class CredentialVault(private val store: SecretStore, private val random: SecureRandom = SecureRandom()) {
    private var key: SecretKey? = null
    @Volatile private var failed = false

    // nothing can be sealed until the next start
    val unavailable: Boolean get() = failed

    @Synchronized
    fun seal(plain: ByteArray): ByteArray? {
        val key = key ?: load() ?: create() ?: return null
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv)) }
        return iv + cipher.doFinal(plain)
    }

    @Synchronized
    fun open(sealed: ByteArray): ByteArray? {
        if (sealed.size <= IV_BYTES) return null
        val key = key ?: load() ?: return null
        return runCatching {
            Cipher.getInstance(TRANSFORMATION)
                .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES)) }
                .doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        }.getOrNull()
    }

    private fun load(): SecretKey? {
        if (failed) return null
        return attempt { store.read() }?.takeIf { it.size == KEY_BYTES }?.let { SecretKeySpec(it, "AES") }?.also { key = it }
    }

    private fun create(): SecretKey? {
        if (failed) return null
        val bytes = ByteArray(KEY_BYTES).also(random::nextBytes)
        if (attempt { store.write(bytes) } != true) {
            failed = true
            return null
        }
        return SecretKeySpec(bytes, "AES").also { key = it }
    }

    private fun <T> attempt(block: () -> T): T? = runCatching(block)
        .onFailure {
            failed = true
            AppLog.w(TAG, "The system keyring is unavailable", it)
        }
        .getOrNull()

    companion object {
        // one keyring key for everything aurora seals on linux and macos, so two vaults never race to create different keys
        val system: CredentialVault? by lazy {
            when {
                HostPlatform.isLinux -> CredentialVault(SecretServiceStore())
                // tests turn the keychain off so they never touch the login keychain
                HostPlatform.isMac && System.getProperty("aurora.keychain") != "off" -> CredentialVault(KeychainStore())
                else -> null
            }
        }

        private const val TAG = "CredentialVault"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
