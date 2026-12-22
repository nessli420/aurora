package com.aurora.music.desktop.platform

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.security.cert.X509Certificate
import javax.net.ssl.SSLHandshakeException

class SystemCertificatesTest {
    @get:Rule val folder = TemporaryFolder()
    // the listener's own authority, which only the operating system knows
    private val authority = HeldCertificate.Builder().commonName("Home").certificateAuthority(0).build()

    private fun client(read: () -> List<X509Certificate>) = OkHttpClient.Builder().also { SystemCertificates.trustIn(it, read) }.build()
    private fun trusted(client: OkHttpClient) = client.x509TrustManager!!.acceptedIssuers.toSet()

    @Test fun aServerWithTheListenersOwnAuthorityConnectsOnceTheSystemKnowsIt() {
        MockWebServer().use { server ->
            val held = HeldCertificate.Builder().addSubjectAlternativeName(InetAddress.getByName("localhost").canonicalHostName).signedBy(authority).build()
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory(), false)
            repeat(2) { server.enqueue(MockResponse().setBody("music")) }
            val request = Request.Builder().url(server.url("/")).build()
            client { listOf(authority.certificate) }.newCall(request).execute().use { assertEquals("music", it.body!!.string()) }
            val refused = runCatching { client { emptyList() }.newCall(request).execute().close() }.exceptionOrNull()
            assertTrue("$refused", refused is SSLHandshakeException)
        }
    }

    @Test fun javasOwnListStaysTrusted() {
        val bundled = trusted(OkHttpClient())
        assertTrue(bundled.isNotEmpty())
        assertEquals(bundled + authority.certificate, trusted(client { listOf(authority.certificate) }))
        assertEquals(bundled, trusted(client { emptyList() }))
        assertEquals("one that can't be read", bundled, trusted(client { error("no such key store") }))
    }

    @Test fun aLinuxBundleIsReadWithItsComments() {
        val other = HeldCertificate.Builder().commonName("Office").certificateAuthority(0).build()
        val file = folder.newFile("ca-certificates.crt")
        file.writeText("# Home\n${authority.certificatePem()}\n# Office\n${other.certificatePem()}\n")
        assertEquals(listOf(authority.certificate, other.certificate), SystemCertificates.bundle(file))
    }

    @Test fun theListOfWindowsCanBeRead() {
        assumeTrue(HostPlatform.isWindows)
        assertTrue(SystemCertificates.installed().isNotEmpty())
    }
}
