package com.aurora.music.desktop.web

import com.aurora.music.data.remote.SpotifyGraphqlException
import com.google.gson.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpotifyWebBridgeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun aPageThatIsGoneMakesWayForAFreshOne() = runBlocking {
        val opened = mutableListOf<Page>()
        val closed = mutableListOf<String>()
        val bridge = SpotifyWebBridge(folder.root) { _, _ ->
            val name = "page ${opened.size + 1}"
            Page(name, { closed += name }) { true }.also { opened += it }
        }
        val account = bridge.account { "listener" }
        withTimeout(5_000) {
            repeat(2) { assertEquals("page 1", account.query("library", JsonObject())["title"].asString) }
            opened.single().alive = false
            assertEquals("page 2", account.query("library", JsonObject())["title"].asString)
        }
        assertEquals(listOf("page 1"), closed)
    }

    @Test fun leavingLibraryDuringStartupKeepsTheSamePageLoadingForTheNextRequest() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val loaded = CompletableDeferred<Boolean>()
        var starts = 0
        val bridge = SpotifyWebBridge(folder.root) { _, _ ->
            starts++
            Page("library") { loading.complete(Unit); loaded.await() }
        }
        val account = bridge.account { "first" }
        withTimeout(5_000) {
            val departed = async { account.query("library", JsonObject()) }
            loading.await()
            departed.cancelAndJoin()
            loaded.complete(true)
            assertEquals("library", account.query("library", JsonObject())["title"].asString)
            assertEquals(1, starts)
        }
    }

    @Test fun aFailedPageDoesNotBlockTheNextAccount() {
        val bridge = SpotifyWebBridge(folder.root) { account, _ -> Page(account) { account == "second" } }
        assertThrows(SpotifyGraphqlException::class.java) { runBlocking { bridge.account { "first" }.query("library", JsonObject()) } }
        val result = runBlocking { bridge.account { "second" }.query("library", JsonObject()) }
        assertEquals("second", result["title"].asString)
    }

    @Test fun resettingWhileAPageLoadsReleasesItAndLetsTheNextAccountOpen() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val oldLoad = CompletableDeferred<Boolean>()
        val closed = CompletableDeferred<Unit>()
        val bridge = SpotifyWebBridge(folder.root) { account, _ ->
            if (account == "old") Page(account, { closed.complete(Unit) }) { loading.complete(Unit); oldLoad.await() }
            else Page(account) { true }
        }
        withTimeout(5_000) {
            val oldLibrary = async { bridge.account { "old" }.query("library", JsonObject()) }
            loading.await()
            bridge.reset()
            val next = async { bridge.account { "next" }.query("library", JsonObject()) }
            try {
                closed.await()
                oldLibrary.join()
                assertTrue(oldLibrary.isCancelled)
                assertEquals("next", next.await()["title"].asString)
            } finally {
                oldLoad.complete(true)
            }
        }
    }

    private class Page(private val title: String, private val onClose: () -> Unit = {}, private val load: suspend () -> Boolean) : SpotifyBrowserPage {
        @Volatile override var alive = true
        private var ready = false
        override val signedIn = true
        override suspend fun awaitReady(timeoutMs: Long) = load().also { ready = it }
        override suspend fun query(operation: String, variables: JsonObject): JsonObject {
            check(ready) { "Library request reached a page before startup completed" }
            return JsonObject().apply { addProperty("title", title) }
        }
        override suspend fun spclient(path: String, body: JsonObject?) = error("Unexpected service call")
        override fun close() { ready = false; onClose() }
    }
}
