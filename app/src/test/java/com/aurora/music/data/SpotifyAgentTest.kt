package com.aurora.music.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SpotifyAgentTest {
    private val engine = "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/143.0.7499.35"

    @Test fun aTabletAsksAsAPhoneWithoutItsModel() = listOf("Pixel Tablet Build/BP2A", "SM-X200 Build/BP2A", "Model (2026) Build/BP2A").forEach {
        assertEquals("Mozilla/5.0 (Linux; Android 16; K; wv) $engine Mobile Safari/537.36",
            SpotifyWebPlayer.phoneAgent("Mozilla/5.0 (Linux; Android 16; $it; wv) $engine Safari/537.36"))
        assertEquals("Mozilla/5.0 (Linux; Android 16; K) $engine Mobile Safari/537.36",
            SpotifyWebPlayer.phoneAgent("Mozilla/5.0 (Linux; Android 16; $it) $engine Safari/537.36"))
    }

    @Test fun aPhoneStaysAsItIs() {
        val phone = "Mozilla/5.0 (Linux; Android 16; Pixel 9 Build/BP2A; wv) $engine Mobile Safari/537.36"
        assertEquals(phone, SpotifyWebPlayer.phoneAgent(phone))
    }
}
