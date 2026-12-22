package com.aurora.music.desktop.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import javax.jmdns.impl.DNSCache
import javax.jmdns.impl.DNSIncoming
import javax.jmdns.impl.JmDNSImpl.ServiceTypeEntry

class MdnsAdvertiserTest {
    private val own = "_aurora-music._tcp.local."

    // one name and any number of addresses that point back to it, the way a real answer looks on the wire
    private fun answer(name: String, addresses: Int): DNSIncoming {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            for (field in listOf(0, 0x8400, 0, addresses, 0, 0)) writeShort(field)
            repeat(addresses) { i ->
                if (i == 0) {
                    name.split('.').forEach { label -> writeByte(label.length); writeBytes(label) }
                    writeByte(0)
                } else writeShort(0xC00C)
                writeShort(1); writeShort(1); writeInt(Int.MAX_VALUE); writeShort(4); writeInt(0x0A000000 + i)
            }
        }
        val address = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7))
        return DNSIncoming(DatagramPacket(bytes.toByteArray(), bytes.size(), address, 5353))
    }

    private fun DNSCache.learn(answer: DNSIncoming) = answer.allAnswers.forEach(::addDNSEntry)
    private fun DNSCache.records() = values.sumOf { it.size }

    @Test fun aFloodOfRecordsIsForgottenAndAnOrdinaryNetworkIsNot() {
        val types = mutableMapOf(own to ServiceTypeEntry(own))
        val cache = DNSCache()
        repeat(10) { cache.learn(answer("printer$it.local", 5)) }
        dropFlood(cache, types)
        assertEquals(50, cache.records())
        cache.learn(answer("flood.local", 3_000))
        assertTrue(cache.records() > 3_000)
        dropFlood(cache, types)
        assertEquals(0, cache.records())
        assertEquals(setOf(own), types.keys)
    }

    @Test fun inventedServiceTypesNeverPushOutTheOwnOne() {
        val types = mutableMapOf(own to ServiceTypeEntry(own), "_http._tcp.local." to ServiceTypeEntry("_http._tcp.local."))
        dropFlood(DNSCache(), types)
        assertEquals(2, types.size)
        repeat(300) { types["_t$it._tcp.local."] = ServiceTypeEntry("_t$it._tcp.local.") }
        dropFlood(DNSCache(), types)
        assertEquals(setOf(own), types.keys)
        repeat(300) { types.getValue(own).add("sub$it") }
        dropFlood(DNSCache(), types)
        assertEquals(0, types.getValue(own).size)
    }
}
