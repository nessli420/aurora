package com.aurora.music.desktop.web

import com.aurora.music.data.remote.SpotifyGraphqlException
import com.google.gson.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.cef.browser.CefBrowser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

class SpotifyPageTest {
    @get:Rule val folder = TemporaryFolder()

    // takes every script and never answers one
    private fun silentBrowser(onScript: () -> Unit = {}): CefBrowser =
        Proxy.newProxyInstance(CefBrowser::class.java.classLoader, arrayOf(CefBrowser::class.java)) { self, method, args ->
            if (method.name == "executeJavaScript") onScript()
            when {
                method.name == "hashCode" -> System.identityHashCode(self)
                method.name == "equals" -> self === args[0]
                method.returnType == Boolean::class.javaPrimitiveType -> false
                method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        } as CefBrowser

    private fun open(browser: CefBrowser, queryTimeoutMs: Long): Pair<WebPage, SpotifyPage> {
        val web = WebPage(browser, setOf(SpotifyWebPlayer.ORIGIN), hidden = true)
        val page = SpotifyPage(web, SpotifyOperations(File(folder.root, "operations.json")), queryTimeoutMs)
        web.say("""{"type":"ready"}""")
        return web to page
    }

    private fun WebPage.say(message: String) = onMessage(SpotifyWebPlayer.BRIDGE, message)

    @Test fun aPageThatAnswersNothingAtAllCountsAsGone() {
        val (web, page) = open(silentBrowser(), queryTimeoutMs = 50)
        assertTrue(page.alive)
        assertThrows(SpotifyGraphqlException::class.java) { runBlocking { page.query("libraryV3", JsonObject()) } }
        assertFalse(page.alive)
        web.say("""{"type":"token","anonymous":false}""")
        assertTrue("it spoke again", page.alive)
        page.close()
    }

    @Test fun oneSlowRequestDoesNotCostTheOthersTheirPage() = runBlocking {
        val sent = CompletableDeferred<Unit>()
        val (web, page) = open(silentBrowser { sent.complete(Unit) }, queryTimeoutMs = 400)
        withTimeout(10_000) {
            val slow = async { runCatching { page.query("libraryV3", JsonObject()) } }
            sent.await()
            web.say("""{"type":"result","id":99,"status":200,"body":"{}"}""")
            assertTrue(slow.await().exceptionOrNull() is SpotifyGraphqlException)
        }
        assertTrue(page.alive)
        page.close()
    }

    @Test fun aCrashedPageCountsAsGoneUntilItLoadsAgain() {
        val (web, page) = open(silentBrowser(), queryTimeoutMs = 50)
        web.failed()
        assertFalse(page.alive)
        web.started()
        assertTrue(page.alive)
        page.close()
    }
}
