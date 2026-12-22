package com.aurora.music.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerAddressTest {
    @Test fun aPastedAddressGivesItsSchemeAndHostApart() {
        assertEquals(ServerAddress("https://", "music.example.com"), ServerAddress.of("https://music.example.com"))
        assertEquals(ServerAddress("http://", "192.168.1.5:4533"), ServerAddress.of("  HTTP://192.168.1.5:4533 "))
        assertEquals(ServerAddress(null, "music.example.com/navidrome"), ServerAddress.of("music.example.com/navidrome"))
        assertEquals(ServerAddress("https://", ""), ServerAddress.of("https://"))
        assertEquals("half typed", ServerAddress(null, "https:/"), ServerAddress.of("https:/"))
    }

    // the form used to put its own http:// in front of what was pasted
    @Test fun theSchemeNextToTheHostWins() {
        for (normalize in listOf(SubsonicClient::normalizeServer, JellyfinClient::normalizeServer)) {
            assertEquals("https://music.example.com", normalize("http://https://music.example.com"))
            assertEquals("http://music.example.com:8096/jellyfin", normalize("https://http://music.example.com:8096/jellyfin/"))
            assertEquals("https://music.example.com", normalize("https://music.example.com/"))
            assertEquals("http://192.168.1.5:4533", normalize(" 192.168.1.5:4533 "))
            assertEquals("", normalize("  "))
        }
    }
}
