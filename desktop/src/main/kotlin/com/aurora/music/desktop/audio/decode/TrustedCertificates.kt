package com.aurora.music.desktop.audio.decode

import com.aurora.music.data.remote.AuroraHttp
import com.aurora.music.util.AppLog
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.tls.certificatePem
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

/** Ffmpeg knows no certificate authorities of its own, so it gets the ones the rest of the app trusts. */
internal object TrustedCertificates {
    private const val TIMEOUT_MS = 5_000
    private var written: List<X509Certificate> = emptyList()
    private var file: File? = null

    /** Null when the list can't be written, and without one ffmpeg refuses every https server. */
    @Synchronized fun file(): File? {
        val trusted = AuroraHttp.base.x509TrustManager?.acceptedIssuers.orEmpty().asList()
        file?.takeIf { it.isFile && written == trusted }?.let { return it }
        return try {
            // an older list stays until the app closes, somebody may be about to read it
            File.createTempFile("aurora-certificates", ".pem").also {
                it.deleteOnExit()
                it.writeText(trusted.joinToString("") { certificate -> certificate.certificatePem() })
                written = trusted
                file = it
            }
        } catch (e: IOException) {
            AppLog.w("TrustedCertificates", "Could not write the certificate list", e)
            null
        }
    }

    /** What is wrong with a server's certificate: ffmpeg reports one it refuses as if the connection had failed. */
    fun problem(url: String): SSLException? = try {
        val server = url.toHttpUrl()
        val http = AuroraHttp.base
        Socket().use { plain ->
            plain.connect(InetSocketAddress(server.host, server.port), TIMEOUT_MS)
            plain.soTimeout = TIMEOUT_MS
            val secure = http.sslSocketFactory.createSocket(plain, server.host, server.port, true) as SSLSocket
            secure.startHandshake()
            if (http.hostnameVerifier.verify(server.host, secure.session)) null
            else SSLPeerUnverifiedException("The certificate does not belong to ${server.host}")
        }
    } catch (e: SSLException) {
        e
    } catch (_: Exception) {
        null
    }
}
