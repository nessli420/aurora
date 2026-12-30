package com.aurora.music.playback.network.endpoint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class RendererProtocolTest {
    private val token = "a".repeat(43)

    @Test fun controllerCommandsRoundTripWithoutChangingQueueSemantics() {
        val track = EndpointTrack("one", "Track", sourceUrl = "http://192.168.1.2:8080/media/$token")
        val commands = listOf(RendererCommand.Queue(listOf(track), playWhenReady = false, positionMs = 1_234, repeatMode = 2),
            RendererCommand.Append(listOf(track, track.copy(id = "two", durationMs = 9))), RendererCommand.Playing(true), RendererCommand.Seek(9_876, 0),
            RendererCommand.Volume(0.25f), RendererCommand.Route("usb"), RendererCommand.Repeat(1),
            RendererCommand.Reorder(listOf("two", "one")), RendererCommand.Reorder(emptyList()),
            RendererCommand.Next, RendererCommand.Previous, RendererCommand.Stop)
        commands.forEach { assertEquals(it, RendererJson.command(RendererJson.encode(it))) }
    }

    @Test fun rawBackendCredentialsAndArbitraryPathsNeverReachRenderer() {
        listOf("http://user:password@192.168.1.2/media/$token", "http://192.168.1.2/media/$token?api_key=secret",
            "http://192.168.1.2/rest/stream.view?id=1&u=user&t=secret", "file:///private/source.flac",
            "http://192.168.1.2/media/$token#secret", "http://192.168.1.2/media/%2e%2e/private").forEach {
            assertThrows(RendererException::class.java) { RendererJson.validateSource(it) }
        }
        RendererJson.validateSource("https://192.168.1.2:8090/media/$token")
    }

    @Test fun invalidVolumesQueueIndicesAndProtocolVersionsAreRejected() {
        listOf(-0.1f, 1.1f, Float.NaN).forEach { volume ->
            val value = com.google.gson.JsonObject().apply {
                addProperty("version", 1); addProperty("type", "volume"); addProperty("value", volume)
            }
            assertThrows(RendererException::class.java) { RendererJson.command(value) }
        }
        val queue = RendererJson.encode(RendererCommand.Queue(listOf(EndpointTrack("one", "Track", sourceUrl = "http://localhost/media/$token")), startIndex = 1))
        assertThrows(RendererException::class.java) { RendererJson.command(queue) }
        val playing = RendererJson.encode(RendererCommand.Playing(true)).apply { addProperty("version", 2) }
        assertEquals("unsupported_version", assertThrows(RendererException::class.java) { RendererJson.command(playing) }.code)
    }

    @Test fun pairingAddressRequiresTrustedFullFingerprintAndHttps() {
        val fingerprint = "af".repeat(32)
        assertEquals(EndpointAddress("https://192.168.1.2:8090", fingerprint), EndpointAddress.parse("https://192.168.1.2:8090#$fingerprint"))
        listOf("http://192.168.1.2#$fingerprint", "https://192.168.1.2", "https://user@192.168.1.2#$fingerprint",
            "https://192.168.1.2/path#$fingerprint", "https://192.168.1.2#short").forEach {
            assertThrows(RendererException::class.java) { EndpointAddress.parse(it) }
        }
    }

    @Test fun replayGainMetadataIsOptionalBoundedAndPreserved() {
        val track = EndpointTrack("one", "Track", sourceUrl = "http://localhost/media/$token", rgTrack = -6f, rgAlbum = -3f, rgTrackPeak = .9f, rgAlbumPeak = 1.1f)
        val encoded = RendererJson.encode(RendererCommand.Queue(listOf(track)))
        assertEquals(track, (RendererJson.command(encoded) as RendererCommand.Queue).tracks.single())
        val value = encoded.getAsJsonArray("tracks").first().asJsonObject
        value.remove("rgTrack"); value.remove("rgAlbum"); value.remove("rgTrackPeak"); value.addProperty("rgAlbumPeak", 99)
        assertEquals(0f, (RendererJson.command(encoded) as RendererCommand.Queue).tracks.single().let { it.rgTrack + it.rgTrackPeak + it.rgAlbumPeak }, 0f)
        listOf(Float.NaN, -61f, 31f).forEach { gain ->
            value.addProperty("rgTrack", gain)
            assertThrows(RendererException::class.java) { RendererJson.command(encoded) }
        }
    }

    @Test fun untidyNamesAreCleanedInsteadOfRefusingTheQueue() {
        val track = EndpointTrack("one", "Line\nbreak", "Tab\tbed", "x".repeat(600), sourceUrl = "http://localhost/media/$token")
        val read = (RendererJson.command(RendererJson.encode(RendererCommand.Queue(listOf(track)))) as RendererCommand.Queue).tracks.single()
        assertEquals(listOf("Linebreak", "Tabbed", "x".repeat(512)), listOf(read.title, read.artist, read.album))
        assertThrows(RendererException::class.java) {
            RendererJson.command(RendererJson.encode(RendererCommand.Queue(listOf(track.copy(id = "line\nbreak")))))
        }
    }

    @Test fun queueOccurrencesMustBeUniqueAndRepeatRemainsCompatibleWithOlderControllers() {
        val track = EndpointTrack("one", "Track", sourceUrl = "http://localhost/media/$token")
        val encoded = RendererJson.encode(RendererCommand.Queue(listOf(track), repeatMode = 2))
        encoded.remove("repeatMode")
        assertEquals(0, (RendererJson.command(encoded) as RendererCommand.Queue).repeatMode)
        listOf(listOf(track, track), listOf(track.copy(id = "")), List(101) { track.copy(id = "item-$it") }).forEach { tracks ->
            assertThrows(RendererException::class.java) { RendererJson.command(RendererJson.encode(RendererCommand.Queue(tracks))) }
            assertThrows(RendererException::class.java) { RendererJson.command(RendererJson.encode(RendererCommand.Append(tracks))) }
        }
        assertThrows(RendererException::class.java) { RendererJson.command(RendererJson.encode(RendererCommand.Append(emptyList()))) }
        assertThrows(RendererException::class.java) {
            RendererJson.command(RendererJson.encode(RendererCommand.Reorder(listOf("one", "one"))))
        }
        listOf(-1, 3).forEach { mode ->
            assertThrows(RendererException::class.java) { RendererJson.command(RendererJson.encode(RendererCommand.Repeat(mode))) }
        }
    }

    @Test fun fractionalOverflowAndStringNumbersCannotChangeQueuePositions() {
        listOf("1.5", "9223372036854775808", "\"2\"", "null", "true").forEach { value ->
            val json = RendererJson.parse("""{"version":1,"type":"seek","positionMs":$value}""".toByteArray())
            assertThrows(RendererException::class.java) { RendererJson.command(json) }
        }
        listOf("1.5", "4294967296", "\"1\"").forEach { value ->
            val json = RendererJson.parse("""{"version":1,"type":"repeat","repeatMode":$value}""".toByteArray())
            assertThrows(RendererException::class.java) { RendererJson.command(json) }
        }
    }

    @Test fun nestedAndOversizedJsonIsRefusedBeforeAnythingReadsIt() {
        val levels = 100_000
        val nested = "[".repeat(levels) + "1" + "]".repeat(levels)
        val flat = List(300_000) { "{}" }.joinToString(",")
        listOf(nested, """{"version":$nested}""", """{"version":[$flat]}""", "[$flat]", "[]", "1", "null", "", "{").forEach { text ->
            assertEquals("invalid_json", assertThrows(RendererException::class.java) { RendererJson.parse(text.toByteArray()) }.code)
        }
        val longest = ConnectCommand.Play(List(CONNECT_MAX_TRACKS) { ConnectTrack("s$it", "Title", "Artist", "Album", 200, "al", "ar") }, 499, 5_000, true)
        assertEquals(longest, ConnectJson.command(RendererJson.parse(ConnectJson.encode(longest).toString().toByteArray())))
    }

    @Test fun deviceKeyShowsSixtyFourBitsAndStartsLikeTheOldOne() {
        assertEquals("0123-4567-89AB-CDEF", EndpointTls.shortKey("0123456789abcdef" + "0".repeat(48)))
    }

    @Test fun onlyTheHomeNetworkAndTailscaleCountAsNearby() {
        listOf("127.0.0.1", "::1", "10.0.0.5", "172.16.3.4", "192.168.1.20", "169.254.1.1", "fe80::1", "fd12:3456::1", "100.101.102.103").forEach {
            assertTrue(it, EndpointTls.isNearby(InetAddress.getByName(it)))
        }
        listOf("8.8.8.8", "172.32.0.1", "100.200.1.1", "2001:db8::1", "2a01:4f8::1").forEach {
            assertFalse(it, EndpointTls.isNearby(InetAddress.getByName(it)))
        }
    }
}
