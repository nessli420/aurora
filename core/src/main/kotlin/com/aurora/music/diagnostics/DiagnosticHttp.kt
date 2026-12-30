package com.aurora.music.diagnostics

import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

/** One line per request: which service, which kind of address, what came back and how long it took. Never a query, a header or a body. */
internal class DiagnosticHttp private constructor() : EventListener() {
    private var started = 0L
    private var firstByte = 0L
    private var fresh = false
    private var protocol = ""
    private var statuses = ""
    private var bytes = 0L

    override fun callStart(call: Call) { started = System.nanoTime() }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { fresh = true }
    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: okhttp3.Protocol?, ioe: IOException) =
        Diagnostics.note(DiagnosticArea.NETWORK, DiagnosticLevel.WARN) { "no connection for ${address(call)} ($ioe)" }
    override fun connectionAcquired(call: Call, connection: Connection) { protocol = connection.protocol().toString() }
    override fun responseHeadersEnd(call: Call, response: Response) {
        if (firstByte == 0L) firstByte = System.nanoTime()
        statuses += if (statuses.isEmpty()) "${response.code}" else ", ${response.code}"
    }
    override fun responseBodyEnd(call: Call, byteCount: Long) { bytes += byteCount }
    override fun callEnd(call: Call) {
        val refused = statuses.takeLast(3).toIntOrNull()?.let { it >= 400 } == true
        Diagnostics.note(DiagnosticArea.NETWORK, if (refused) DiagnosticLevel.WARN else DiagnosticLevel.INFO) {
            "${address(call)} $statuses in ${since(started)} ms (first answer ${(firstByte - started).coerceAtLeast(0) / 1_000_000} ms, ${bytes / 1024} KB, $protocol${if (fresh) ", new connection" else ""})"
        }
    }
    override fun callFailed(call: Call, ioe: IOException) {
        // somebody skipped on or left the page
        if (call.isCanceled()) Diagnostics.note(DiagnosticArea.NETWORK) { "${address(call)} cancelled after ${since(started)} ms" }
        else Diagnostics.note(DiagnosticArea.NETWORK, DiagnosticLevel.WARN) { "${address(call)} failed after ${since(started)} ms${statuses.ifEmpty { null }?.let { ", got $it" }.orEmpty()}: $ioe" }
    }

    // never with a colon behind it, which would be read as a part of the address and make a secret of what follows "token"
    private fun address(call: Call) = "${call.request().method} ${PrivateText.address(call.request().url.toString())}"
    private fun since(nanos: Long) = (System.nanoTime() - nanos) / 1_000_000

    companion object {
        val factory = Factory { if (Diagnostics.records(DiagnosticArea.NETWORK)) DiagnosticHttp() else NONE }
    }
}
