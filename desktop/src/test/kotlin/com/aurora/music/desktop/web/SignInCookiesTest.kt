package com.aurora.music.desktop.web

import com.aurora.music.data.ServerType
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class SignInCookiesTest {
    private fun cookie(domain: String, name: String = "login") = CefCookie(name, "value", domain, "/", true, true, Date(), Date(), false, null)

    // goes through its cookies and drops the marked ones, as chromium does
    private class Jar(private var cookies: List<CefCookie>) {
        val left get() = cookies.map { "${it.domain} ${it.name}" }

        fun sweep(sites: List<String>, keep: Set<String> = emptySet()) {
            val sweep = CookieSweep(sites, keep)
            val before = cookies
            cookies = before.filterIndexed { index, cookie ->
                assertFalse("finished before the last cookie", sweep.done.isCompleted)
                !BoolRef(false).also { assertTrue(sweep.visit(cookie, index, before.size, it)) }.get()
            }
            assertTrue(sweep.done.isCompleted)
        }
    }

    @Test fun removingAnAccountTakesItsDomainCookiesToo() {
        val jar = Jar(listOf(cookie(".google.com"), cookie("accounts.google.com"), cookie(".youtube.com"), cookie("music.youtube.com"),
            cookie(".spotify.com", "sp_dc"), cookie("notyoutube.com")))
        jar.sweep(cookieSites(ServerType.YOUTUBE_MUSIC))
        assertEquals(listOf(".spotify.com sp_dc", "notyoutube.com login"), jar.left)
        jar.sweep(cookieSites(ServerType.SPOTIFY))
        assertEquals(listOf("notyoutube.com login"), jar.left)
    }

    @Test fun aSiteCoversItsSubdomainsAndNothingElse() {
        val sites = cookieSites(ServerType.SOUNDCLOUD)
        for (domain in listOf("soundcloud.com", ".soundcloud.com", "secure.soundcloud.com", ".SoundCloud.com")) assertTrue(domain, belongsTo(domain, sites))
        for (domain in listOf("notsoundcloud.com", ".com", "", "soundcloud.com.example.org")) assertFalse(domain, belongsTo(domain, sites))
    }

    @Test fun soundcloudKeepsItsBotCheckUntilTheLastAccountIsRemoved() {
        val jar = Jar(listOf(cookie(".soundcloud.com", "oauth_token"), cookie(".soundcloud.com", BOT_CHECK_COOKIE), cookie(".google.com"), cookie(".facebook.com")))
        // the sign-in window closes: the google or facebook login used for it isn't needed any more
        jar.sweep(FINISHED_LOGINS)
        assertEquals(listOf(".soundcloud.com oauth_token", ".soundcloud.com $BOT_CHECK_COOKIE"), jar.left)
        // one of two accounts is removed
        jar.sweep(cookieSites(ServerType.SOUNDCLOUD), keep = setOf(BOT_CHECK_COOKIE))
        assertEquals(listOf(".soundcloud.com $BOT_CHECK_COOKIE"), jar.left)
        jar.sweep(cookieSites(ServerType.SOUNDCLOUD))
        assertEquals(emptyList<String>(), jar.left)
    }

    @Test fun onlyServicesSignedInToOnAWebPageHaveCookies() {
        val web = setOf(ServerType.YOUTUBE_MUSIC, ServerType.SPOTIFY, ServerType.SOUNDCLOUD, ServerType.APPLE_MUSIC)
        for (type in ServerType.entries) assertEquals("$type", type in web, cookieSites(type).isNotEmpty())
        // their hidden pages need the login after the window has closed
        for (type in listOf(ServerType.SPOTIFY, ServerType.SOUNDCLOUD)) assertTrue(cookieSites(type).none { it in FINISHED_LOGINS })
    }
}
