package com.aurora.music.desktop.web

import com.aurora.music.data.remote.SpotifyGraphql
import com.aurora.music.data.remote.SpotifyGraphqlException
import com.aurora.music.data.remote.SpotifyPageRestartedException
import com.google.gson.JsonObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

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

    @Test fun anExpiredTokenRestartsThePageAndTheOtherRequestsGoToTheNextOne() = runBlocking {
        val (expired, account) = restarting()
        withTimeout(10_000) {
            val requests = listOf("liked", "albums", "artists").map { async { account.query(it, JsonObject())["title"].asString } }
            expired.await(3)
            expired.refuse("albums")
            assertEquals(List(3) { "library" }, requests.awaitAll())
        }
        assertTrue(expired.closed)
    }

    @Test fun anAdditionCutOffByTheRestartIsNotMadeTwice() = runBlocking {
        val (expired, account) = restarting()
        withTimeout(10_000) {
            val added = async { runCatching { account.query("addToPlaylist", JsonObject()) } }
            val created = async { runCatching { account.spclient("/playlist/v2/playlist", JsonObject()) } }
            val library = async { account.query("libraryV3", JsonObject()) }
            expired.await(3)
            expired.refuse("libraryV3")
            assertEquals("library", library.await()["title"].asString)
            assertTrue(added.await().exceptionOrNull() is SpotifyPageRestartedException)
            assertTrue(created.await().exceptionOrNull() is SpotifyPageRestartedException)
        }
    }

    @Test fun signingOutRepeatsNothingWithTheOldLogin() = runBlocking {
        val open = HeldPage()
        val bridge = SpotifyWebBridge(folder.root) { _, _ -> check(!open.closed); open }
        withTimeout(10_000) {
            val waiting = async { runCatching { bridge.account { "listener" }.query("liked", JsonObject()) } }
            open.await(1)
            bridge.reset()
            assertEquals("signed out meanwhile", waiting.await().exceptionOrNull()?.message)
        }
    }

    private fun restarting(): Pair<HeldPage, SpotifyGraphql> {
        val expired = HeldPage()
        val bridge = SpotifyWebBridge(folder.root) { _, _ -> if (expired.closed) Page("library") { true } else expired }
        return expired to bridge.account { "listener" }
    }

    // keeps every request waiting until the page is closed or the test refuses it
    private class HeldPage : SpotifyBrowserPage {
        private val calls = CopyOnWriteArrayList<Pair<String, CompletableDeferred<JsonObject>>>()
        @Volatile var closed = false
        override val signedIn = true
        override suspend fun awaitReady(timeoutMs: Long) = true
        override suspend fun query(operation: String, variables: JsonObject) = CompletableDeferred<JsonObject>().also { calls += operation to it }.await()
        override suspend fun spclient(path: String, body: JsonObject?) = query(path, JsonObject())
        override fun close(restarting: Boolean) {
            closed = true
            calls.forEach { it.second.completeExceptionally(if (restarting) SpotifyPageRestartedException() else SpotifyGraphqlException("signed out meanwhile")) }
        }
        suspend fun await(count: Int) { while (calls.size < count) delay(5) }
        fun refuse(operation: String) { calls.single { it.first == operation }.second.completeExceptionally(SpotifyGraphqlException("expired", 401)) }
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
        override fun close(restarting: Boolean) { ready = false; onClose() }
    }
}
