package com.aurora.music.data.remote

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

object AuroraHttp {
    // for the certificates of the operating system, which java ignores: the desktop adds them here before the first request,
    // on android the network security config does
    @Volatile var prepare: (OkHttpClient.Builder) -> Unit = {}

    // okhttp defaults only, settings go on each newBuilder; a client that cancels or shuts down must not derive from this
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 12 })
            // only listens, and only while somebody records a diagnostic
            .eventListenerFactory(com.aurora.music.diagnostics.DiagnosticHttp.factory)
            .also { prepare(it) }
            .build()
    }
}

// the server was reached, but its certificate is not trusted here or was made for another address
fun Throwable.isUntrustedCertificate(): Boolean = this is SSLPeerUnverifiedException ||
    this is SSLHandshakeException && generateSequence(cause) { it.cause }.any { it is CertificateException }
