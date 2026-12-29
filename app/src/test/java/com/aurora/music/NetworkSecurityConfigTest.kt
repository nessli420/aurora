package com.aurora.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class NetworkSecurityConfigTest {
    private val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/res/xml/network_security_config.xml")).documentElement

    private fun Element.all(tag: String) = getElementsByTagName(tag).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }
    private fun Element.authorities() = all("certificates").map { it.getAttribute("src") }

    // android takes the most specific domain, and nothing here is nested
    private fun authoritiesFor(host: String): List<String> = root.all("domain-config").firstOrNull { config ->
        config.all("domain").any { it.getAttribute("includeSubdomains") == "true" && (host == it.textContent || host.endsWith(".${it.textContent}")) }
    }?.authorities() ?: root.all("base-config").single().authorities()

    @Test fun servicesThatGetALoginOnlyTrustTheAuthoritiesOfAndroidItself() {
        listOf("accounts.google.com", "music.youtube.com", "accounts.spotify.com", "api-partner.spotify.com", "spclient.wg.spotify.com",
            "amp-api.music.apple.com", "api-v2.soundcloud.com", "secure.soundcloud.com", "discord.com", "gateway.discord.gg",
            "ws.audioscrobbler.com", "www.last.fm", "api.listenbrainz.org", "musicbrainz.org", "metabrainz.org", "api.github.com", "objects.githubusercontent.com",
        ).forEach { assertEquals(it, listOf("system"), authoritiesFor(it)) }
    }

    @Test fun ownServersMayStillUseAPrivateAuthorityOrPlainHttp() {
        assertEquals(listOf("system", "user"), authoritiesFor("music.home.example"))
        assertEquals("true", root.all("base-config").single().getAttribute("cleartextTrafficPermitted"))
        // podcasts and stations still come from old http links on some of the hosts above
        assertTrue(root.all("domain-config").none { it.hasAttribute("cleartextTrafficPermitted") })
    }
}
