package com.aurora.music.data.remote

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class AuroraHttpTest {

    @Test fun baseKeepsThePlainClientSettingsItReplaced() {
        val plain = OkHttpClient()
        val base = AuroraHttp.base
        assertEquals(plain.connectTimeoutMillis, base.connectTimeoutMillis)
        assertEquals(plain.readTimeoutMillis, base.readTimeoutMillis)
        assertEquals(plain.writeTimeoutMillis, base.writeTimeoutMillis)
        assertEquals(plain.callTimeoutMillis, base.callTimeoutMillis)
        assertTrue(base.interceptors.isEmpty())
        assertTrue(base.followRedirects)
        assertEquals(12, base.dispatcher.maxRequestsPerHost)
    }

    @Test fun derivedClientsShareConnectionsAndTlsButKeepTheirOwnSettings() {
        val base = AuroraHttp.base
        val derived = base.newBuilder().followRedirects(false).readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { it.proceed(it.request()) }.build()
        assertSame(base.connectionPool, derived.connectionPool)
        assertSame(base.dispatcher, derived.dispatcher)
        assertSame(base.sslSocketFactory, derived.sslSocketFactory)
        assertEquals(30_000, derived.readTimeoutMillis)
        assertTrue(base.followRedirects)
        assertTrue(base.interceptors.isEmpty())
    }

    private fun failure(server: MockWebServer, client: OkHttpClient) =
        runCatching { client.newCall(Request.Builder().url(server.url("/")).build()).execute().close() }.exceptionOrNull()!!

    @Test fun aCertificateNobodyVouchesForIsToldFromOtherFailures() {
        val host = InetAddress.getByName("localhost").canonicalHostName
        val authority = HeldCertificate.Builder().certificateAuthority(0).build()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(authority.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
        fun serving(name: String, block: (MockWebServer) -> Unit) = MockWebServer().use { server ->
            val held = HeldCertificate.Builder().addSubjectAlternativeName(name).signedBy(authority).build()
            server.useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory(), false)
            server.enqueue(MockResponse())
            block(server)
        }
        serving(host) { assertTrue(failure(it, OkHttpClient()).isUntrustedCertificate()) }
        serving("another.example") { assertTrue("made for another address", failure(it, client).isUntrustedCertificate()) }
        MockWebServer().use { plain ->
            plain.start()
            val spoken = runCatching { client.newCall(Request.Builder().url("https://$host:${plain.port}/").build()).execute().close() }.exceptionOrNull()!!
            assertFalse("not even https", spoken.isUntrustedCertificate())
        }
        assertFalse(java.net.ConnectException("refused").isUntrustedCertificate())
    }
}
