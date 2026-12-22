package com.aurora.music.playback.network.endpoint

import java.net.URI

object ConnectPairing {
    fun hostAndPort(input: String): Pair<String, Int> {
        val trimmed = input.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore('#')
        val colons = trimmed.count { it == ':' }
        val host = when {
            trimmed.startsWith('[') -> trimmed.substringAfter('[').substringBefore(']')
            colons == 1 -> trimmed.substringBefore(':')
            else -> trimmed
        }
        val port = when {
            trimmed.startsWith('[') -> trimmed.substringAfter("]:", "")
            colons == 1 -> trimmed.substringAfter(':')
            else -> ""
        }.ifEmpty { "$CONNECT_PORT" }.toIntOrNull()
        if (host.isBlank() || host.any { it.isWhitespace() || it in "/?#@" } || port == null || port !in 1..65535) {
            throw RendererException("invalid_address", "Enter an address like 100.101.102.103 or desktop.tailnet.ts.net.")
        }
        return host to port
    }

    fun probe(input: String): EndpointAddress {
        val (host, port) = hostAndPort(input)
        val fingerprint = EndpointTls.probe(host, port)
        return EndpointAddress.parse("https://${if (':' in host) "[$host]" else host}:$port#$fingerprint")
    }

    // anybody on the network can announce a familiar name with its own certificate, so the key of this fingerprint
    // has to be compared with the one on the real device before the code goes out
    fun identify(found: DiscoveredRenderer): String {
        val fingerprint = fingerprintAt(found.address)
        if (!fingerprint.startsWith(found.id)) throw RendererException("certificate_mismatch", "That device's identity changed. Search again.")
        return fingerprint
    }

    // only talks to the certificate the listener compared, whoever answers at that address by now
    fun pairDiscovered(found: DiscoveredRenderer, confirmed: String, code: String, name: String): PairedRenderer =
        RendererClient(found.address, confirmed).use { it.pair(name, code.trim()) }

    fun withAddress(known: PairedRenderer, address: String): PairedRenderer =
        if (address == known.address || address in known.addresses) known else known.copy(addresses = (known.addresses + address).takeLast(8))

    // the paired device at its new address, or null when it still announces the saved one or nobody there can prove to be it
    fun moved(known: PairedRenderer, found: List<DiscoveredRenderer>, probe: (String) -> String = ::fingerprintAt): PairedRenderer? {
        val announced = found.filter { it.id == known.id }.map { it.address }.distinct()
        if (known.address in announced) return null
        val address = announced.take(4).firstOrNull { runCatching { probe(it) }.getOrNull() == known.fingerprint } ?: return null
        return known.copy(address = address, addresses = (known.addresses - address + known.address).distinct().takeLast(8))
    }

    private fun fingerprintAt(address: String): String {
        val uri = URI(address)
        return EndpointTls.probe(uri.host.trim('[', ']'), uri.port)
    }
}
