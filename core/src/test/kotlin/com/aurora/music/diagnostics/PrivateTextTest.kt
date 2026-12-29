package com.aurora.music.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PrivateTextTest {
    private fun clean(text: String, vararg hidden: String, names: Boolean = false) = PrivateText(hidden.toList(), names).clean(text)

    @Test fun titlesAreLeftOutUnlessAskedFor() {
        assertEquals("Matched [name] to a video", clean("Matched ‹Some Song – Somebody› to a video"))
        assertEquals("Matched “Some Song – Somebody” to a video", clean("Matched ‹Some Song – Somebody› to a video", names = true))
    }

    @Test fun addressesKeepOnlyTheServiceAndTheKindOfRequest() {
        assertEquals("https://[server]/rest/stream.view", clean("https://music.example.net:4533/rest/stream.view?u=me&t=abc&s=def"))
        assertEquals("GET https://*.googlevideo.com/videoplayback failed", clean("GET https://rr3---sn-5hne6nzy.googlevideo.com/videoplayback?expire=1&ip=1.2.3.4 failed"))
        assertEquals("https://api.spotify.com/v1/playlists/…/tracks", clean("https://api.spotify.com/v1/playlists/37i9dQZF1DXcBWIGoYBM5M/tracks?offset=100"))
        assertEquals("https://[server]/rest/ping.view", clean("https://[fe80::1]:4533/rest/ping.view"))
        assertEquals("POST https://metabrainz.org/oauth2/revoke", clean("POST https://metabrainz.org/oauth2/revoke"))
        assertEquals("content://…", clean("content://com.android.externalstorage.documents/tree/primary%3AMusic"))
        assertEquals("https://[server]", clean("https://me:secret@home.example.org"))
    }

    @Test fun loginsAndAddressesOfOnesOwnAreLeftOut() {
        for ((text, secret) in listOf(
            "token=abcdef123" to "abcdef123", "\"accessToken\": \"abcdef123\"" to "abcdef123", "Authorization: Bearer abcdefghij.klm" to "abcdefghij",
            "mail me at somebody@example.org" to "somebody", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig" to "eyJ", "Unable to resolve host \"home.example.org\": No address" to "example",
            "Failed to connect to /192.168.1.20:4533" to "192.168", "Failed to connect to nas/192.168.1.20:4533" to "nas", "fe80::1ff:fe23:4567:890a is gone" to "4567",
            "C:\\Users\\somebody\\Music\\A Song.flac (Access is denied)" to "somebody", "/storage/emulated/0/Music/Artist/Song.mp3: open failed" to "Artist",
            "id 0123456789abcdef0123456789abcdef" to "0123456789abcdef",
            "GET /?code=qWeRtZuI&state=other" to "qWeRtZuI", "GET /?state=AsDfGhJk&code=x" to "AsDfGhJk", "http://localhost:43879/?code=qWeRtZuI&state=x" to "qWeRtZuI",
            "grant_type=authorization_code&code=qWeRtZuI" to "qWeRtZuI", "client_id=AbCdEfGh, busy" to "AbCdEfGh", "code_verifier=AbCdEfGh" to "AbCdEfGh",
            "Unexpected mebr_AbCdEfGh" to "AbCdEfGh", "mebs_AbCdEfGh was refused" to "AbCdEfGh", "with meba_AbCdEfGh." to "AbCdEfGh")) {
            val cleaned = clean(text)
            assertFalse("$text became $cleaned", secret in cleaned)
        }
    }

    @Test fun cleaningTwiceChangesNothingMore() {
        val once = clean("GET https://home.example.org/rest/ping.view?u=me: token=abcdef123, https://rr1---sn-5hne6nzy.googlevideo.com/videoplayback, /home/me/Song.mp3, ‹Title›, 192.168.1.20")
        assertEquals(once, clean(once))
    }

    @Test fun knownValuesAreLeftOutWhereverTheyStand() {
        assertEquals("[hidden] signed in on [hidden]", clean("Somebody signed in on nas-at-home", "somebody", "nas-at-home"))
        // a short or empty name would tear words apart
        assertEquals("a queue", clean("a queue", "a", "", "que"))
    }

    @Test fun whatHelpsStaysReadable() {
        for (line in listOf("player: buffering at 1200 ms, 0 ms buffered", "source audio/flac, 44100 Hz, 2 channels, 912 kbps", "decoder c2.android.flac.decoder, ready in 31 ms",
            "java.net.SocketTimeoutException: timeout", "HTTP code=404, state=playing", "Unable to resolve host \"api.spotify.com\"", "speed 1.05, pitch 1.0", "aurora: 4.2.0 (120, release)", "system: Android 16, api 36, patch 2026-11-05"))
            assertEquals(line, clean(line))
    }
}
