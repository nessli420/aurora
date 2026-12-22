package com.aurora.music.desktop.platform

import com.aurora.music.util.AppLog
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** Java only trusts its own list, so a server with a private authority was refused although the listener had installed that in the system. */
object SystemCertificates {
    // where the distributions keep their list; the first that is there counts
    private val BUNDLES = listOf("/etc/ssl/certs/ca-certificates.crt", "/etc/pki/tls/certs/ca-bundle.crt", "/etc/ssl/ca-bundle.pem",
        "/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem", "/etc/ssl/cert.pem")

    // java's own list stays trusted, and a list that can't be read must not keep aurora from connecting at all
    fun trustIn(builder: OkHttpClient.Builder, read: () -> List<X509Certificate> = ::installed) {
        runCatching {
            val system = read().ifEmpty { return }
            val both = HandshakeCertificates.Builder().addPlatformTrustedCertificates().apply { system.forEach { addTrustedCertificate(it) } }.build()
            builder.sslSocketFactory(both.sslSocketFactory(), both.trustManager)
        }.onFailure { AppLog.w("SystemCertificates", "the system's certificates could not be read", it) }
    }

    fun installed(): List<X509Certificate> = when {
        HostPlatform.isWindows -> store("Windows-ROOT")
        HostPlatform.isMac -> store("KeychainStore")
        else -> BUNDLES.map(::File).firstOrNull(File::canRead)?.let(::bundle).orEmpty()
    }

    // on macos the entries that aren't certificates are the listener's own keys, which are none of aurora's business
    private fun store(type: String): List<X509Certificate> {
        val store = KeyStore.getInstance(type).apply { load(null, null) }
        return store.aliases().toList().filter(store::isCertificateEntry).mapNotNull { store.getCertificate(it) as? X509Certificate }
    }

    internal fun bundle(file: File): List<X509Certificate> =
        file.inputStream().buffered().use { CertificateFactory.getInstance("X.509").generateCertificates(it) }.filterIsInstance<X509Certificate>()
}
