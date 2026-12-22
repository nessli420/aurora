package com.aurora.music.data

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The app's browser keeps a web sign-in by itself, so a removed account has to be signed out there too. */
class WebLoginDeviceTest {
    private val container = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as AuroraApplication).container
    private val cookies = CookieManager.getInstance()

    @Test fun aRemovedAccountIsSignedOutOfTheBrowser() = runBlocking {
        val store = container.settingsStore
        // never touches a real login
        assumeTrue(store.savedSessions.first().none { it.type == ServerType.SOUNDCLOUD || it.type == ServerType.APPLE_MUSIC })
        val accounts = listOf("web-login-a", "web-login-b").map { Session("https://soundcloud.com", it, "", it, ServerType.SOUNDCLOUD, userId = it) }
        try {
            accounts.forEach { store.addSavedSession(it) }
            save("https://soundcloud.com", "oauth_token=fake; Path=/; Secure; Domain=.soundcloud.com")
            save("https://soundcloud.com", "${WebLogin.BOT_CHECK_COOKIE}=fake; Path=/; Secure; Domain=.soundcloud.com")
            save("https://m.soundcloud.com", "mobile_login=fake; Path=/; Secure")
            save("https://music.apple.com", "aurora_test=fake; Path=/; Secure")

            container.forgetSavedSession(accounts[0])
            await("the other account needs the bot check's cookie only", setOf(WebLogin.BOT_CHECK_COOKIE))
            container.forgetSavedSession(accounts[1])
            await("nothing is left of the last account", emptySet())
            assertTrue("another service stays signed in", "aurora_test" in names("https://music.apple.com"))
        } finally {
            accounts.forEach { store.removeSavedSession(it) }
            save("https://music.apple.com", "aurora_test=; Path=/; Max-Age=0; Secure")
            withContext(Dispatchers.Main) { WebLogin.SOUNDCLOUD.clear() }
        }
    }

    private fun names(url: String) = cookies.getCookie(url).orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.toSet()

    private suspend fun save(url: String, cookie: String) {
        val saved = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) { cookies.setCookie(url, cookie) { saved.complete(Unit) } }
        saved.await()
    }

    private suspend fun await(message: String, expected: Set<String>) {
        fun left() = names("https://soundcloud.com") + names("https://m.soundcloud.com")
        runCatching { withTimeout(5_000) { while (left() != expected) delay(50) } }
        assertEquals(message, expected, left())
    }
}
