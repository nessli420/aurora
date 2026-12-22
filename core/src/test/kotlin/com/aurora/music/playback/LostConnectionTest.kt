package com.aurora.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class LostConnectionTest {
    private fun wait(error: Throwable, online: Boolean): Long =
        generateSequence(1) { it + 1 }.map { LostConnection.retryDelayMs(error, it, online) }.takeWhile { it != null }.sumOf { it!! }

    @Test fun aLostConnectionIsFoundUnderThePlayersOwnError() {
        assertTrue(LostConnection.isConnectionLoss(IOException("source error", IOException("open failed", UnknownHostException("music.example")))))
        // okhttp's message for a body that ends early
        assertTrue(LostConnection.isConnectionLoss(ProtocolException("unexpected end of stream")))
    }

    @Test fun aMissingFileOrABadCertificateIsNotALostConnection() {
        assertFalse(LostConnection.isConnectionLoss(FileNotFoundException("gone.flac")))
        assertFalse(LostConnection.isConnectionLoss(SSLHandshakeException("untrusted")))
        assertNull(LostConnection.retryDelayMs(FileNotFoundException("gone.flac"), 1, online = true))
        // reading past the end of a song that is cut short, as opposed to a request that broke off
        assertFalse(LostConnection.isConnectionLoss(EOFException()))
        assertTrue(LostConnection.isConnectionLoss(IOException("read failed", EOFException())))
    }

    @Test fun aRestartingServerIsWaitedForAndARefusalIsNot() {
        assertEquals(1_000L, LostConnection.retryDelayMs(IOException("Response code: 503"), 1, online = true, status = 503))
        assertNull(LostConnection.retryDelayMs(IOException("Response code: 404"), 1, online = true, status = 404))
    }

    @Test fun aServerThatStaysAwayIsGivenUpAfterHalfAMinute() {
        assertEquals(1_000L, LostConnection.retryDelayMs(SocketTimeoutException(), 1, online = true))
        assertTrue(wait(SocketTimeoutException(), online = true) in 20_000L..45_000L)
    }

    @Test fun aServerThatIsNotBackYetWhenTheNetworkIsGetsItsHalfMinuteToo() {
        val tries = OnlineTries()
        fun delay(load: Long, errorCount: Int, online: Boolean) =
            LostConnection.retryDelayMs(UnknownHostException("music.example"), tries.count(load, errorCount, online), online)
        for (error in 1..12) assertNotNull(delay(1, error, online = false))
        for (error in 13..20) assertNotNull("try $error", delay(1, error, online = true))
        assertNull(delay(1, 21, online = true))
        assertNull("another load has its own count", delay(2, 9, online = true))
        // the load read on in between, which starts its count over
        assertEquals(1, tries.count(1, 1, online = true))
        tries.over(1)
        assertEquals(13, tries.count(1, 13, online = true))
    }

    @Test fun withoutANetworkAnyErrorWaitsForItToComeBack() {
        assertTrue(wait(IOException("no upstream"), online = false) in 8 * 60_000L..12 * 60_000L)
    }
}
